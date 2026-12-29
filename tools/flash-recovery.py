#!/usr/bin/env python3
"""Offline Flash-a-holic v1 verifier/extractor. Never installs or executes archived files.

Optional desktop dependency: Python cryptography (Apache-2.0 / BSD-3-Clause).
Password is requested interactively, never accepted in command-line arguments.
"""
from __future__ import annotations

import argparse
import getpass
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile
import zipfile

MAGIC = b"VOXFLASH1\n"
ITERATIONS = 310_000
FRAME = 1024 * 1024
MAX_ENTRIES = 200_000
RESERVE = 256 * 1024 * 1024


def exact(stream, size):
    value = stream.read(size)
    if len(value) != size:
        raise ValueError("Backup is truncated")
    return value


def safe_name(name):
    if (not name or len(name) > 1024 or name.startswith("/") or "\\" in name
            or any(ord(c) < 32 or ord(c) == 127 or c == ":" for c in name)):
        raise ValueError("Unsafe archive path")
    parts = name.split("/")
    if len(parts) > 64 or any(part in ("", ".", "..") for part in parts):
        raise ValueError("Unsafe archive path")
    # Portable extraction refuses Windows alternate paths and reserved device names on every OS.
    reserved = {"CON", "PRN", "AUX", "NUL"} | {f"{kind}{i}" for kind in ("COM", "LPT") for i in range(1, 10)}
    if any(part.endswith((" ", ".")) or part.split(".")[0].upper() in reserved for part in parts):
        raise ValueError("Nonportable archive path")
    return parts


def digest(stream):
    result = hashlib.sha256()
    while block := stream.read(65536):
        result.update(block)
    return result.hexdigest()


def space(directory, size):
    if size < 0 or shutil.disk_usage(directory).free - RESERVE < size:
        raise ValueError("Insufficient staging space (256 MiB reserve required)")


def decrypt(source, destination, password):
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    with open(source, "rb") as incoming, open(destination, "xb") as output:
        header = exact(incoming, len(MAGIC) + 4 + 16 + 12)
        if header[:len(MAGIC)] != MAGIC or struct.unpack_from(">I", header, len(MAGIC))[0] != ITERATIONS:
            raise ValueError("Unsupported backup format/KDF")
        salt, base = header[len(MAGIC) + 4:len(MAGIC) + 20], header[-12:]
        key = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, ITERATIONS, 32)
        aes, sequence = AESGCM(key), 0
        while True:
            length, = struct.unpack(">I", exact(incoming, 4))
            if length > FRAME:
                raise ValueError("Invalid encrypted frame")
            nonce = bytearray(base)
            for index, value in enumerate(sequence.to_bytes(8, "big")):
                nonce[index + 4] ^= value
            plain = aes.decrypt(bytes(nonce), exact(incoming, length + 16),
                                header + struct.pack(">QI", sequence, length))
            sequence += 1
            if length == 0:
                if incoming.read(1):
                    raise ValueError("Trailing backup data")
                break
            space(destination.parent, len(plain))
            output.write(plain)


def inspect_zip(path):
    with zipfile.ZipFile(path) as archive:
        contents = archive.infolist()
        if len(contents) > MAX_ENTRIES + 1:
            raise ValueError("Too many entries")
        names = set()
        for info in contents:
            safe_name(info.filename)
            if info.filename in names or info.is_dir():
                raise ValueError("Duplicate or unexpected directory entry")
            names.add(info.filename)
        info = archive.getinfo("manifest.json")
        if not 0 < info.file_size <= 16 * 1024 * 1024:
            raise ValueError("Invalid manifest size")
        manifest = json.loads(archive.read(info))
        if manifest.get("format") != "dev.voxvargr.flash-a-holic" or manifest.get("version") != 1:
            raise ValueError("Unsupported manifest")
        expected = {}
        for entry in manifest["entries"]:
            name = entry["path"]
            safe_name(name)
            if not name.startswith("payload/") or name in expected or not isinstance(entry["size"], int) or entry["size"] < 0:
                raise ValueError("Invalid manifest entry")
            expected[name] = entry
        if names != set(expected) | {"manifest.json"}:
            raise ValueError("Unlisted or missing payload entries")
        for name, record in expected.items():
            if archive.getinfo(name).file_size != record["size"]:
                raise ValueError("Payload size mismatch")
            with archive.open(name) as stream:
                if digest(stream) != record["sha256"]:
                    raise ValueError("Payload checksum mismatch")
        return manifest


def verify(source, password, output=None):
    """Authenticate and verify ALL content before creating any final extraction output."""
    source = Path(source)
    if output is not None:
        output = Path(output).absolute()
        if output.exists() or not output.parent.is_dir():
            raise ValueError("Extraction requires a new destination in an existing directory")
    with tempfile.TemporaryDirectory(prefix="vox-flash-") as temporary:
        plain = Path(temporary) / "authenticated.zip"
        decrypt(source, plain, password)
        manifest = inspect_zip(plain)
        if output is not None:
            staging = Path(tempfile.mkdtemp(prefix=".vox-flash-", dir=output.parent))
            try:
                with zipfile.ZipFile(plain) as archive:
                    for info in archive.infolist():
                        target = staging.joinpath(*safe_name(info.filename))
                        target.parent.mkdir(parents=True, exist_ok=True)
                        space(staging, info.file_size)
                        with archive.open(info) as incoming, target.open("xb") as outgoing:
                            shutil.copyfileobj(incoming, outgoing, 65536)
                if output.exists():
                    raise ValueError("Extraction destination appeared during verification")
                staging.rename(output)
            finally:
                if staging.exists():
                    shutil.rmtree(staging)
        return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("verify", "contents", "extract"))
    parser.add_argument("backup", type=Path)
    parser.add_argument("--output", type=Path, help="New directory for authenticated recovery files")
    args = parser.parse_args()
    if (args.operation == "extract") != (args.output is not None):
        parser.error("Use --output only with extract")
    password = getpass.getpass("Backup password: ")
    try:
        manifest = verify(args.backup, password, args.output)
        print(f"Authenticated and verified {len(manifest['entries'])} files; "
              f"{len(manifest['components'])} captured components; "
              f"{len(manifest['failures'])} capture failures.")
        if args.operation == "contents":
            for component in manifest["components"]:
                print(component["id"], component["kind"], component["label"])
        if args.output:
            print(f"Recovered files: {args.output}. No OS/application/module changes were made.")
    except Exception as error:
        parser.exit(1, f"Backup authentication/verification failed ({type(error).__name__}); "
                       "check the password and retain the original backup.\n")


if __name__ == "__main__":
    main()
