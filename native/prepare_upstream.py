#!/usr/bin/env python3
"""Prepare the generated Tailscale tree from an authenticated Go module download.

The build script supplies Dir, Version and Sum from `go mod download -json`.
This helper records provenance; Go remains responsible for authenticating bytes.
The build reapplies its four patched upstream files after this step.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import uuid


MARKER = ".vox-upstream-provenance.json"


def _is_link(path):
    if path.is_symlink():
        return True
    is_junction = getattr(path, "is_junction", None)
    if is_junction is not None:
        return is_junction()
    try:
        # Older Windows Python lacks is_junction; refuse reparse points there.
        return bool(getattr(path.lstat(), "st_file_attributes", 0) & 0x400)
    except FileNotFoundError:
        return False


def _no_links(path):
    for candidate in (path, *path.parents):
        if _is_link(candidate):
            raise ValueError(f"Refusing linked path: {candidate}")


def _absolute(path):
    path = Path(path)
    if not path.is_absolute() or ".." in path.parts:
        raise ValueError(f"Expected an absolute path without parent traversal: {path}")
    _no_links(path)
    resolved = path.resolve()
    _no_links(resolved)
    return resolved


def _tree_without_links(root):
    _no_links(root)
    for path in root.rglob("*"):
        if _is_link(path):
            raise ValueError(f"Refusing linked tree entry: {path}")


def _managed(path, upstream):
    """Check the exact absolute destination before a recursive move or delete."""
    _no_links(path)
    if (not path.is_absolute() or path.parent != upstream
            or path.resolve() != path or upstream.resolve() != upstream
            or not (path.name == "tailscale" or re.fullmatch(
                r"\.tailscale-(?:stage|backup)-[0-9a-f]{32}", path.name))):
        raise ValueError(f"Refusing destination outside generated upstream: {path}")


def _writable_tree(root):
    _tree_without_links(root)
    for path in (root, *root.rglob("*")):
        path.chmod(path.stat().st_mode | stat.S_IWUSR)


def _remove_generated(path, upstream):
    _managed(path, upstream)
    if path.exists():
        _writable_tree(path)
        shutil.rmtree(path)


def prepare_upstream(source, version, module_sum, *, native_root=None):
    """Return True after refreshing the tree, False when provenance still matches."""
    source = _absolute(source)
    native_root = _absolute(native_root or Path(__file__).absolute().parent)
    if not source.is_dir() or not native_root.is_dir():
        raise ValueError("Source and native root must be existing directories")
    if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", version):
        raise ValueError("Expected a stable Go module version such as v1.104.7")
    if not module_sum.startswith("h1:"):
        raise ValueError("Expected the authenticated Go module h1 sum")
    try:
        digest = base64.b64decode(module_sum[3:], validate=True)
    except ValueError as error:
        raise ValueError("Invalid Go module h1 sum") from error
    if len(digest) != 32:
        raise ValueError("Invalid Go module h1 sum length")

    upstream = native_root / "upstream"
    target = upstream / "tailscale"
    _no_links(upstream)
    _managed(target, upstream)
    if source == upstream or upstream in source.parents or source in upstream.parents:
        raise ValueError("Source must not overlap the generated upstream directory")
    _tree_without_links(source)
    go_mod = (source / "go.mod").read_bytes()
    if not re.search(rb"(?m)^module\s+tailscale\.com\s*$", go_mod):
        raise ValueError("Source is not a tailscale.com Go module")
    expected = {"format": 1, "module": "tailscale.com", "version": version,
                "sum": module_sum, "go_mod_sha256": hashlib.sha256(go_mod).hexdigest()}

    if target.exists():
        if not target.is_dir():
            raise ValueError("Generated Tailscale target must be a directory")
        _tree_without_links(target)
        try:
            current = json.loads((target / MARKER).read_text(encoding="utf-8"))
            actual_mod_hash = hashlib.sha256((target / "go.mod").read_bytes()).hexdigest()
            if current == expected and actual_mod_hash == expected["go_mod_sha256"]:
                return False
        except (OSError, ValueError):
            pass  # Missing, old or damaged provenance requires a complete refresh.

    upstream.mkdir(exist_ok=True)
    stage = upstream / (".tailscale-stage-" + uuid.uuid4().hex)
    backup = upstream / (".tailscale-backup-" + uuid.uuid4().hex)
    _managed(stage, upstream)
    _managed(backup, upstream)
    try:
        shutil.copytree(source, stage)
        _writable_tree(stage)
        (stage / MARKER).write_text(json.dumps(expected, indent=2) + "\n", encoding="utf-8")
        if target.exists():
            _managed(target, upstream)
            _managed(backup, upstream)
            os.replace(target, backup)
        try:
            _managed(stage, upstream)
            _managed(target, upstream)
            os.replace(stage, target)
        except OSError:
            if backup.exists() and not target.exists():
                _managed(backup, upstream)
                _managed(target, upstream)
                os.replace(backup, target)
            raise
        _remove_generated(backup, upstream)
    finally:
        _remove_generated(stage, upstream)
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", help="Authenticated module Dir from go mod download -json")
    parser.add_argument("version", help="Module Version from go mod download -json")
    parser.add_argument("module_sum", help="Module Sum from go mod download -json")
    args = parser.parse_args()
    try:
        refreshed = prepare_upstream(args.source, args.version, args.module_sum)
    except (OSError, ValueError) as error:
        parser.exit(1, f"Tailscale source preparation failed: {error}\n")
    print("Refreshed authenticated Tailscale source" if refreshed else "Reused matching Tailscale source")


if __name__ == "__main__":
    main()
