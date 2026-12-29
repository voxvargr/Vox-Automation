"""Vox LLM Kill Switch - system tray toggle for the two Vox helper tasks.
SPDX-License-Identifier: GPL-3.0-or-later

Right-click the tray icon to disable/enable ALL Vox+Hermes LLM helpers
(AI Chat + Call Transcript Worker tasks, plus the watchdog task so it does
not raise task_missing alerts while disabled). Auto re-enables after one
hour of no keyboard/mouse input. Standard library + Win32 only.

Files:
    State:   F:\\VoxDesktopWatchdog\\tray-switch-state.json
    Log:     F:\\VoxDesktopWatchdog\\tray-switch-log.txt
"""
from __future__ import annotations

import ctypes
from ctypes import wintypes
import json
import os
import subprocess
import sys
from datetime import datetime

STATE_DIR = r"F:\VoxDesktopWatchdog"
STATE_PATH = os.path.join(STATE_DIR, "tray-switch-state.json")
LOG_PATH = os.path.join(STATE_DIR, "tray-switch-log.txt")

WATCHDOG_TASK = "Vox Desktop Helper Watchdog"
HELPER_TASKS = ("Vox AI Chat Helper", "Vox Call Transcript Worker")
ALL_TASKS = (WATCHDOG_TASK,) + HELPER_TASKS
AUTO_REENABLE_AFTER_IDLE_SECONDS = 60 * 60  # 1 hour of no input

SCHTASKS = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"), "System32", "schtasks.exe")
PS = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"),
                  "System32", "WindowsPowerShell", "v1.0", "powershell.exe")

user32 = ctypes.WinDLL("user32", use_last_error=True)
kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
shell32 = ctypes.WinDLL("shell32", use_last_error=True)

# wintypes no longer ships WNDPROC on newer Python builds.
WNDPROC = ctypes.WINFUNCTYPE(ctypes.c_longlong, wintypes.HWND, wintypes.UINT,
                             wintypes.WPARAM, wintypes.LPARAM)
# Correct 64-bit return/argument types; ctypes defaults to c_int and
# truncate pointers on Win64.
kernel32.GetModuleHandleW.restype = wintypes.HMODULE
user32.DefWindowProcW.restype = ctypes.c_longlong
user32.CreateWindowExW.restype = wintypes.HWND
user32.LoadIconW.restype = wintypes.HICON
user32.LoadImageW.restype = wintypes.HANDLE
user32.LoadImageW.argtypes = [wintypes.HINSTANCE, wintypes.LPCWSTR, wintypes.UINT,
                              ctypes.c_int, ctypes.c_int, wintypes.UINT]
user32.RegisterWindowMessageW.restype = wintypes.UINT
user32.CreateWindowExW.argtypes = [wintypes.DWORD, wintypes.LPCWSTR, wintypes.LPCWSTR,
                                   wintypes.DWORD, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                                   ctypes.c_int, wintypes.HWND, wintypes.HMENU,
                                   wintypes.HINSTANCE, wintypes.LPVOID]
user32.CreatePopupMenu.restype = wintypes.HMENU
user32.CreatePopupMenu.argtypes = []
user32.TrackPopupMenuEx.restype = wintypes.UINT  # with TPM_RETURNCMD: selected id
user32.TrackPopupMenuEx.argtypes = [wintypes.HMENU, wintypes.UINT, ctypes.c_int, ctypes.c_int,
                                    wintypes.HWND, wintypes.LPVOID]
user32.DefWindowProcW.argtypes = [wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
user32.GetMessageW.restype = ctypes.c_longlong
user32.AppendMenuW.argtypes = [wintypes.HMENU, wintypes.UINT, wintypes.UINT, wintypes.LPCWSTR]
user32.SetTimer.restype = ctypes.c_size_t
user32.GetLastInputInfo.argtypes = [ctypes.c_void_p]

WM_APP_TRAY = 0x8000 + 1
WM_TASKBAR_CREATED = None  # resolved at runtime via RegisterWindowMessage
TIMER_ID = 1
ICON_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "vox-tray-icon.ico")

