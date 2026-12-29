"""Cooperative inference reservation; never removes another owner's marker.

SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations

import datetime
import json
import os
import uuid
from pathlib import Path


class InferenceLease:
    def __init__(self, path: Path, purpose: str, *, data_dir: str = "", run_id: str = ""):
        self.path = Path(path)
        self.owner = "vox-chat:" + str(uuid.uuid4())
        self.value = {"owner": self.owner, "purpose": purpose,
                      "created_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                      "helper_pid": os.getpid(), "data_dir": data_dir, "run_id": run_id}
        self.held = False

    def acquire(self) -> bool:
        # Parent creation is explicit helper setup, never a reason to ignore the shared marker.
        try:
            with self.path.open("x", encoding="utf-8") as stream:
                json.dump(self.value, stream)
                stream.flush()
                os.fsync(stream.fileno())
            self.held = True
            return True
        except (FileExistsError, OSError):
            return False

    def release(self) -> None:
        if not self.held:
            return
        try:
            current = json.loads(self.path.read_text(encoding="utf-8"))
            if current == self.value:
                self.path.unlink()
        except (OSError, ValueError):
            pass
        self.held = False
