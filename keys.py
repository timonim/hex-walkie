"""The phone's two keys that everyone sets up for themselves: one app to go to, and ready messages to send there.

Changed on the phone (More > Your keys) and kept in keys.json. Without that file: T3 Code, if it is installed.
"""
import json
import os
import re
import time
from pathlib import Path

import chat
import commands
from commands import Action, Refused

FILE = Path(__file__).resolve().parent / "keys.json"
WHERE = "More > Your keys on the phone"
SHORTCUTS = ("next", "previous", "new", "search")

DEFAULT = {
    "app": None,  # a desktop file id; None: not chosen
    "label": "App",
    "shortcuts": {},  # only those that differ from what is known about the app, as in "Ctrl+Tab"
    "go": "Go",
    # The first is for a tap; the others lie clockwise from the right. [what the menu says, what is sent], or None.
    "replies": [["Go ahead", "Go ahead."], ["Yes", "Yes."], ["Commit", "Commit this."],
                ["Status", "Where are we? Give me a short summary."], ["Test it", "Test it, and fix what doesn't work."],
                ["No", "No."], ["Explain", "Explain that more simply."], ["Continue", "Continue."],
                ["You choose", "Do what you recommend."]],
}
KNOWN = [  # part of the app id, what one conversation is called, next, previous, new, search
    ("t3code", "thread", "Ctrl+Shift+]", "Ctrl+Shift+[", "Ctrl+N", "Ctrl+K"),
    ("telegram", "chat", "Ctrl+Tab", "Ctrl+Shift+Tab", "", "Ctrl+K"),
]
BROWSER = ("tab", "Ctrl+PageDown", "Ctrl+PageUp", "Ctrl+T", "")
TERMINAL = ("tab", "Ctrl+PageDown", "Ctrl+PageUp", "Ctrl+Shift+T", "")
OTHER = ("chat", "", "", "", "")

MODS = {"ctrl": "ctrl", "control": "ctrl", "shift": "shift", "alt": "alt", "super": "logo", "win": "logo", "meta": "logo"}
NAMES = {
    "tab": "Tab", "enter": "Return", "return": "Return", "esc": "Escape", "escape": "Escape", "space": "space",
    "backspace": "BackSpace", "delete": "Delete", "insert": "Insert", "home": "Home", "end": "End",
    "pageup": "Page_Up", "pagedown": "Page_Down", "up": "Up", "down": "Down", "left": "Left", "right": "Right",
    "[": "bracketleft", "]": "bracketright", ",": "comma", ".": "period", "/": "slash", "\\": "backslash", ";": "semicolon",
    "'": "apostrophe", "`": "grave", "-": "minus", "=": "equal",
    **{f"f{n}": f"F{n}" for n in range(1, 13)},
}


def combo(typed):
    """"Ctrl+Shift+]" as commands.keys wants it."""
    *mods, key = [p.strip().lower() for p in typed.split("+")]
    known = NAMES.get(key) or (key if re.fullmatch(r"[a-z0-9]", key) else None)
    if not known or any(m not in MODS for m in mods):
        raise Refused(f"“{typed}” isn't a shortcut I know. Write it like Ctrl+Shift+Tab")
    return "+".join([*dict.fromkeys(MODS[m] for m in mods), known])


def facts(app_id, terminals):
    """What one conversation is called in this app, and its shortcuts."""
    app_id = (app_id or "").lower()
    row = next((k[1:] for k in KNOWN if k[0] in app_id), None)
    if not row:
        row = BROWSER if any(b in app_id for b in commands.BROWSERS) else TERMINAL if any(t in app_id for t in terminals) else OTHER
    return row[0], dict(zip(SHORTCUTS, row[1:]))


# ---- the file ----

def default(apps):
    t3 = next((a for a in apps if "t3code" in (a["id"] + a["wmclass"]).lower()), None)
    return {**DEFAULT, "app": t3["id"], "label": "T3"} if t3 else dict(DEFAULT)


