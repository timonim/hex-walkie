"""The open connection behind the phone's touchpad screen: touches and keys in, the PC's windows out.

Phone to PC, big endian:  T count (slot x:u16 y:u16)*   K index down   F length window-id   W workspace-index
                          M dx:i16 dy:i16 (pointer, 1/8 pixels)   B down (left button)   C length command-text
                          S speed:i8 (older apps)   P
PC to phone: one JSON object per line, at least one a second so the phone notices a dead link.
"""
import json
import queue
import struct
import subprocess
import threading
import time

import commands

QUIET = 3  # seconds; the phone sends something every half second


def layout(windows, workspaces, names, terminals=()):
    """The windows of the focused workspace in strip order, and all open ones, or None if it can't be told."""
    here = next((s for s in workspaces if s.get("focused")), None)
    if here is None:
        return None
    shown = [w for w in windows if w.get("workspace") == here["id"] and not w.get("minimized") and not w.get("scratchpad")]
    shown.sort(key=lambda w: (w.get("floating", False), w.get("column", 0), w.get("row", 0), max(w.get("tab_index", 0), 0)))
    focused = (next((w for w in shown if w.get("focused")), {}).get("app_id") or "").lower()
    kind = ("terminal" if any(t in focused for t in terminals) else
            "browser" if any(b in focused for b in commands.BROWSERS) else "other" if focused else None)
    def tell(w):
        return {"id": w["id"], "name": names(w), "title": w.get("title") or "", "w": w.get("w", 0), "focused": bool(w.get("focused"))}

    return {
        "kind": kind,  # which keys are useful
        "windows": [tell(w) for w in shown],
        # every workspace; the ones here first, in strip order
        "open": [tell(w) for w in shown + [w for w in windows if w not in shown and not w.get("minimized") and not w.get("scratchpad")]],
        "workspaces": [{"index": s["index"], "focused": s is here, "windows": s.get("window_count", 0)}
                       for s in sorted(workspaces, key=lambda s: s["index"]) if s["output"] == here["output"]],
    }


class Live:
    def __init__(self, pad, rfile, wfile, terminals=(), on_key=lambda: None, on_command=None, desk=None,
                 on_click=lambda: None, keys=lambda: None):
        self.pad, self.rfile, self.wfile, self.terminals = pad, rfile, wfile, terminals
        self.on_key, self.on_command, self.desk, self.on_click = on_key, on_command, desk, on_click
        self.keys = keys  # what the phone's own keys are called now
        self.pressed = False
        self.pointer_off = False  # already reported
        self.todo = queue.Queue()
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
            threading.Thread(target=self.work, daemon=True).start()
            self.read()
        except (OSError, ValueError, EOFError):
            pass  # gone, or quiet for too long
        finally:
            self.pad.drop(self)
            self.press(False)
            self.closed.set()
            self.todo.put(None)

    def work(self):
        """Commands take a while, and the fingers shouldn't wait for them."""
        while (text := self.todo.get()) is not None and not self.closed.is_set():
            try:
                self.send({"reply": self.on_command(text)})
            except (OSError, ValueError):
                return

    def beat(self):
        told = self  # nothing yet; None is an answer too
        while True:
            try:
                now = self.keys()
                self.send({} if now == told else {"keys": now})
                told = now
            except (OSError, ValueError):
                return
            if self.closed.wait(1):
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
                self.on_key()
                self.pad.key(self, index, bool(down))
            elif kind == b"M":
                dx, dy = struct.unpack(">hh", self.take(4))
                self.point(lambda: self.desk.move(dx / 8, dy / 8))
            elif kind == b"B":
                self.press(bool(self.take(1)[0]))
            elif kind == b"F":
                self.compositor("window-focus-warp", self.take(self.take(1)[0]).decode("ascii", "replace"))
            elif kind == b"W":
                index = self.take(1)[0]
                if self.output:
                    self.compositor("workspace-switch", "--index", str(index), "--output", self.output)
            elif kind == b"C":
                self.todo.put(self.take(self.take(1)[0]).decode("utf-8", "replace"))
            elif kind == b"S":
                speed = struct.unpack("b", self.take(1))[0]
                self.set("input.touchpad.sensitivity", f"{max(-100, min(100, speed)) / 100:.2f}")
            elif kind != b"P":
                raise ValueError("bad frame")

    def point(self, act):
        try:
            act()
            self.pointer_off = False
        except OSError as e:
            if not self.pointer_off and not self.closed.is_set():
                self.pointer_off = True
                self.send({"error": f"The pointer doesn't work: {e}"})

    def press(self, down):
        if down == self.pressed:
            return
        self.pressed = down
        self.point(lambda: self.desk.button(down))
        if not down:
            self.on_key()
            self.point(self.on_click)

    def set(self, key, value):
        try:
            commands.sh("umbriel", "config", "set", key, value, timeout=2)
        except commands.Refused as e:
            self.send({"error": str(e)})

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
                    now = layout(state["windows"], state["workspaces"], name, self.terminals)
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
    """Content moves with the fingers, as on the phone, and a drag survives lifting the thumb for a moment.
    Only where Umbriel's config doesn't say otherwise, and only until Umbriel restarts."""
    for key, value in (("natural_scroll", "true"), ("drag_lock", '"timeout"')):
        try:
            if commands.sh("umbriel", "config", "get", "input.touchpad." + key, timeout=2).strip() == "null":
                commands.sh("umbriel", "config", "set", "input.touchpad." + key, value, timeout=2)
        except commands.Refused as e:
            print(f"[hex-walkie] {key} not set: {e}", flush=True)
