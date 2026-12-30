"""The phone as a touchpad and a few keys.

It is a real multi-touch touchpad to the PC, so tapping, scrolling and the compositor's own three- and four-finger
gestures come from libinput and Umbriel, not from here. Needs write access to /dev/uinput.
"""
import math
import os
import threading
import time

from evdev import AbsInfo, UInput, ecodes as e

UNITS = 40  # per mm; must match TouchActivity.java
WIDTH_MM, HEIGHT_MM = 68, 170  # wider would switch on palm rejection at the sides, and the bottom sixth, which the
#                                phone's pad never reaches, is where libinput suspects resting thumbs
SLOTS = 5
# Wi-Fi delivers touches in bursts. Several moves within a millisecond look like an impossibly fast finger, which
# libinput throws away, so moves are written at least this far apart and only the latest one counts.
GAP = 0.007
FASTEST = 500 * UNITS  # per second, for the same reason: a quicker finger is followed at this speed
TOOLS = (e.BTN_TOOL_FINGER, e.BTN_TOOL_DOUBLETAP, e.BTN_TOOL_TRIPLETAP, e.BTN_TOOL_QUADTAP, e.BTN_TOOL_QUINTTAP)

# Order is the protocol: TouchActivity.java sends the index.
KEYS = (e.KEY_ESC, e.KEY_TAB, e.KEY_ENTER, e.KEY_BACKSPACE, e.KEY_LEFT, e.KEY_RIGHT, e.KEY_UP, e.KEY_DOWN,
        e.KEY_LEFTCTRL, e.KEY_LEFTSHIFT, e.KEY_LEFTALT, e.KEY_LEFTMETA)


class Touchpad:
    def __init__(self):
        name = "Hex Walkie" + os.environ.get("HEX_WALKIE_DEVICE", "")
        x, y = WIDTH_MM * UNITS, HEIGHT_MM * UNITS
        self.max = (x, y)
        self.pad = UInput({
            e.EV_KEY: [e.BTN_LEFT, e.BTN_TOUCH, *TOOLS],
            e.EV_ABS: [
                (e.ABS_X, AbsInfo(0, 0, x, 0, 0, UNITS)), (e.ABS_Y, AbsInfo(0, 0, y, 0, 0, UNITS)),
                (e.ABS_MT_SLOT, AbsInfo(0, 0, SLOTS - 1, 0, 0, 0)),
                (e.ABS_MT_TRACKING_ID, AbsInfo(0, 0, 65535, 0, 0, 0)),
                (e.ABS_MT_POSITION_X, AbsInfo(0, 0, x, 0, 0, UNITS)),
                (e.ABS_MT_POSITION_Y, AbsInfo(0, 0, y, 0, 0, UNITS)),
            ],
        }, name=name + " touchpad", bustype=e.BUS_VIRTUAL, vendor=0x4857, product=1,
            input_props=[e.INPUT_PROP_POINTER, e.INPUT_PROP_BUTTONPAD])
        # Another product id, or libinput would treat them as one laptop and block the pad while a key is down.
        self.keyboard = UInput({e.EV_KEY: list(KEYS)}, name=name + " keys", bustype=e.BUS_VIRTUAL, vendor=0x4857, product=2)
        self.lock = threading.RLock()
        self.owner = None  # the connection in charge; a newer one takes over
        self.touching = {}  # slot -> (x, y)
        self.held = set()
        self.tracking = 0
        self.moved_at = 0.0
        self.pending = None  # a move that came too soon after the last one
        self.wake = threading.Condition(self.lock)
        threading.Thread(target=self._pace, daemon=True).start()

    def take(self, owner):
        with self.lock:
            self._release()
            self.owner = owner

    def drop(self, owner):
        """The phone left or went quiet: nothing may stay pressed."""
        with self.lock:
            if self.owner is owner:
                self._release()
                self.owner = None

    def _release(self):
        self.pending = None
        self._frame({})
        for k in sorted(self.held):
            self.keyboard.write(e.EV_KEY, k, 0)
        if self.held:
            self.keyboard.syn()
        self.held.clear()

    def key(self, owner, index, down):
        with self.lock:
            if owner is not self.owner or index >= len(KEYS):
                return
            k = KEYS[index]
            if down == (k in self.held):
                return
            (self.held.add if down else self.held.discard)(k)
            self.keyboard.write(e.EV_KEY, k, int(down))
            self.keyboard.syn()

    def frame(self, owner, contacts):
        """All fingers on the pad right now: {slot: (x, y)}."""
        with self.lock:
            if owner is not self.owner:
                return
            now = {s: (min(x, self.max[0]), min(y, self.max[1])) for s, (x, y) in contacts.items() if s < SLOTS}
            self.pending = None
            if time.monotonic() - self.moved_at >= GAP:
                self._move(now)
                return
            if now.keys() != self.touching.keys():  # fingers landing or lifting can't wait, but their moves can
                self._frame({s: self.touching.get(s, p) for s, p in now.items()})
            if now != self.touching:
                self.pending = now
                self.wake.notify()

    def _pace(self):
        with self.lock:
            while True:
                left = self.moved_at + GAP - time.monotonic()
                if self.pending is None:
                    self.wake.wait()
                elif left > 0:
                    self.wake.wait(left)
                else:
                    now, self.pending = self.pending, None
                    self._move(now)

    def _move(self, target):
        """Writes the fingers' new places, or a step towards them if they are too far; the rest follows."""
        room = FASTEST * min(0.03, time.monotonic() - self.moved_at)
        now = {}
        for s, (x, y) in target.items():
            if s in self.touching:
                x0, y0 = self.touching[s]
                far = math.hypot(x - x0, y - y0)
                if far > room:
                    x, y = round(x0 + (x - x0) * room / far), round(y0 + (y - y0) * room / far)
            now[s] = (x, y)
        self._frame(now)
        if now != target:
            self.pending = target
            self.wake.notify()

    def _frame(self, now):
        before = self.touching
        if now == before:
            return
        w = self.pad.write
        for slot in sorted(before.keys() | now.keys()):
            if before.get(slot) == now.get(slot):
                continue
            w(e.EV_ABS, e.ABS_MT_SLOT, slot)
            if slot not in now:
                w(e.EV_ABS, e.ABS_MT_TRACKING_ID, -1)
                continue
            if slot not in before:
                self.tracking = (self.tracking + 1) % 65536
                w(e.EV_ABS, e.ABS_MT_TRACKING_ID, self.tracking)
            w(e.EV_ABS, e.ABS_MT_POSITION_X, now[slot][0])
            w(e.EV_ABS, e.ABS_MT_POSITION_Y, now[slot][1])
        if len(now) != len(before):
            if before:
                w(e.EV_KEY, TOOLS[len(before) - 1], 0)
            if now:
                w(e.EV_KEY, TOOLS[len(now) - 1], 1)
            if bool(now) != bool(before):
                w(e.EV_KEY, e.BTN_TOUCH, int(bool(now)))
        if now:
            x, y = now[min(now)]
            w(e.EV_ABS, e.ABS_X, x)
            w(e.EV_ABS, e.ABS_Y, y)
        self.pad.syn()
        self.touching = now
        self.moved_at = time.monotonic()