# --- Gaming-mode toggle targets -------------------------------------------
# (exe to launch, extra args, process names killed on close)
BACKGROUND_APPS = [
    ("C:\\Program Files\\Backblaze\\bzbui.exe", "-quiet",
     ("bzbui", "bztransmit", "bzsched")),
    ("C:\\Users\\Vox\\AppData\\Local\\Programs\\Proton\\Drive\\ProtonDrive.exe", "-quiet",
     ("ProtonDrive",)),
    ("C:\\Users\\Vox\\AppData\\Local\\Programs\\LM Studio\\LM Studio.exe", "",
     ("LM Studio",)),
    ("C:\\Users\\Vox\\AppData\\Local\\Discord\\Discord.exe", "--processStart Discord.exe --process-start-args --start-inactive",
     ("Discord", "DiscordSystemHelper")),
]


def log(line: str):
    try:
        with open(LOG_PATH, "a", encoding="utf-8") as stream:
            stream.write(datetime.now().astimezone().isoformat(timespec="seconds") + "  " + line + "\n")
    except OSError:
        pass


def run_quiet(args, timeout=30):
    """Run schtasks/powershell hidden; raise on failure."""
    result = subprocess.run(args, capture_output=True, timeout=timeout,
                            creationflags=0x08000000)  # CREATE_NO_WINDOW
    if result.returncode != 0:
        raise RuntimeError(args[0] + " failed: " + result.stderr.decode(errors="replace").strip())
    return result


def set_tasks_enabled(enabled: bool):
    flag = "/ENABLE" if enabled else "/DISABLE"
    for task in ALL_TASKS:
        run_quiet([SCHTASKS, "/Change", "/TN", task, flag])


def stop_helper_processes():
    # End the helper tasks; never touches LM Studio or unrelated processes.
    for task in HELPER_TASKS:
        try:
            run_quiet([SCHTASKS, "/End", "/TN", task])
        except RuntimeError as error:
            log("end " + task + ": " + str(error))


BACKBLAZE_DIR = "C:\\Program Files\\Backblaze\\"


PURGE_TASK = "VoxGamingPurgeBackblaze"
PURGE_MODE_FILE = os.path.join(STATE_DIR, "purge-mode.txt")


