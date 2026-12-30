"""A virtual mouse, for scrolling. Needs write access to /dev/uinput (the "input" group)."""
import threading
import time

from evdev import UInput, ecodes as e


class Pointer:
    def __init__(self):
        self.lock = threading.Lock()
        self.ui = UInput({
            e.EV_KEY: [e.BTN_LEFT, e.BTN_RIGHT, e.BTN_MIDDLE],
            e.EV_REL: [e.REL_X, e.REL_Y, e.REL_WHEEL, e.REL_HWHEEL, e.REL_WHEEL_HI_RES, e.REL_HWHEEL_HI_RES],
        }, name="Hex Walkie pointer")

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
