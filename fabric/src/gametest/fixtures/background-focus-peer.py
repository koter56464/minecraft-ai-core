import ctypes
import json
import sys
import time
from urllib import error, request
from ctypes import wintypes as w
from pathlib import Path
import tkinter as tk

title, log_path = sys.argv[1:3]
log_path = Path(log_path)
root = tk.Tk()
root.title(title)
root.geometry("300x80+40+40")
root.resizable(False,False)
root.wm_attributes("-alpha",0.9)
tk.Label(root,text="C4 real-focus verification").pack(pady=23)
root.update_idletasks()
user = ctypes.WinDLL("user32")
user.SetForegroundWindow.argtypes = [w.HWND]
user.SetForegroundWindow.restype = w.BOOL
user.GetForegroundWindow.restype = w.HWND
user.SwitchToThisWindow.argtypes = [w.HWND, w.BOOL]
user.SwitchToThisWindow.restype = None
user.GetAncestor.argtypes = [w.HWND,w.UINT]
user.GetAncestor.restype = w.HWND
hwnd = user.GetAncestor(root.winfo_id(),2)
assert hwnd
(log_path.parent / "focus-window.ready").write_text(str(hwnd))
deadline=time.monotonic()+180
returned = False
stop_sent = False

def verify_authenticated_stop(payload):
    config = json.loads((log_path.parent / "config/mcpfabric.config.json").read_text(encoding="utf-8-sig"))
    url = f"http://127.0.0.1:{config['port']}/rpc"
    body = json.dumps({
        "method": "command.run",
        "params": {"command": f"mcaicore-c4-bridge emergency-stop {payload} native-probe-estop"},
    }).encode()
    headers = {"Content-Type": "application/json"}
    try:
        with request.urlopen(request.Request(url, body, headers), timeout=2):
            raise AssertionError("Bridge accepted an unauthenticated stop")
    except error.HTTPError as failure:
        if failure.code != 401:
            raise
    headers["Authorization"] = "Bearer " + config["token"]
    with request.urlopen(request.Request(url, body, headers), timeout=3) as response:
        result = json.load(response)["result"]
    assert result["success"] and result["resultValue"] == 1
    (log_path.parent / "bridge-stop-verified.txt").write_text("Unauthorized request rejected. Authenticated stop queued.\n")

def poll():
    global returned, stop_sent
    if time.monotonic() > deadline:
        root.destroy()
        return
    if log_path.is_file():
        for line in log_path.read_text(encoding="utf-8",errors="replace").splitlines():
            if "C4_NATIVE_FOCUS_SWITCH_READY" in line and not returned and user.GetForegroundWindow() != hwnd:
                if not user.SetForegroundWindow(hwnd):
                    user.SwitchToThisWindow(hwnd, True)
            if "C4_NATIVE_BRIDGE_STOP_REQUEST=" in line and not stop_sent:
                stop_sent = True
                try:
                    verify_authenticated_stop(line.rsplit("=", 1)[1])
                except Exception as failure:
                    (log_path.parent / "bridge-stop-verified.txt").write_text(type(failure).__name__)
            if "C4_NATIVE_FOCUS_RETURN_HWND=" in line and not returned:
                target=int(line.rsplit("=",1)[1])
                if user.GetForegroundWindow()==hwnd or user.GetForegroundWindow()==target:
                    user.SetForegroundWindow(target)
                    returned=True
            if 'C4_NATIVE_FOCUS_SPRINT_PASSED' in line or 'C4_NATIVE_FOCUS_SPRINT_FAILED' in line:
                root.destroy()
                return
    root.after(100,poll)
root.after(50,poll)
root.mainloop()
