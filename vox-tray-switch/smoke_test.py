"""Smoke test: exercise full TrayApp init (class, window, icon, task sync)."""
import importlib.util
import sys

spec = importlib.util.spec_from_file_location(
    "vts", r"F:\Vox-Automation\vox-tray-switch\vox_tray_switch.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
print("IMPORT OK")
app = module.TrayApp()
print("INIT OK, disabled =", app.disabled)
app.quit()
app.run()  # processes WM_QUIT posted above; exits immediately
print("CLEAN EXIT")
