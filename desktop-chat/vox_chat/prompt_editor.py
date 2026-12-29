"""Local Tk editor for per-type PC defaults. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import argparse
from pathlib import Path
import tkinter as tk
from tkinter import messagebox, ttk

from .common import ChatError, validate_system_prompt
from .config import load_config
from .prompts import DEFAULT_PROMPTS, PromptSettings

LABELS = {"General": "general", "Research": "research", "Code": "code", "Photo Q&A": "photo", "D&D": "dnd"}


class PromptEditor:
    def __init__(self, root, settings: PromptSettings):
        self.root, self.settings = root, settings
        self.baseline = settings.load()
        self.drafts = dict(self.baseline)
        self.selected = "general"
        root.title("Vox AI Chat — PC instructions")
        root.geometry("640x530")
        root.minsize(500, 380)
        frame = ttk.Frame(root, padding=16)
        frame.pack(fill="both", expand=True)
        frame.columnconfigure(0, weight=1)
        frame.rowconfigure(3, weight=1)
        ttk.Label(frame, text="Instructions for each chat type", font=("Segoe UI", 14, "bold")).grid(row=0, sticky="w")
        self.choice = ttk.Combobox(frame, state="readonly", values=list(LABELS))
        self.choice.set("General")
        self.choice.grid(row=1, sticky="ew", pady=(10, 8))
        self.choice.bind("<<ComboboxSelected>>", self.change_type)
        ttk.Label(frame, text="These defaults apply to either phone when ‘Use instructions from PC’ is selected. "
                  "Changes apply to new messages. Describe the role, tone and answer style; up to 2,000 characters.",
                  wraplength=590).grid(row=2, sticky="w", pady=(0, 8))
        text_frame = ttk.Frame(frame)
        text_frame.grid(row=3, sticky="nsew")
        text_frame.columnconfigure(0, weight=1)
        text_frame.rowconfigure(0, weight=1)
        self.text = tk.Text(text_frame, wrap="word", undo=True, font=("Segoe UI", 11))
        self.text.grid(row=0, column=0, sticky="nsew")
        scrollbar = ttk.Scrollbar(text_frame, orient="vertical", command=self.text.yview)
        scrollbar.grid(row=0, column=1, sticky="ns")
        self.text.configure(yscrollcommand=scrollbar.set)
        self.status = tk.StringVar(value="Empty instructions use Vox’s built-in behavior.")
        ttk.Label(frame, textvariable=self.status, wraplength=590).grid(row=4, sticky="w", pady=8)
        buttons = ttk.Frame(frame)
        buttons.grid(row=5, sticky="ew")
        ttk.Button(buttons, text="Restore built-in", command=self.restore).pack(side="left")
        ttk.Button(buttons, text="Reload", command=self.reload).pack(side="left", padx=6)
        ttk.Button(buttons, text="Close", command=self.close).pack(side="right")
        ttk.Button(buttons, text="Save this type", command=self.save_selected).pack(side="right", padx=6)
        self.show_selected()
        root.protocol("WM_DELETE_WINDOW", self.close)

    def remember(self):
        self.drafts[self.selected] = self.text.get("1.0", "end-1c")

    def show_selected(self):
        self.text.delete("1.0", "end")
        self.text.insert("1.0", self.drafts[self.selected])
        self.text.edit_reset()

    def change_type(self, _event=None):
        self.remember()
        self.selected = LABELS[self.choice.get()]
        self.show_selected()

    def restore(self):
        self.drafts[self.selected] = DEFAULT_PROMPTS[self.selected]
        self.show_selected()
        self.status.set("Built-in instructions restored in this editor. Save this type to apply them.")

    def save_selected(self):
        self.remember()
        try:
            text = validate_system_prompt(self.drafts[self.selected])
            saved = self.settings.save_one(self.selected, text, self.baseline[self.selected])
        except ChatError as exc:
            explanations = {
                "desktop_prompts_conflict": "These instructions changed in another editor. Reload and review the latest version before saving.",
                "invalid_system_prompt": "Use at most 2,000 characters, without null characters.",
                "desktop_prompts_invalid": "The PC instructions file is invalid. Restore a valid copy before saving; your file has been preserved.",
            }
            messagebox.showerror("Instructions were not saved", explanations.get(exc.code,
                                 "The private instructions file could not be saved. Check its location and permissions."), parent=self.root)
            return False
        for key in saved:
            if key == self.selected or self.drafts[key] == self.baseline[key]:
                self.baseline[key] = self.drafts[key] = saved[key]
        self.status.set("Saved. New messages following the PC default will use these instructions; no helper restart is needed.")
        return True

    def dirty(self):
        self.remember()
        return self.drafts != self.baseline

    def reload(self):
        if self.dirty() and not messagebox.askyesno("Discard unsaved edits?", "Reload the saved PC instructions and discard unsaved changes in this editor?", parent=self.root):
            return
        try:
            self.baseline = self.settings.load()
            self.drafts = dict(self.baseline)
            self.show_selected()
            self.status.set("Reloaded the saved PC instructions.")
        except ChatError:
            messagebox.showerror("Could not reload", "The PC instructions file could not be read as valid settings. Your current edits are still here.", parent=self.root)

    def close(self):
        if self.dirty() and not messagebox.askyesno("Discard unsaved edits?", "Close without saving the remaining edits?", parent=self.root):
            return
        self.root.destroy()


def main():
    parser = argparse.ArgumentParser(description="Edit private Vox chat-type defaults locally")
    parser.add_argument("--config", type=Path, required=True)
    args = parser.parse_args()
    root = tk.Tk()
    root.withdraw()
    try:
        settings = PromptSettings(load_config(args.config))
        settings.initialize()
        PromptEditor(root, settings)
    except (ChatError, OSError):
        messagebox.showerror("Vox chat instructions unavailable", "Check the helper configuration and its private instructions file. No settings were changed.", parent=root)
        root.destroy()
        return 1
    root.deiconify()
    root.mainloop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
