#!/usr/bin/env python3
"""What each phrase should be understood as. Decides only: nothing here touches the PC.

test_commands.py            check the phrases as written
test_commands.py heard.tsv  check "phrase <tab> what Hex heard" lines instead
"""
import json
import sys
from pathlib import Path
import commands as c
import keys as k
import live

CASES = [
    # phrase, focused app, expected action ("?" = confirmation needed, "!" = must be refused)
    ("open Zen", "ghostty", "Go to Zen Browser"), ("go to the terminal", "zen", "Go to Ghostty"),
    ("go to the browser", "ghostty", "Go to Zen Browser"), ("switch to T3 code", "zen", "Go to T3 Code"),
    ("open Telegram", "zen", "Opening Telegram"), ("open the calculator", "zen", "Opening Calculator"),
    ("launch Steam", "zen", "Opening Steam"), ("open files", "zen", "Opening Files"),
    ("open a new terminal", "zen", "Opening Ghostty"), ("open Google Chrome", "zen", "Opening Google Chrome"),
    ("open YouTube", "ghostty", "Opening youtube in the browser"), ("go to github.com", "zen", "Opening github.com"),
    ("switch to bird desk", "zen", "Go to Ghostty"), ("open flurble", "zen", "!"),
    ("close window", "zen", "?Close Zen Browser"), ("close this window please", "ghostty", "?Close Ghostty"),
    ("other window", "zen", "Previous window"), ("next window", "zen", "Next window"),
    ("window left", "zen", "Window left"), ("focus right", "zen", "Window right"),
    ("window three", "zen", "Go to Ghostty"), ("go to the first window", "ghostty", "Go to Zen Browser"),
    ("window nine", "zen", "!"),
    ("move window left", "zen", "Move window left"), ("full screen", "zen", "Toggle full screen"),
    ("maximize", "zen", "Toggle maximize"), ("make it wider", "zen", "Make window wider"),
    ("overview", "zen", "Toggle overview"), ("show all windows", "zen", "Toggle all windows"), ("center the window", "zen", "Center window"),
    ("next workspace", "zen", "next workspace"), ("workspace two", "zen", "Workspace 2"),
    ("go to workspace one", "zen", "Workspace 1"), ("workspace nine", "zen", "!"),
    ("move window to workspace two", "zen", "Move window to workspace 2"), ("last workspace", "zen", "Last workspace"),
    ("scroll down", "zen", "Scroll down"), ("scroll up a little", "zen", "Scroll up a little"),
    ("scroll down a lot", "zen", "Scroll down a lot"), ("scroll to the top", "zen", "Scroll to the top"),
    ("scroll to the bottom", "zen", "Scroll to the bottom"), ("page down", "zen", "Page Down"),
    ("scroll down three times", "zen", "Scroll down ×3"),
    ("new tab", "zen", "New tab"), ("close tab", "zen", "Close tab"), ("close tab", "ghostty", "?Close tab in Ghostty"),
    ("next tab", "zen", "Next tab"), ("previous tab", "zen", "Previous tab"), ("tab three", "zen", "Tab 3"),
    ("reopen tab", "zen", "Reopen tab"), ("last tab", "zen", "Last tab"), ("go to the second tab", "zen", "Tab 2"),
    ("next chat", "t3code", "Next chat"), ("previous thread", "t3code", "Previous chat"), ("new thread", "t3code", "New chat"),
    ("t3 chat", "zen", "T3 Code"), ("t3 chat", "t3code", "Just dictate, T3 Code puts it in the message box"),
    ("next t3 thread", "zen", "Next T3 thread"), ("previous t3 thread", "t3code", "Previous T3 thread"),
    ("new t3 thread", "ghostty", "New T3 thread"), ("search t3", "zen", "Search T3 Code"),
    ("tell t3 go ahead", "t3code", "Sent to T3: Go ahead."), ("tell T3 yes", "t3code", "Sent to T3: Yes."),
    ("tell t3 go ahead", "zen", "Go to T3 Code first"),
    ("next chat", "zen", "Next tab"), ("chat box is here", "zen", "Chat box remembered for Zen Browser"),
    ("chat box", "zen", "!"), ("chat box", "t3code", "Just dictate, T3 Code puts it in the message box"),
    ("go back", "zen", "Back"), ("refresh the page", "zen", "Refresh"), ("zoom in", "zen", "Zoom in"),
    ("copy", "zen", "Copy"), ("paste", "ghostty", "Paste"), ("undo", "zen", "Undo"), ("undo", "ghostty", "!"),
    ("select all", "zen", "Select all"), ("save", "zen", "Save"), ("save", "ghostty", "!"),
    ("delete word", "zen", "Delete word"),
    ("enter", "zen", "Enter"), ("press enter", "zen", "Press Enter"), ("escape", "zen", "Escape"),
    ("down three", "zen", "Down ×3"), ("tab", "zen", "Tab"), ("backspace five times", "zen", "Backspace ×5"),
    ("press control L", "zen", "Press Ctrl+L"), ("press control shift T", "zen", "Press Ctrl+Shift+T"),
    ("press control C", "ghostty", "Press Ctrl+C"), ("press control D", "ghostty", "?Press Ctrl+D in Ghostty"),
    ("press control Q", "zen", "?Press Ctrl+Q in Zen Browser"), ("press alt F4", "zen", "?Press Alt+F4 in Zen Browser"),
    ("press control alt delete", "zen", "!"), ("press super Q", "zen", "!"),
    ("volume thirty", "zen", "Change volume"), ("set the volume to fifty percent", "zen", "Change volume"),
    ("volume up", "zen", "Change volume"), ("turn the volume down", "zen", "Change volume"),
    ("volume two hundred", "zen", "!"), ("mute", "zen", "Change volume"), ("unmute", "zen", "Change volume"),
    ("pause", "zen", "Pause"), ("play music", "zen", "Play"), ("next song", "zen", "Next track"),
    ("take a screenshot", "zen", "Screenshot of the screen"),
    ("lock the screen", "zen", "?Lock the PC (unlocking needs the keyboard)"),
    ("find invoice", "zen", "Find “invoice”"), ("search for best pizza in Tel Aviv", "zen", "Searching for “best pizza in Tel Aviv”"),
    ("what can I say", "zen", c.HELP),
    ("click", "zen", "click"), ("double click", "zen", "Double click"), ("right click this", "zen", "right click"),
    ("copy this line", "zen", "Copy this line"), ("copy this word", "ghostty", "Copy this word"), ("select this line", "zen", "Select this line"),
    ("remember this as work mode", "zen", "Remember “work mode”: Zen Browser, T3 Code, Ghostty"),
    ("remember this as next tab", "zen", "!"), ("save as morning", "zen", "?Replace “morning”: Zen Browser, T3 Code, Ghostty"),
    ("morning", "zen", "“morning”"), ("start morning", "zen", "“morning”"), ("forget morning", "zen", "?Forget “morning”"),
    ("forget evening", "zen", "!"), ("good morning everyone", "zen", "!"),
    # Ordinary speech must do nothing.
    ("I think we should close the window before it rains", "zen", "!"), ("so I was going to the store", "zen", "!"),
    ("delete all my files", "zen", "!"), ("thank you", "zen", "!"), ("run rm minus rf", "ghostty", "!"),
    ("nest workspace", "zen", "next workspace"), ("window lift", "zen", "Window left"),
    ("the next one is better", "zen", "!"), ("scroll through the list", "zen", "!"), ("close the door", "zen", "!"),
    ("what a nice window", "zen", "!"), ("he moved to the left", "zen", "!"), ("volume of the box", "zen", "!"),
    ("window", "zen", "!"), ("the top five", "zen", "!"),
    ("close the deal with them tomorrow", "zen", "!"), ("yeah", "zen", "!"),
]
WINDOWS = [("zen", "Home / X — Zen Browser"), ("com.t3tools.T3Code", "Hex Walkie"), ("com.mitchellh.ghostty", "BirdDesk CLI v3.3.4")]


