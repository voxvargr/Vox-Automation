"""Check the actual gomobile/gobind executables against the locked module graph."""
import os
from pathlib import Path
import re
import subprocess


root = Path(__file__).resolve().parent
module = (root / "go.mod").read_text(encoding="utf-8")
expected_mobile = re.search(r"(?m)^\s*golang.org/x/mobile\s+(v\S+)", module).group(1)
expected_go = "go" + re.search(r"(?m)^go\s+(\S+)", module).group(1)
binary_directory = Path(os.environ["GOBIN"])
for name in ("gomobile", "gobind"):
    binary = binary_directory / (name + (".exe" if os.name == "nt" else ""))
    info = subprocess.check_output(["go", "version", "-m", str(binary)],
                                   text=True, encoding="utf-8")
    records = [line.split() for line in info.splitlines()[1:]]
    modules = [record[2] for record in records
               if len(record) >= 3 and record[:2] == ["mod", "golang.org/x/mobile"]]
    if modules != [expected_mobile] or info.splitlines()[0].rsplit(": ", 1)[-1] != expected_go:
        raise RuntimeError(f"Unpinned {name} executable: expected {expected_mobile} / {expected_go}")
    print(f"Verified {name}: {expected_mobile} / {expected_go}")