def run_purge(mode: str):
    """Trigger the elevated Backblaze service purge/restore task ('stop'/'start').
    Mode travels via a file since scheduled tasks cannot take /run parameters."""
    try:
        with open(PURGE_MODE_FILE, "w", encoding="ascii") as stream:
            stream.write(mode)
    except OSError as error:
        log("bg purge mode write failed: " + str(error))
        return False
    try:
        run_quiet([PS, "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                   "-Command", "Start-ScheduledTask -TaskName '" + PURGE_TASK + "'"],
                  timeout=15)
        log("bg purge task triggered: " + PURGE_TASK + " mode=" + mode)
        return True
    except (RuntimeError, subprocess.SubprocessError) as error:
        log("bg purge task trigger failed: " + str(error))
        return False


def close_background_apps():
    """Gaming mode. Stops AND disables the elevated bzserv service via the
    SYSTEM purge task, then kills the user-level apps."""
    run_purge("stop")
    for name in ("ProtonDrive", "LM Studio", "Discord", "DiscordSystemHelper"):
        try:
            run_quiet(["taskkill", "/IM", name + ".exe", "/F", "/T"], timeout=20)
            log("bg kill " + name)
        except RuntimeError:
            pass  # not running; fine


def open_background_apps():
    """Re-launch the background apps with their quiet/tray-style flags.
    Backblaze comes back via the purge task (re-enables + starts bzserv),
    then the rest launch normally."""
    run_purge("start")
    for exe, args, _ in BACKGROUND_APPS:
        if "bzbui" in exe:
            continue  # handled by the service restore above
        if not os.path.exists(exe):
            log("bg launch missing exe: " + exe)
            continue
        try:
            subprocess.Popen([exe] + (args.split() if args else []),
                             creationflags=0x08000000,  # CREATE_NO_WINDOW
                             cwd=os.path.dirname(exe),
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            log("bg launch " + os.path.basename(exe))
        except OSError as error:
            log("bg launch failed " + exe + ": " + str(error))


def start_helper_tasks():
    for task in HELPER_TASKS:
        try:
            run_quiet([PS, "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                       "-Command", "Start-ScheduledTask -TaskName '" + task + "'"])
        except RuntimeError as error:
            log("start " + task + ": " + str(error))


def read_state() -> dict:
    try:
        with open(STATE_PATH, "r", encoding="utf-8") as stream:
            value = json.load(stream)
        if isinstance(value, dict) and type(value.get("disabled")) is bool:
            return value
    except (OSError, ValueError):
        pass
    return {"disabled": False}


def write_state(disabled: bool, bg_closed: bool | None = None):
    os.makedirs(STATE_DIR, exist_ok=True)
    state = read_state()
    if bg_closed is not None:
        state["bg_closed"] = bg_closed
    state["disabled"] = disabled
    state["changed_at"] = datetime.now().astimezone().isoformat()
    temporary = STATE_PATH + ".tmp"
    with open(temporary, "w", encoding="utf-8") as stream:
        stream.write(json.dumps(state))
    os.replace(temporary, STATE_PATH)


# ---------------------------------------------------------------- idle timer
class LASTINPUTINFO(ctypes.Structure):
    _fields_ = [("cbSize", wintypes.UINT), ("dwTime", wintypes.DWORD)]


def idle_seconds() -> float:
    info = LASTINPUTINFO()
    info.cbSize = ctypes.sizeof(info)
    if not user32.GetLastInputInfo(ctypes.byref(info)):
        return 0.0
    elapsed = (kernel32.GetTickCount() - info.dwTime) & 0xFFFFFFFF
    return elapsed / 1000.0


# ------------------------------------------------------------------- win32 tray
class NOTIFYICONDATAW(ctypes.Structure):
    _fields_ = [
        ("cbSize", wintypes.DWORD), ("hWnd", wintypes.HWND), ("uID", wintypes.UINT),
        ("uFlags", wintypes.UINT), ("uCallbackMessage", wintypes.UINT), ("hIcon", wintypes.HICON),
        ("szTip", wintypes.WCHAR * 128), ("dwState", wintypes.DWORD), ("dwStateMask", wintypes.DWORD),
        ("szInfo", wintypes.WCHAR * 256), ("uVersion", wintypes.UINT),
        ("szInfoTitle", wintypes.WCHAR * 64), ("dwInfoFlags", wintypes.DWORD),
        ("guidItem", ctypes.c_ubyte * 16), ("hBalloonIcon", wintypes.HICON),
    ]


NIF_MESSAGE, NIF_ICON, NIF_TIP, NIF_INFO = 0x1, 0x2, 0x4, 0x10
NIM_ADD, NIM_MODIFY, NIM_DELETE = 0x0, 0x1, 0x2
NIIF_INFO = 0x1


class POINT(ctypes.Structure):
    _fields_ = [("x", wintypes.LONG), ("y", wintypes.LONG)]


class MSG(ctypes.Structure):
    _fields_ = [
        ("hwnd", wintypes.HWND), ("message", wintypes.UINT), ("wParam", wintypes.WPARAM),
        ("lParam", wintypes.LPARAM), ("time", wintypes.DWORD), ("pt", POINT),
    ]


# GetMessageW needs the MSG structure defined above; declare signature here.
user32.GetMessageW.argtypes = [ctypes.POINTER(MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT]
shell32.Shell_NotifyIconW.restype = wintypes.BOOL
shell32.Shell_NotifyIconW.argtypes = [wintypes.DWORD, ctypes.POINTER(NOTIFYICONDATAW)]


class TrayApp:
    taskbar_created_msg = 0  # real value assigned in __init__ before window creation

    def __init__(self):
        self.taskbar_created_msg = user32.RegisterWindowMessageW("TaskbarCreated")
        self.disabled = read_state()["disabled"]
        self.bg_closed = bool(read_state().get("bg_closed", False))
        self.instance = kernel32.CreateMutexW(None, False, "VoxTrayKillSwitch")
        if kernel32.GetLastError() == 183:  # ERROR_ALREADY_EXISTS
            sys.exit(0)
        self._register_class()
        self.hwnd = self._create_window()
        self.icon = self._load_icon()
        self._add_tray_icon()
        user32.SetTimer(self.hwnd, TIMER_ID, 5000, None)  # idle check every 5 s
        self.sync_tasks_with_state()

    def _sync_background_apps(self):
        """Restore background apps only on an explicit Open (never auto-close
        or auto-open at startup beyond matching persisted closed state)."""
        if self.bg_closed:
            log("bg apps remain closed (persisted state)")

    def _load_icon(self):
        icon = None
        if os.path.exists(ICON_PATH):
            hicon = user32.LoadImageW(self.hinstance, ICON_PATH, 1,  # IMAGE_ICON
                                      0, 0, 0x10 | 0x1)  # LR_LOADFROMFILE | LR_DEFAULTSIZE
            if hicon:
                icon = hicon
        if not icon:
            icon = user32.LoadIconW(None, 32512)  # IDI_APPLICATION fallback
        return icon

    def _add_tray_icon(self):
        nid = NOTIFYICONDATAW()
        nid.cbSize = ctypes.sizeof(nid)
        nid.hWnd = self.hwnd
        nid.uID = 1
        nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP
        nid.uCallbackMessage = WM_APP_TRAY
        nid.hIcon = self.icon
        nid.szTip = "Vox LLM switch"
        if not shell32.Shell_NotifyIconW(NIM_ADD, ctypes.byref(nid)):
            raise OSError("Shell_NotifyIcon failed")

    def _register_class(self):
        class WNDCLASSW(ctypes.Structure):
            _fields_ = [("style", wintypes.UINT), ("lpfnWndProc", WNDPROC),
                        ("cbClsExtra", ctypes.c_int), ("cbWndExtra", ctypes.c_int),
                        ("hInstance", wintypes.HINSTANCE), ("hIcon", wintypes.HICON),
                        ("hCursor", wintypes.HANDLE), ("hbrBackground", wintypes.HBRUSH),
                        ("lpszMenuName", wintypes.LPCWSTR), ("lpszClassName", wintypes.LPCWSTR)]
        self.wndproc = WNDPROC(self._wndproc)
        wc = WNDCLASSW()
        wc.lpfnWndProc = self.wndproc
        wc.lpszClassName = "VoxLLMKillSwitch"
        wc.hInstance = kernel32.GetModuleHandleW(None)
        if not user32.RegisterClassW(ctypes.byref(wc)):
            raise OSError("RegisterClass failed")
        self.hinstance = wc.hInstance

    def _create_window(self):
        return user32.CreateWindowExW(0, "VoxLLMKillSwitch", "VoxLLMKillSwitch", 0,
                                      0, 0, 0, 0, None, None, self.hinstance, None)

    def _wndproc(self, hwnd, message, wparam, lparam):
        if message == WM_APP_TRAY:
            if lparam == 0x0204:  # WM_RBUTTONUP
                self.show_menu(hwnd)
            return 0
        if message == 0x0113:  # WM_TIMER
            self.check_auto_reenable()
            return 0
        if self.taskbar_created_msg and message == self.taskbar_created_msg:
            # Explorer restarted: re-register the vanished tray icon.
            try:
                self._add_tray_icon()
            except OSError:
                log("tray re-add after explorer restart failed")
            return 0
        return user32.DefWindowProcW(hwnd, message, wparam, lparam)

    def show_menu(self, hwnd):
        menu = user32.CreatePopupMenu()
        user32.AppendMenuW(menu, 0, 1, "Enable ALL Vox/Hermes LLM helpers")
        user32.AppendMenuW(menu, 0, 2, "Disable ALL Vox/Hermes LLM helpers")
        user32.AppendMenuW(menu, 0x800, 0, None)  # separator
        user32.AppendMenuW(menu, 0, 4, "Close background apps (Backblaze, Proton Drive, LM Studio, Discord)")
        user32.AppendMenuW(menu, 0, 5, "Reopen background apps")
        user32.AppendMenuW(menu, 0x800, 0, None)  # separator
        status = ("OFF - auto-ON after ~" + self._minutes_left_text() if self.disabled else "ON")
        user32.AppendMenuW(menu, 0x00000C00, 0, status)  # grayed + disabled
        bg_status = "Background apps CLOSED" if self.bg_closed else "Background apps running"
        user32.AppendMenuW(menu, 0x00000C00, 0, bg_status)  # grayed + disabled
        user32.AppendMenuW(menu, 0x800, 0, None)
        user32.AppendMenuW(menu, 0, 3, "Exit")
        point = POINT()
        user32.GetCursorPos(ctypes.byref(point))
        user32.SetForegroundWindow(hwnd)  # required for correct dismissal
        command = user32.TrackPopupMenuEx(menu, 0x0140, point.x, point.y, hwnd, None)
        # TPM_RETURNCMD=0x0100 | TPM_RIGHTBUTTON=0x0040
        user32.DestroyMenu(menu)
        user32.PostMessageW(hwnd, 0x0000, 0, 0)  # WM_NULL: focus cleanup; NEVER WM_CLOSE here
        if command == 1:
            self.do_enable(manual=True)
        elif command == 2:
            self.do_disable()
        elif command == 4:
            self.do_close_background()
        elif command == 5:
            self.do_open_background()
        elif command == 3:
            self.quit()

    def _minutes_left_text(self):
        seconds_left = max(0.0, AUTO_REENABLE_AFTER_IDLE_SECONDS - idle_seconds())
        return str(max(1, round(seconds_left / 60))) + " min idle"

    def balloon(self, title, text):
        nid = NOTIFYICONDATAW()
        nid.cbSize = ctypes.sizeof(nid)
        nid.hWnd = self.hwnd
        nid.uID = 1
        nid.uFlags = NIF_INFO
        nid.szInfoTitle = title
        nid.szInfo = text
        nid.dwInfoFlags = NIIF_INFO
        shell32.Shell_NotifyIconW(NIM_MODIFY, ctypes.byref(nid))

    def sync_tasks_with_state(self):
        """Reschedule tasks to match the persisted switch state."""
        try:
            set_tasks_enabled(not self.disabled)
            if self.disabled:
                stop_helper_processes()
            else:
                start_helper_tasks()
            log(("DISABLED" if self.disabled else "ENABLED") + " (state sync)")
        except (RuntimeError, OSError, subprocess.SubprocessError) as error:
            log("sync failed: " + str(error))
            self.balloon("Vox LLM switch", "Could not sync task state. See log.")

    def do_disable(self):
        try:
            set_tasks_enabled(False)
            stop_helper_processes()
            self.disabled = True
            write_state(True)
            log("DISABLED (manual)")
            self.balloon("Vox LLMs OFF", "Chat + transcript helpers disabled.\nAuto-ON after ~1 h idle.")
        except (RuntimeError, OSError, subprocess.SubprocessError) as error:
            log("disable failed: " + str(error))
            self.balloon("Vox LLM switch", "Disable failed. See log.")

    def do_enable(self, manual: bool):
        try:
            set_tasks_enabled(True)
            start_helper_tasks()
            self.disabled = False
            write_state(False)
            log("ENABLED (" + ("manual)" if manual else "idle timeout)"))
            self.balloon("Vox LLMs ON", "Chat + transcript helpers re-enabled.")
        except (RuntimeError, OSError, subprocess.SubprocessError) as error:
            log("enable failed: " + str(error))
            self.balloon("Vox LLM switch", "Enable failed. See log.")

    def check_auto_reenable(self):
        if self.disabled and idle_seconds() >= AUTO_REENABLE_AFTER_IDLE_SECONDS:
            self.do_enable(manual=False)

    def do_close_background(self):
        try:
            close_background_apps()
            self.bg_closed = True
            write_state(self.disabled, bg_closed=True)
            log("BG APPS CLOSED (manual)")
            self.balloon("Gaming mode", "Backblaze, Proton Drive, LM Studio, Discord closed.")
        except (RuntimeError, OSError, subprocess.SubprocessError) as error:
            log("bg close failed: " + str(error))
            self.balloon("Vox LLM switch", "Background close failed. See log.")

    def do_open_background(self):
        try:
            open_background_apps()
            self.bg_closed = False
            write_state(self.disabled, bg_closed=False)
            log("BG APPS REOPENED (manual)")
            self.balloon("Background apps", "Backblaze, Proton Drive, LM Studio, Discord relaunched.")
        except (RuntimeError, OSError, subprocess.SubprocessError) as error:
            log("bg open failed: " + str(error))
            self.balloon("Vox LLM switch", "Background reopen failed. See log.")

    def quit(self):
        nid = NOTIFYICONDATAW()
        nid.cbSize = ctypes.sizeof(nid)
        nid.hWnd = self.hwnd
        nid.uID = 1
        shell32.Shell_NotifyIconW(NIM_DELETE, ctypes.byref(nid))
        user32.PostQuitMessage(0)

    def run(self):
        msg = MSG()
        pointer = ctypes.byref(msg)
        while True:
            result = user32.GetMessageW(pointer, None, 0, 0)
            if result <= 0:  # WM_QUIT or error
                break
            user32.TranslateMessage(pointer)
            user32.DispatchMessageW(pointer)


def main():
    os.makedirs(STATE_DIR, exist_ok=True)
    try:
        TrayApp().run()
    except Exception as error:
        log("fatal: " + repr(error))
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
