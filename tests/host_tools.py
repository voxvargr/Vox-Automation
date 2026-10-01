"""Locate host-test tools without requiring changes to the user's PATH."""
import os
from pathlib import Path
import shutil


def java_tool(name):
    suffix = ".exe" if os.name == "nt" else ""
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / (name + suffix)
        if candidate.is_file():
            return str(candidate)
    located = shutil.which(name)
    if located:
        return located
    if os.name == "nt":
        candidate = (Path(os.environ.get("ProgramFiles", "C:/Program Files"))
                     / "Android/Android Studio/jbr/bin" / (name + suffix))
        if candidate.is_file():
            return str(candidate)
    raise RuntimeError(f"JDK tool {name} not found; set JAVA_HOME to JDK 17 or newer")


def posix_shell():
    if os.environ.get("VOX_TEST_SH"):
        candidate = Path(os.environ["VOX_TEST_SH"])
        if not candidate.is_file():
            raise RuntimeError("VOX_TEST_SH must name an existing POSIX shell")
        return str(candidate)
    # Prefer Git for Windows: a WSL shim on PATH cannot use Windows temp paths.
    if os.name == "nt":
        for folder in ("bin", "usr/bin"):
            candidate = (Path(os.environ.get("ProgramFiles", "C:/Program Files"))
                         / "Git" / folder / "sh.exe")
            if candidate.is_file():
                return str(candidate)
    located = shutil.which("sh")
    if located:
        return located
    raise RuntimeError("POSIX sh not found; install Git for Windows or set VOX_TEST_SH")
