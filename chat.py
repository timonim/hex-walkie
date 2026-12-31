"""Getting to where you write, and from one chat to the next, without aiming.

A chat box's place is remembered per app, measured from the bottom of the window. It is learned when you click low in a
window and then dictate, or set with "chat box is here".
"""
import json
import os
import re
import time
from pathlib import Path

import commands
from commands import Action, Refused
from desk import Desk

DESK = Desk()
FILE = Path(__file__).resolve().parent / "chat-boxes.json"
FRESH = 120  # seconds between the click and the dictation
STEPS = [  # app, next, previous, new
    ("t3code", "ctrl+shift+bracketright", "ctrl+shift+bracketleft", "ctrl+n"),
    ("telegram", "ctrl+Tab", "ctrl+shift+Tab", None),
]
clicked = None  # (x, y, time) of the last click from the phone


def load():
    try:
        return json.loads(FILE.read_text())
    except (OSError, ValueError):
        return {}


def key_of(window):
    """The app, and in a browser also the site, as far as the title tells."""
    app = (window.get("app_id") or "").lower()
    if any(b in app for b in commands.BROWSERS):
        parts = [p.strip() for p in re.split(r"\s[-–—|/·]\s", window.get("title") or "") if p.strip()]
        if len(parts) > 1 and any(b in parts[-1].lower() for b in commands.BROWSERS):
            parts.pop()
        return f"{app} {parts[-1].lower()}" if parts else app
    return app


def click_happened():
    global clicked
    at = DESK.place()
    clicked = (*at, time.monotonic()) if at else None


def likely_box(w, x, y):
    """Chat boxes are low and in the middle; lists of chats are at the side, send buttons at the end."""
    return 0.35 <= (x - w["x"]) / w["w"] <= 0.88 and 0.78 <= (y - w["y"]) / w["h"] < 1


def save(w, x, y):
    boxes = load()
    boxes[key_of(w)] = {"across": round((x - w["x"]) / w["w"], 4), "up": round(w["y"] + w["h"] - y)}
    tmp = FILE.with_suffix(".tmp")
    tmp.write_text(json.dumps(boxes, ensure_ascii=False, indent=1))
    os.replace(tmp, FILE)


def dictated():
    """Text just went into the focused window. If a click led there, that was its chat box."""
    global clicked
    at, clicked = clicked, None
    if not at or time.monotonic() - at[2] > FRESH:
        return
    w = next((w for w in commands.ask_json("umbriel", "windows", "--json") if w.get("focused")), None)
    if w and w.get("w") and w.get("h") and likely_box(w, *at[:2]):
        save(w, *at[:2])


def set_here(pc):
    w = pc.need_window()

    def run():
        at = DESK.place()
        if not at or not (w["x"] <= at[0] < w["x"] + w["w"] and w["y"] <= at[1] < w["y"] + w["h"]):
            raise Refused("Point at the chat box first")
        save(w, *at)
    return Action(f"Chat box remembered for {pc.name(w)}", run, repeat=False)


def go(pc):
    w = pc.need_window()
    box = load().get(key_of(w))
    if not box:
        if "t3code" in w["app_id"].lower():
            return Action("Just dictate, T3 Code puts it in the message box", lambda: None)
        raise Refused(f"Click the chat box in {pc.name(w)} once and dictate. From then on Chat goes there")

    def run():
        x, y = w["x"] + box["across"] * w["w"], w["y"] + w["h"] - box["up"]
        if y < w["y"] or not DESK.on_screen(x, y):
            raise Refused("The chat box is off the screen")
        if not DESK.go(x, y):
            raise Refused("The pointer couldn't get to the chat box")
        DESK.button(True)
        time.sleep(0.02)
        DESK.button(False)
    return Action("Chat box", run)


def step(pc, way):
    """way: next, previous or new. Browsers and terminals have tabs instead."""
    w = pc.need_window()
    app = w["app_id"].lower()
    row = next((s for s in STEPS if s[0] in app), None)
    if row:
        combo = row[("next", "previous", "new").index(way) + 1]
    else:
        combo = {"next": "ctrl+Page_Down", "previous": "ctrl+Page_Up", "new": "ctrl+shift+t" if pc.is_terminal() else "ctrl+t"}[way] \
            if pc.is_browser() or pc.is_terminal() else None
    if not combo:
        raise Refused(f"No key for that is known in {pc.name(w)}")
    return commands.key_action(pc, combo, f"{way.capitalize()} chat" if row else f"{way.capitalize()} tab")
