"""The pointer itself, straight through the compositor: moved by exact pixels, and its place is known.

libinput isn't involved, so nothing speeds it up or slows it down on the way. A small Wayland client, only for
wlr-virtual-pointer (moving, buttons) and ext-image-copy-capture (where the pointer is, whoever moved it).
"""
import os
import select
import socket
import struct
import threading
import time

BUTTONS = {"left": 0x110, "right": 0x111, "middle": 0x112}
WANTED = {"wl_seat": 5, "wl_output": 4, "zwlr_virtual_pointer_manager_v1": 1, "zxdg_output_manager_v1": 3,
          "ext_output_image_capture_source_manager_v1": 1, "ext_image_copy_capture_manager_v1": 1}


def text(s):
    b = s.encode() + b"\0"
    return struct.pack("<I", len(b)) + b + b"\0" * (-len(b) % 4)


def fixed(v):
    return struct.pack("<i", round(v * 256))


class Desk:
    """Connects when first needed and again after the compositor restarts. Raises OSError if it can't."""

    def __init__(self):
        self.lock = threading.RLock()
        self.sock = None

    # ---- connection ----

    def _connect(self):
        if self.sock:
            return
        path = os.path.join(os.environ.get("XDG_RUNTIME_DIR", ""), os.environ.get("WAYLAND_DISPLAY", "wayland-0"))
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM | socket.SOCK_CLOEXEC)
        s.settimeout(2)
        try:
            s.connect(path)
            self.sock, self.next_id, self.globals, self.handlers = s, 2, [], {1: self._display}
            self.outputs, self.where, self.buffer = {}, None, b""
            registry = self._new(self._registry)
            self._send(1, 1, struct.pack("<I", registry))
            self._roundtrip()
            ids = {}
            for name, kind, version in self.globals:
                if kind in WANTED and (kind == "wl_output" or kind not in ids):
                    i = self._new()
                    v = min(version, WANTED[kind])
                    self._send(registry, 0, struct.pack("<I", name) + text(kind) + struct.pack("<II", v, i))
                    if kind == "wl_output":
                        self.outputs[i] = {"x": 0, "y": 0, "w": 0, "h": 0, "name": "", "pw": 0}
                        self.handlers[i] = lambda op, d, i=i: self._output(i, op, d)
                    else:
                        ids[kind] = i
            if not {"wl_seat", "zwlr_virtual_pointer_manager_v1", "zxdg_output_manager_v1"} <= ids.keys():
                raise OSError("the compositor offers no virtual pointer")
            for o in self.outputs:
                x = self._new(lambda op, d, o=o: self._xdg_output(o, op, d))
                self._send(ids["zxdg_output_manager_v1"], 1, struct.pack("<II", x, o))
            self.pointer = self._new()
            self._send(ids["zwlr_virtual_pointer_manager_v1"], 0, struct.pack("<II", ids["wl_seat"], self.pointer))
            self._roundtrip()
            if {"ext_output_image_capture_source_manager_v1", "ext_image_copy_capture_manager_v1"} <= ids.keys():
                real = self._new()
                self._send(ids["wl_seat"], 0, struct.pack("<I", real))
                for o in self.outputs:
                    source, session = self._new(), self._new(lambda op, d, o=o: self._cursor(o, op, d))
                    self._send(ids["ext_output_image_capture_source_manager_v1"], 0, struct.pack("<II", source, o))
                    self._send(ids["ext_image_copy_capture_manager_v1"], 1, struct.pack("<III", session, source, real))
            self._roundtrip()
        except (OSError, struct.error) as e:
            self._drop()
            raise OSError(f"no pointer: {e}")
        threading.Thread(target=self._listen, args=(s,), daemon=True).start()

    def _drop(self):
        s, self.sock, self.where = self.sock, None, None
        if s:
            s.close()

    def _new(self, handler=None):
        i, self.next_id = self.next_id, self.next_id + 1
        if handler:
            self.handlers[i] = handler
        return i

    def _send(self, obj, op, data=b""):
        self.sock.sendall(struct.pack("<IHH", obj, op, 8 + len(data)) + data)

    def _roundtrip(self):
        done = []
        self._send(1, 0, struct.pack("<I", self._new(lambda op, d: done.append(1))))
        while not done:
            self._read(self.sock)

    def _read(self, sock):
        data = sock.recv(65536)
        if not data:
            raise OSError("the compositor closed the connection")
        self.buffer += data
        while len(self.buffer) >= 8:
            obj, op, n = struct.unpack("<IHH", self.buffer[:8])
            if len(self.buffer) < n:
                break
            body, self.buffer = self.buffer[8:n], self.buffer[n:]
            h = self.handlers.get(obj)
            if h:
                h(op, body)

    def _listen(self, sock):
        while True:
            ready = select.select([sock], [], [], 5)[0] if sock.fileno() >= 0 else None
            with self.lock:
                if self.sock is not sock:
                    return
                if not ready:
                    continue
                try:
                    self._read(sock)
                except (OSError, struct.error):
                    self._drop()
                    return

    # ---- what the compositor says ----

    def _display(self, op, d):
        if op == 0:
            raise OSError("protocol error: " + d[12:].rstrip(b"\0").decode("utf-8", "replace"))

    def _registry(self, op, d):
        if op == 0:
            name, n = struct.unpack("<II", d[:8])
            self.globals.append((name, d[8:8 + n - 1].decode(), struct.unpack("<I", d[-4:])[0]))

    def _output(self, i, op, d):
        if op == 1 and struct.unpack("<I", d[:4])[0] & 1:
            self.outputs[i]["pw"] = struct.unpack("<i", d[4:8])[0]

    def _xdg_output(self, i, op, d):
        if op == 0:
            self.outputs[i]["x"], self.outputs[i]["y"] = struct.unpack("<ii", d)
        elif op == 1:
            self.outputs[i]["w"], self.outputs[i]["h"] = struct.unpack("<ii", d)
        elif op == 3:
            self.outputs[i]["name"] = d[4:].rstrip(b"\0").decode()

    def _cursor(self, i, op, d):
        if op == 1 and self.where and self.where[0] == i:
            self.where = None
        elif op == 2:
            self.where = (i, *struct.unpack("<ii", d))

    # ---- what others use ----

    def _do(self, *requests):
        """(op, data) on the pointer, as one step."""
        with self.lock:
            for again in (True, False):
                try:
                    self._connect()
                    now = struct.pack("<I", int(time.monotonic() * 1000) & 0xFFFFFFFF)
                    for op, data in requests:
                        self._send(self.pointer, op, now + data)
                    self._send(self.pointer, 4)
                    return
                except OSError:
                    self._drop()
                    if not again:
                        raise

    def move(self, dx, dy):
        """In logical pixels."""
        self._do((0, fixed(dx) + fixed(dy)))

    def button(self, down, name="left"):
        self._do((2, struct.pack("<II", BUTTONS[name], int(down))))

    def place(self):
        """Where the pointer is on the desktop, in logical pixels, or None if that isn't known."""
        with self.lock:
            self._connect()
            if not self.where:
                return None
            o = self.outputs[self.where[0]]
            scale = o["w"] / o["pw"] if o["pw"] else 1
            return o["x"] + self.where[1] * scale, o["y"] + self.where[2] * scale

    def go(self, x, y):
        """To an exact place. False if it didn't get there."""
        for _ in range(3):  # again if a hand on the mouse got in between
            at = self.place()
            if at is None:
                return False
            if abs(at[0] - x) < 2 and abs(at[1] - y) < 2:
                return True
            self.move(x - at[0], y - at[1])
            time.sleep(0.03)
        at = self.place()
        return at is not None and abs(at[0] - x) < 2 and abs(at[1] - y) < 2

    def on_screen(self, x, y):
        with self.lock:
            self._connect()
            return any(o["x"] <= x < o["x"] + o["w"] and o["y"] <= y < o["y"] + o["h"] for o in self.outputs.values())
