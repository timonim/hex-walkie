"""The open connection behind the phone's touchpad screen: touches and keys in, the PC's windows out.

Phone to PC, big endian:  T count (slot x:u16 y:u16)*   K index down   F length window-id   W workspace-index   P
PC to phone: one JSON object per line, at least one a second so the phone notices a dead link.
"""
import json
import struct
import subprocess
import threading
import time

import commands

QUIET = 3  # seconds; the phone sends something every half second


def layout(windows, workspaces, names):
    """The focused workspace's windows in strip order, or None if it can't be told."""
    here = next((s for s in workspaces if s.get("focused")), None)
    if here is None:
        return None
    shown = [w for w in windows if w.get("workspace") == here["id"] and not w.get("minimized") and not w.get("scratchpad")]
    shown.sort(key=lambda w: (w.get("floating", False), w.get("column", 0), w.get("row", 0), max(w.get("tab_index", 0), 0)))
    return {
        "windows": [{"id": w["id"], "name": names(w), "title": w.get("title") or "", "w": w.get("w", 0),
                     "focused": bool(w.get("focused"))} for w in shown],
        "workspaces": [{"index": s["index"], "focused": s is here, "windows": s.get("window_count", 0)}
                       for s in sorted(workspaces, key=lambda s: s["index"]) if s["output"] == here["output"]],
    }


class Live:
    def __init__(self, pad, rfile, wfile):
        self.pad, self.rfile, self.wfile = pad, rfile, wfile
        self.sending = threading.Lock()
        self.closed = threading.Event()
        self.output = None  # of the focused workspace

    def send(self, obj):
        with self.sending:
            self.wfile.write(json.dumps(obj, ensure_ascii=False).encode() + b"\n")
            self.wfile.flush()

    def run(self):
        watcher = threading.Thread(target=self.watch, daemon=True)
        beat = threading.Thread(target=self.beat, daemon=True)
        self.pad.take(self)
        try:
            follow_fingers()
            watcher.start()
            beat.start()
            self.read()
        except (OSError, ValueError, EOFError):
            pass  # gone, or quiet for too long
        finally:
            self.pad.drop(self)
            self.closed.set()

    def beat(self):
        while not self.closed.wait(1):
            try:
                self.send({})
            except (OSError, ValueError):
                return

    def take(self, n):
        data = self.rfile.read(n)
        if data is None or len(data) < n:
            raise EOFError
        return data

    def read(self):
        while self.pad.owner is self:
            kind = self.take(1)
            if kind == b"T":
                n = self.take(1)[0]
                if n > 10:
                    raise ValueError("bad frame")
                self.pad.frame(self, {s: (x, y) for s, x, y in struct.iter_unpack(">BHH", self.take(5 * n))})
            elif kind == b"K":
                index, down = self.take(2)
                self.pad.key(self, index, bool(down))
            elif kind == b"F":
                self.compositor("window-focus", self.take(self.take(1)[0]).decode("ascii", "replace"))
            elif kind == b"W":
                index = self.take(1)[0]
                if self.output:
                    self.compositor("workspace-switch", "--index", str(index), "--output", self.output)
            elif kind != b"P":
                raise ValueError("bad frame")

    def compositor(self, *args):
        try:
            commands.sh("umbriel", "msg", *args, timeout=2)
        except commands.Refused as e:
            self.send({"error": str(e)})

    def watch(self):
        """Passes on the window strip whenever it changes."""
        apps, names = None, {}

        def name(w):
            nonlocal apps
            app_id = w.get("app_id") or ""
            if app_id not in names:
                if apps is None:
                    apps = commands.installed_apps()
                app = commands.owner(apps, app_id)
                names[app_id] = app["name"] if app else app_id.split(".")[-1] or "–"
            return names[app_id]

        while not self.closed.is_set():
            state, last = {}, None
            proc = None
            try:
                proc = subprocess.Popen(["umbriel", "subscribe", "windows,workspaces"], stdin=subprocess.DEVNULL,
                                        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                threading.Thread(target=lambda p=proc: (self.closed.wait(), p.terminate()), daemon=True).start()
                for line in proc.stdout:
                    msg = json.loads(line)
                    state[msg.get("event")] = msg.get("data")
                    if not (state.get("windows") is not None and state.get("workspaces") is not None):
                        continue
                    self.output = next((s["output"] for s in state["workspaces"] if s.get("focused")), None)
                    now = layout(state["windows"], state["workspaces"], name)
                    if now != last:
                        last = now
                        self.send({"strip": now})
            except (OSError, ValueError, KeyError, TypeError) as e:
                if not self.closed.is_set():
                    print(f"[hex-walkie] window list: {type(e).__name__}: {e}", flush=True)
            finally:
                if proc:
                    proc.terminate()
                    proc.wait()
            self.output = None
            try:
                self.send({"strip": None})  # unknown from here on
            except (OSError, ValueError):
                return
            self.closed.wait(2)


def follow_fingers():
    """Content moves with the fingers, as on the phone, unless Umbriel's config says otherwise."""
    try:
        if commands.sh("umbriel", "config", "get", "input.touchpad.natural_scroll", timeout=2).strip() == "null":
            commands.sh("umbriel", "config", "set", "input.touchpad.natural_scroll", "true", timeout=2)
    except commands.Refused as e:
        print(f"[hex-walkie] natural scrolling not set: {e}", flush=True)
