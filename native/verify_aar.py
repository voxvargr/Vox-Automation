"""Check every packaged ELF LOAD alignment and write deterministic provenance."""
from pathlib import Path
import hashlib
import json
import struct
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parent
aar = root / "build" / "voxnet.aar"
abis = []
with zipfile.ZipFile(aar) as archive:
    manifest = archive.read("AndroidManifest.xml").decode()
    if 'package="go.voxbridge.gojni"' not in manifest or 'minSdkVersion="26"' not in manifest:
        raise RuntimeError("Unexpected generated AAR manifest")
    for name in sorted(archive.namelist()):
        if not name.endswith(".so"):
            continue
        data = archive.read(name)
        if data[:4] != b"\x7fELF" or data[5] != 1:
            raise RuntimeError(f"Unexpected native ELF: {name}")
        is64 = data[4] == 2
        offset = struct.unpack_from("<Q" if is64 else "<I", data, 32 if is64 else 28)[0]
        size, count = struct.unpack_from("<HH", data, 54 if is64 else 42)
        loads = []
        for index in range(count):
            position = offset + index * size
            kind = struct.unpack_from("<I", data, position)[0]
            if kind == 1:
                alignment = struct.unpack_from("<Q" if is64 else "<I", data, position + (48 if is64 else 28))[0]
                if alignment < 16384:
                    raise RuntimeError(f"ELF LOAD alignment below 16 KiB: {name}: {alignment}")
                loads.append(alignment)
        if not loads:
            raise RuntimeError(f"No ELF LOAD segments in {name}")
        # Read the compiled payload, so stale AARs cannot acquire new provenance
        # merely because this script's expected dependency pins were updated.
        with tempfile.TemporaryDirectory(prefix="verify-", dir=root / "build") as temporary:
            library = Path(temporary) / "libgojni.so"
            library.write_bytes(data)
            build_info = subprocess.check_output(
                ["go", "version", "-m", str(library)], text=True, encoding="utf-8")
        if build_info.splitlines()[0].rsplit(": ", 1)[-1] != "go1.27.4":
            raise RuntimeError(f"Unexpected compiled Go version: {name}")
        if "\tdep\ttailscale.com\tv1.104.7\n" not in build_info:
            raise RuntimeError(f"Unexpected compiled Tailscale version: {name}")
        if "\tbuild\t-tags=ts_omit_logtail\n" not in build_info:
            raise RuntimeError(f"Missing compiled-out log uploads: {name}")
        abis.append(name.split("/")[1])
        print(f"{name}: {len(data)} bytes; ELF LOAD alignment >= 16384")
expected = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
if set(abis) != expected:
    raise RuntimeError(f"Native ABI coverage mismatch: {abis}")
metadata = {"tailscale": "v1.104.7", "go": "go1.27.4", "gomobile": "v0.0.0-20240806205939-81131f6468ab", "ndk": "28.2.13676358", "androidApi": 26, "abis": sorted(abis), "logUploads": "compiled_out_ts_omit_logtail", "aarSHA256": hashlib.sha256(aar.read_bytes()).hexdigest(), "manifestPackage": "go.voxbridge.gojni", "minimumELFAlignment": 16384}
(root / "build" / "versions.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
print("AAR SHA-256: " + metadata["aarSHA256"])