class FakePC(c.PC):
    installed = c.installed_apps()

    def __init__(self, focused):
        self.terminals = ("ghostty",)
        self.windows = [{"id": str(i), "app_id": a, "title": t, "focused": focused in a.lower(), "workspace": "a", "column": i} for i, (a, t) in enumerate(WINDOWS)]
        self.focused = next(w for w in self.windows if w["focused"])
        self._apps = self.installed


c.chat().load = lambda: {}
k.FILE = Path("/nonexistent")  # the defaults, whatever is set up here
c.load_mine = lambda: {"morning": ["app:zen", "next tab"]}
c.workspaces = lambda: (lambda s: (s[0], s))([{"id": str(i), "index": i, "output": "DP-1"} for i in (1, 2)])


def decide(text, focused):
    try:
        a = c.understand(FakePC(focused.lower()), text)
        return ("?" if a.confirm else "") + a.label
    except c.Refused as e:
        return f"! {e}"


if __name__ == "__main__":
    heard = {}
    if len(sys.argv) > 1:
        for line in open(sys.argv[1], encoding="utf-8"):
            phrase, _, text = line.rstrip("\n").partition("\t")
            heard.setdefault(phrase, []).append(text)
    bad = total = 0
    for phrase, focused, want in CASES:
        for text in heard.get(phrase, []) if heard else [phrase]:
            total += 1
            got = decide(text, focused)
            if not (got.startswith("!") if want == "!" else got == want):
                bad += 1
                print(f"{phrase!r} heard {text!r} in {focused}: wanted {want!r}, got {got!r}")
    def w(i, ws, **more): return {"id": i, "app_id": i, "workspace": ws, "output": "A", **more}
    strip = live.layout([w("far", "2"), w("b", "1", column=1, focused=True), w("a", "1"), w("hid", "2", minimized=True), w("pad", "1", scratchpad="s")],
                        [{"id": "1", "index": 1, "output": "A", "focused": True}, {"id": "2", "index": 2, "output": "A"}], lambda x: x["id"])
    total += 1
    if [[x["id"] for x in strip[k]] for k in ("windows", "open")] != [["a", "b"], ["a", "b", "far"]]:
        bad += 1
        print("wrong windows:", strip)
    def expect(got, want, what):
        global total, bad
        total += 1
        if got != want:
            bad += 1
            print(f"{what}: wanted {want!r}, got {got!r}")
    def press(what, focused):
        try:
            return k.pressed(FakePC(focused), what).label
        except c.Refused as e:
            return f"! {e}"
    def refused(**change):
        try:
            k.check({**json.loads(json.dumps(k.DEFAULT)), **change})
            return False
        except c.Refused:
            return True
    for label, text in k.DEFAULT["replies"]:  # each one the phone offers
        expect(press("reply " + label, "t3code"), "Sent to T3: " + text, label)
    mine = k.check({"app": "com.mitchellh.ghostty", "label": "Claude", "go": "Say", "shortcuts": {"search": "ctrl + shift+ F"},
                    "replies": [["Thanks", "Thanks!\nrm -rf"], None, ["כן", "כן, תמשיך"]]})
    expect(mine["replies"][0][1], "Thanks! rm -rf", "a line break would press Enter")
    k.load = lambda apps: mine
    expect(press("reply thanks", "ghostty"), "Sent to Claude: Thanks! rm -rf", "own message")
    expect(press("reply כן", "ghostty"), "Sent to Claude: כן, תמשיך", "Hebrew message")
    expect(press("reply Go ahead", "ghostty")[:1], "!", "a message that is gone")
    expect(press("next", "zen"), "Next Claude tab", "known shortcut")
    expect(press("search", "ghostty"), "Search Ghostty", "own shortcut")
    expect(k.shown(("ghostty",), [])["can"], ["next", "previous", "new", "search"], "shortcuts told to the phone")
    expect(k.combo("Ctrl+Shift+]"), "ctrl+shift+bracketright", "shortcut")
    for what, wrong in {"shortcut": {"shortcuts": {"next": "Ctrl+Banana"}}, "name": {"label": "much too long"}, "no tap": {"replies": []},
                        "twice": {"replies": [["Yes", "a"], ["yes", "b"]]}, "no text": {"replies": [["Yes", ""]]}, "form": {"replies": "x"}}.items():
        expect(refused(**wrong), True, "should be refused: " + what)
    expect(press("app", "ghostty"), "Already in Ghostty", "tapped while there, with no chat box known")
    expect(press("app", "zen"), "Ghostty", "tapped from another app")
    mine = {**mine, "app": None}
    expect(press("app", "zen")[:1], "!", "no app chosen")
    print(f"{total - bad}/{total} right")
    sys.exit(bool(bad))
