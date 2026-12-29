from __future__ import annotations

import tkinter as tk

import pytest

from vox_chat.prompt_editor import PromptEditor
from vox_chat.prompts import PromptSettings


@pytest.fixture
def editor(config):
    root = tk.Tk()
    root.withdraw()
    settings = PromptSettings(config)
    settings.initialize()
    value = PromptEditor(root, settings)
    try:
        yield value
    finally:
        root.destroy()


def test_real_tk_controls_save_selected_type_and_keep_other_unsaved_draft(editor):
    editor.text.insert("1.0", "General unsaved draft")
    editor.choice.set("Research")
    editor.change_type()
    editor.text.insert("1.0", "Cite sources and be concise.")
    assert editor.save_selected()
    saved = editor.settings.load()
    assert saved["research"] == "Cite sources and be concise."
    assert saved["general"] == ""
    editor.choice.set("General")
    editor.change_type()
    assert editor.text.get("1.0", "end-1c") == "General unsaved draft"
    assert editor.dirty()


def test_stale_editor_cannot_overwrite_external_prompt_edit(editor, monkeypatch):
    errors = []
    monkeypatch.setattr("vox_chat.prompt_editor.messagebox.showerror", lambda *args, **kwargs: errors.append(args))
    editor.settings.save_one("general", "Newer external edit", "")
    editor.text.insert("1.0", "Stale editor content")
    assert not editor.save_selected()
    assert errors
    assert editor.settings.load()["general"] == "Newer external edit"
