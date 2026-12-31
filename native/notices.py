"""Generate deterministic bundled notices for the actual Android dependency graph."""
from pathlib import Path
import json
import os
import subprocess

root = Path(__file__).resolve().parent
env = dict(os.environ, GOOS="android", GOARCH="arm64", CGO_ENABLED="1")
result = subprocess.run(["go", "list", "-deps", "-json", "-tags", "ts_omit_logtail", "./voxbridge"], cwd=root, env=env, capture_output=True, text=True, encoding="utf-8", check=True)
decoder = json.JSONDecoder()
remaining = result.stdout.lstrip()
modules = {}
while remaining:
    item, end = decoder.raw_decode(remaining)
    remaining = remaining[end:].lstrip()
    module = item.get("Module")
    if module and not module.get("Main"):
        location = module.get("Replace", module).get("Dir", module.get("Dir"))
        if location:
            modules[module["Path"]] = (module.get("Version", ""), Path(location))

sections = ["Vox Automation embedded transport - third-party notices\n\n"
            "Tailscale v1.106.7, stock Go 1.27.4, x/mobile 81131f6468ab.\n"
            "Licenses below are collected from modules in the Android arm64 production dependency graph.\n"
            "Android arm/386/amd64 use the same module licenses. Tailscale includes the reviewable Vox adapter.\n"]
go_root = Path(subprocess.check_output(["go", "env", "GOROOT"], text=True).strip())
modules["Go standard library and runtime"] = ("go1.27.4", go_root)
for name, (version, directory) in sorted(modules.items()):
    files = sorted(path for path in directory.iterdir() if path.is_file() and path.name.upper().startswith(("LICENSE", "COPYING", "NOTICE", "PATENTS", "AUTHORS")))
    sections.append("\n" + "=" * 78 + "\n" + name + " " + version + "\n")
    if not files:
        raise RuntimeError(f"Missing third-party license notices for {name} {version}")
    for path in files:
        sections.append("\n--- " + path.name + " ---\n" + path.read_text(encoding="utf-8", errors="replace").strip() + "\n")

destination = root / "build" / "assets" / "open-source-notices.txt"
destination.parent.mkdir(parents=True, exist_ok=True)
destination.write_text("".join(sections), encoding="utf-8", newline="\n")
print(f"Bundled {len(modules)} dependency license sets: {destination}")
