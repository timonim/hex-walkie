"""A virtual mouse, for scrolling and clicking. Needs write access to /dev/uinput (the "input" group)."""
import os
import threading
import time

from evdev import UInput, ecodes as e


class Pointer:
    def __init__(self):
        self.lock = threading.Lock()
        self.ui = UInput({
            e.EV_KEY: [e.BTN_LEFT, e.BTN_RIGHT, e.BTN_MIDDLE],
            e.EV_REL: [e.REL_X, e.REL_Y, e.REL_WHEEL, e.REL_HWHEEL, e.REL_WHEEL_HI_RES, e.REL_HWHEEL_HI_RES],
        }, name="Hex Walkie" + os.environ.get("HEX_WALKIE_DEVICE", "") + " pointer")

    def click(self, button="left", times=1):
        code = {"left": e.BTN_LEFT, "right": e.BTN_RIGHT, "middle": e.BTN_MIDDLE}[button]
        with self.lock:
            for _ in range(times):
                for value in (1, 0):
                    self.ui.write(e.EV_KEY, code, value)
                    self.ui.syn()
                    time.sleep(0.02)

    def scroll(self, notches, horizontal=False):
        """Positive is down or right."""
        wheel, fine = (e.REL_HWHEEL, e.REL_HWHEEL_HI_RES) if horizontal else (e.REL_WHEEL, e.REL_WHEEL_HI_RES)
        step = (1 if notches > 0 else -1) * (1 if horizontal else -1)
        with self.lock:
            for _ in range(abs(notches)):
                self.ui.write(e.EV_REL, wheel, step)
                self.ui.write(e.EV_REL, fine, step * 120)
                self.ui.syn()
                time.sleep(0.008)