def load(apps):
    try:
        given = json.loads(FILE.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return default(apps)
    except (OSError, ValueError) as e:
        raise Refused(f"Can't read {FILE.name}: {e}")
    try:
        return check(given)
    except Refused as e:
        raise Refused(f"{FILE.name}: {e}")


def words(value, what, most, empty=False):
    if value is None and empty:
        return ""
    if not isinstance(value, str):
        raise Refused(f"{what} isn't text")
    # One line: a line break would press Enter in a terminal.
    value = " ".join("".join(c if c.isprintable() else " " for c in value).split())
    if not value and not empty:
        raise Refused(f"{what} is empty")
    if len(value) > most:
        raise Refused(f"{what} is too long: {most} characters at most")
    return value


def same(label):
    return " ".join(label.casefold().split())


def check(given):
    """The same, cleaned up, or Refused with what is wrong."""
    if not isinstance(given, dict) or not isinstance(given.get("shortcuts") or {}, dict) or not isinstance(given.get("replies"), list):
        raise Refused("That isn't in the right form")
    out = {"app": words(given.get("app"), "The app", 200, empty=True) or None,
           "label": words(given.get("label"), "The app key's name", 8), "go": words(given.get("go"), "The message key's name", 8),
           "shortcuts": {}, "replies": []}
    for name in SHORTCUTS:
        typed = words((given.get("shortcuts") or {}).get(name), f"The shortcut for {name}", 40, empty=True)
        if typed:
            combo(typed)
            out["shortcuts"][name] = typed
    seen = set()
    for i, r in enumerate((given["replies"] + [None] * 9)[:9]):
        label, text = r if isinstance(r, list) and len(r) == 2 else (None, None)
        label, text = words(label, "A menu name", 14, empty=True), words(text, "A message", 500, empty=True)
        if not label and not text:
            if i == 0:
                raise Refused("The message for a tap is empty")
            out["replies"].append(None)
            continue
        if not text:
            raise Refused(f"“{label}” has no message")
        if not label:
            raise Refused(f"“{text[:30]}” has no name for the menu")
        if same(label) in seen:
            raise Refused(f"Two messages are called “{label}”")
        seen.add(same(label))
        out["replies"].append([label, text])
    return out


def save(given):
    """None goes back to the defaults."""
    if given is None:
        FILE.unlink(missing_ok=True)
        return
    good = check(given)
    tmp = FILE.with_suffix(".tmp")
    tmp.write_text(json.dumps(good, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    os.replace(tmp, FILE)


# ---- what the phone is told ----

def shortcuts(k, terminals):
    noun, known = facts(k["app"], terminals)
    return noun, {name: k["shortcuts"].get(name) or known[name] for name in SHORTCUTS}


def shown(terminals, apps):
    """For the keys themselves."""
    k = load(apps)
    noun, short = shortcuts(k, terminals)
    return {"label": k["label"], "go": k["go"], "noun": noun, "can": [n for n in SHORTCUTS if short[n]],
            "replies": [r[0] if r else None for r in k["replies"]]}


def to_edit(pc):
    """For the screen that changes them."""
    open_ids = {a["id"] for a in map(pc.app_of, pc.windows) if a}
    apps = [{"id": a["id"], "name": a["name"], "open": a["id"] in open_ids, "known": facts(a["id"] + " " + a["wmclass"], pc.terminals)[1]}
            for a in pc.apps if not a["terminal"]]  # those have the terminal's window, not their own
    apps.sort(key=lambda a: (not a["open"], a["name"].casefold()))
    return {"keys": load(pc.apps), "apps": apps, "none": facts(None, ())[1]}


_told = (None, None, 0)  # what the file was like, what was told, when


def told(terminals):
    """shown(), or None if there is something wrong with the file. Cheap enough to ask every second."""
    global _told
    try:
        s = FILE.stat()
        now = (s.st_mtime_ns, s.st_size)
    except OSError:
        now = ()
    if _told[0] != now or time.monotonic() - _told[2] > 60:  # an app may have been installed
        try:
            _told = (now, shown(terminals, commands.installed_apps()), time.monotonic())
        except Refused as e:
            if _told[0] != now:
                print(f"[hex-walkie] {e}", flush=True)
            _told = (now, None, time.monotonic())
    return _told[1]


# ---- what the keys do ----

send = None  # set by server.py: send(text, joined) pastes and presses Enter
unsent = lambda: False  # also: whether a dictation still waits in front of the cursor


def pressed(pc, what):
    """what: app, next, previous, new, search, or "reply " and a name from the menu."""
    k = load(pc.apps)
    if not k["app"]:
        raise Refused(f"No app is chosen for this key yet: {WHERE}")
    app = next((a for a in pc.apps if a["id"] == k["app"]), None)
    if not app:
        raise Refused(f"{k['app']} isn't installed. Choose another app: {WHERE}")
    if what.startswith("reply "):
        return reply(pc, k, app, what[6:])
    if what == "app":
        return visit(pc, app)
    if what not in SHORTCUTS:
        raise Refused("The phone asked for something unknown")
    noun, short = shortcuts(k, pc.terminals)
    if not short[what]:
        raise Refused(f"No shortcut is set for that in {app['name']}: {WHERE}")
    label = f"Search {app['name']}" if what == "search" else f"{what.capitalize()} {k['label']} {noun}"
    return visit(pc, app, combo(short[what]), label)


def in_front(pc, app):
    owner = pc.app_of(pc.focused) if pc.focused else None
    return bool(owner and owner["id"] == app["id"])


def visit(pc, app, keys=None, label=None):
    """To the app from anywhere, then press keys there. Already there and no keys: to its chat box."""
    if in_front(pc, app):
        if keys:
            return commands.key_action(pc, keys, label)
        if "t3code" in pc.focused["app_id"].lower() or chat.load().get(chat.key_of(pc.focused)):
            return chat.go(pc)
        # Terminals have no chat box to click, and elsewhere its place may not be known; you are there all the same.
        return Action(f"Already in {app['name']}", lambda: None, repeat=False)
    w = next((w for w in pc.windows if (pc.app_of(w) or {}).get("id") == app["id"]), None)
    if not w:
        return Action(f"Opening {app['name']}", commands.launch(app), repeat=False)

    def run():
        commands.sh("umbriel", "msg", "window-focus", w["id"])
        if not keys:
            return
        until = time.monotonic() + 1
        while not any(o["id"] == w["id"] and o.get("focused") for o in commands.ask_json("umbriel", "windows", "--json")):
            if time.monotonic() > until:  # never press keys in another app
                raise Refused(f"{app['name']} didn't come to the front")
            time.sleep(0.03)
        time.sleep(0.05)
        commands.keys(keys)()
    return Action(label or app["name"], run)


def reply(pc, k, app, name):
    """Only into the conversation you can see: from another app it just brings the right one to the front."""
    r = next((r for r in k["replies"] if r and same(r[0]) == same(name)), None)
    if not r:  # the phone's menu was older than the file
        raise Refused(f"There is no message called “{name}” any more. Nothing was sent")
    text, joined = r[1], unsent()
    if in_front(pc, app):
        # T3 Code puts a paste in its message box by itself; elsewhere click the box first, if its place is known.
        box = None if "t3code" in pc.focused["app_id"].lower() or not chat.load().get(chat.key_of(pc.focused)) else chat.go(pc)

        def run():
            if box:
                box.run()
                time.sleep(0.1)
            send(text, joined)
        return Action(f"Sent to {k['label']}: {text}", run, repeat=False)
    there = visit(pc, app)

    def bring():
        there.run()
        raise Refused(f"Not sent yet: here is {app['name']}. Check it, then once more")
    return Action(f"Go to {app['name']} first", bring, repeat=False)
