#!/usr/bin/env python3
"""Compile/test the original Java starter. No Android device is accessed."""

import argparse
import hashlib
import json
import pathlib
import shutil
import subprocess
import sys
import tempfile


def run_checked(arguments, timeout=120):
    result = subprocess.run(
        arguments, capture_output=True, text=True, encoding="utf-8", timeout=timeout
    )
    if result.returncode != 0:
        raise RuntimeError(
            "Command failed: "
            + " ".join(arguments)
            + "\n"
            + result.stdout
            + result.stderr
        )
    return result


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", type=pathlib.Path, help="Optional JSON report path")
    args = parser.parse_args()
    root = pathlib.Path(__file__).resolve().parent
    java = shutil.which("java")
    require(java is not None, "Java was not found. Use a JDK 17 or newer.")
    sources = sorted((root / "src").rglob("*.java"))
    require(len(sources) == 4, "Expected the two starter sources and their two tests.")
    version = run_checked([java, "-version"])
    report = {
        "status": "PASS",
        "scope": "Host compilation, pure math, JSON and non-Android failure behavior only",
        "androidDeviceTested": False,
        "javaVersion": (version.stdout + version.stderr).strip(),
        "compilerOptions": ["--release", "8", "-Xlint:all", "-Werror"],
        "sources": {
            path.relative_to(root).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in sources
        },
        "tests": [],
    }
    with tempfile.TemporaryDirectory(prefix="vox-brightness-host-") as output:
        compile_arguments = [
            java,
            "-m",
            "jdk.compiler/com.sun.tools.javac.Main",
            "--release",
            "8",
            "-Xlint:all",
            "-Werror",
            "-d",
            output,
        ] + [str(path) for path in sources]
        run_checked(compile_arguments)
        print("PASS: all four Java sources compile with --release 8 -Xlint:all -Werror.")
        for test in (
            "vox.brightness.CurveWeightEngineTest",
            "vox.brightness.AndroidBrightnessProbeTest",
        ):
            result = run_checked([java, "-cp", output, test])
            report["tests"].append(
                {"test": test, "status": "PASS", "output": result.stdout.strip()}
            )
            print(result.stdout.strip())

        probe = [java, "-cp", output, "vox.brightness.AndroidBrightnessProbe"]
        for arguments, expected_status in (
            (["--user", "0"], "NOT_ANDROID"),
            (["--user", "10"], "NOT_ANDROID"),
            ([], "INVALID_ARGUMENTS"),
        ):
            result = subprocess.run(
                probe + arguments,
                capture_output=True,
                text=True,
                encoding="utf-8",
                timeout=30,
            )
            require(result.returncode == 2, "Host probe must exit with status 2.")
            require(not result.stderr, "Probe wrote unexpected stderr.")
            require(len(result.stdout.splitlines()) == 1, "Expected one JSON output line.")
            document = json.loads(result.stdout)
            require(document["status"] == expected_status, "Unexpected probe status.")
            require(document["readOnly"] is True, "Probe is not marked read-only.")
            require(document["ok"] is False, "Probe falsely claimed Android success.")
            require(
                document["mutationReadiness"] == "NOT_ESTABLISHED",
                "Probe falsely claimed mutation readiness.",
            )
            report["tests"].append(
                {
                    "test": "real probe main",
                    "arguments": arguments,
                    "status": "PASS",
                    "observedStatus": expected_status,
                    "exitCode": result.returncode,
                    "jsonParsed": True,
                }
            )
        print("PASS: actual probe main returns valid, truthful JSON for all host cases.")
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("Android device compatibility, Apply, and Restore have NOT been tested.")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, subprocess.TimeoutExpired, ValueError) as failure:
        print("FAIL: " + str(failure), file=sys.stderr)
        sys.exit(1)
