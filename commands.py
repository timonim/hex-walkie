"""Spoken English commands: what was said -> one of a fixed set of actions.

`understand()` only decides; nothing happens until the returned Action's `run` is called. Speech never becomes a
shell command: spoken words are only used to pick an open window or installed app, as a web search, or as search text.
"""
import configparser
import difflib
import json
import os
import re
import shlex
import subprocess
import time
import urllib.parse
from pathlib import Path

try:
    from pointer import Pointer
    POINTER, POINTER_ERROR = Pointer(), None
except Exception as err:  # no evdev, no permission, no uinput: everything but scrolling still works
    POINTER, POINTER_ERROR = None, str(err)

BROWSERS = ("zen", "firefox", "chrome", "chromium", "vivaldi", "helium", "ladybird", "brave", "ardia")

# Spoken name -> desktop entry, for names that aren't the app's own.
ALIASES = {
    "terminal": "com.mitchellh.ghostty", "ghosty": "com.mitchellh.ghostty", "console": "com.mitchellh.ghostty",
    "browser": "zen", "web browser": "zen", "then": "zen", "zan": "zen", "xen": "zen", "zenn": "zen",
    "file manager": "org.gnome.Nautilus", "nautilus": "org.gnome.Nautilus", "folders": "org.gnome.Nautilus",
    "chrome": "google-chrome", "t3": "t3code", "tea 3 code": "t3code", "tee 3 code": "t3code", "t 3 chat": "t3code",
    "cloud": "com.anthropic.Claude", "clod": "com.anthropic.Claude", "tick tick": "com.ticktick.TickTick",
}
SITES = {
    "youtube": "https://www.youtube.com", "gmail": "https://mail.google.com", "email": "https://mail.google.com",
    "my email": "https://mail.google.com", "github": "https://github.com", "google": "https://www.google.com",
    "twitter": "https://x.com", "x": "https://x.com", "reddit": "https://www.reddit.com",
    "google maps": "https://www.google.com/maps", "maps": "https://www.google.com/maps",
    "google drive": "https://drive.google.com", "google calendar": "https://calendar.google.com",
    "whatsapp": "https://web.whatsapp.com", "chatgpt": "https://chatgpt.com", "chat gpt": "https://chatgpt.com",
}

# Your own commands: {"work mode": ["app:zen", "app:com.mitchellh.ghostty", "scroll down"]}. A step is an app to go to
# or open, or anything you could say.
MINE = Path(__file__).resolve().parent / "my-commands.json"

HELP = ("open Zen · go to terminal · close window · next workspace · workspace 2 · window left · full screen · "
        "scroll down · scroll to top · new tab · close tab · tab 3 · go back · refresh · copy · paste · undo · "
        "enter · escape · down 3 · press control L · find … · search for … · volume 30 · mute · pause · "
        "next song · screenshot · click · copy this line · scratch that · remember this as work mode · again")


class Refused(Exception):
    """Nothing was done; the message says why."""


class Action:
    def __init__(self, label, run, confirm=False, repeat=True):
        self.label = label      # what will happen, e.g. "Close Zen Browser"
        self.run = run          # does it; may return a more exact label
        self.confirm = confirm  # hard to undo, so ask first
        self.repeat = repeat    # makes sense with "again" and "3 times"


# ---- the PC ----

def sh(*cmd, timeout=5):
    try:
        res = subprocess.run(cmd, stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise Refused(f"{cmd[0]} timed out")
    except OSError as e:
        raise Refused(f"{cmd[0]} failed: {e}")
    if res.returncode != 0:
        detail = (res.stderr or res.stdout).decode("utf-8", "replace").strip()[:200]
        raise Refused(f"{cmd[0]} failed: {detail or 'exit ' + str(res.returncode)}")
    return res.stdout.decode("utf-8", "replace")


def ask_json(*cmd):
    try:
        return json.loads(sh(*cmd))
    except ValueError:
        raise Refused(f"{cmd[0]} gave an unreadable answer")


class PC:
    """What is open and installed right now. Read once per command."""

    def __init__(self, terminals=()):
        self.terminals = terminals
        self.windows = ask_json("umbriel", "windows", "--json")
        self.focused = next((w for w in self.windows if w.get("focused")), None)
        self._apps = None

    @property
    def apps(self):
        if self._apps is None:
            self._apps = installed_apps()
        return self._apps

    def need_window(self):
        if not self.focused:
            raise Refused("No window is focused on the PC")
        return self.focused

    def app_of(self, window):
        """The installed app a window belongs to, or None."""
        return owner(self.apps, window.get("app_id") or "")

    def name(self, window):
        app = self.app_of(window)
        return app["name"] if app else (window.get("app_id") or "window").split(".")[-1]

    def is_terminal(self):
        return any(t in self.need_window()["app_id"].lower() for t in self.terminals)

    def is_browser(self):
        return any(b in self.need_window()["app_id"].lower() for b in BROWSERS)


def owner(apps, app_id):
    wid = app_id.lower()
    return next((a for a in apps if wid and wid in (a["id"].lower(), a["wmclass"].lower())), None)


def installed_apps():
    dirs = [os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share")]
    dirs += (os.environ.get("XDG_DATA_DIRS") or "/usr/local/share:/usr/share").split(":")
    dirs += ["/var/lib/flatpak/exports/share", os.path.expanduser("~/.local/share/flatpak/exports/share")]
    apps, seen = [], set()
    for d in dict.fromkeys(dirs):
        for f in sorted(Path(d, "applications").glob("*.desktop")):
            if f.stem in seen:
                continue
            seen.add(f.stem)  # the first directory wins, also when it hides the app
            ini = configparser.RawConfigParser(strict=False, delimiters=("=",), comment_prefixes=("#",))
            ini.optionxform = str
            try:
                ini.read_string(f.read_text(encoding="utf-8", errors="replace"))
                e = ini["Desktop Entry"]
            except (OSError, configparser.Error, KeyError):
                continue
            if "true" in (e.get("NoDisplay", "").lower(), e.get("Hidden", "").lower()) or not e.get("Name"):
                continue
            apps.append({"id": f.stem, "name": e["Name"], "wmclass": e.get("StartupWMClass", ""),
                         "terminal": e.get("Terminal", "").lower() == "true", "exec": e.get("Exec", "")})
    return apps


def umbriel(*args):
    return lambda: sh("umbriel", "msg", *args) and None


def spawn(*argv):
    """Through the compositor, so the new window is allowed to take focus."""
    return umbriel("spawn", shlex.join(argv))


def launch(app):
    if app["terminal"]:
        argv = [a for a in shlex.split(app["exec"]) if not re.fullmatch(r"%\w", a)]
        return spawn("ghostty", "-e", *argv)
    return spawn("gtk-launch", app["id"])


def keys(combo, times=1):
    """keys("ctrl+shift+t"); names are XKB keysyms."""
    *mods, key = combo.split("+")
    cmd = ["wtype"]
    for m in mods:
        cmd += ["-M", m]
    for _ in range(times):
        cmd += ["-k", key]
    for m in reversed(mods):
        cmd += ["-m", m]
    return lambda: sh(*cmd) and None


# ---- understanding ----

UNITS = {w: i for i, w in enumerate(
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen "
    "seventeen eighteen nineteen".split())}
TENS = {w: 10 * i for i, w in enumerate("twenty thirty forty fifty sixty seventy eighty ninety".split(), 2)}
ORDINALS = {w: str(i) for i, w in enumerate("first second third fourth fifth sixth seventh eighth ninth".split(), 1)}


def numbers(words):
    out = []
    i = 0
    while i < len(words):
        w = words[i]
        if w in TENS:
            n = TENS[w]
            if i + 1 < len(words) and 1 <= UNITS.get(words[i + 1], 0) <= 9:
                i += 1
                n += UNITS[words[i]]
            out.append(str(n))
        elif w in UNITS:
            out.append(str(UNITS[w]))
        elif w == "hundred":
            if out and out[-1] == "1":
                out.pop()
            out.append("100")
        else:
            out.append(w)
        i += 1
    return out


POLITE_START = re.compile(r"^(?:please|okay|ok|hey|now|and|so|uh|um|can you|could you|let's|i want to|just) ")
POLITE_END = re.compile(r" (?:please|now|for me|thanks|thank you)$")


def polite(s):
    while True:
        t = POLITE_END.sub("", POLITE_START.sub("", s))
        if t == s:
            return s
        s = t


def normalize(text):
    s = text.lower().replace("’", "'").replace("%", " percent").replace("per cent", "percent").replace("-", " ").replace("+", " plus ")
    s = re.sub(r"[^\w\s'.]", " ", s)
    s = re.sub(r"(?<!\w)\.|\.(?!\w)", " ", s)
    s = polite(" ".join(s.split()))
    return " ".join(w for w in numbers(s.split()) if w not in ("the", "a", "an", "my"))


# How the speech model tends to write short commands. Only applied where the words can't mean anything else.
MISHEARD = [
    (r"\b(new|next|previous|close|reopen|last|first) (?:tap|tabs|top|tub)\b", r"\1 tab"),
    (r"^tap (\d+)$", r"tab \1"),
    (r"^(?:tap|tob)$", "tab"),
    (r"^we open tab$", "reopen tab"),
    (r"^safe$", "save"),
    (r"^(?:newt|moot)$", "mute"),
    (r"^(?:clothes|clothe|closed|closes) ", "close "),
    (r"\bwork ?(?:space|spaces|base|place)\b", "workspace"),
    (r"\b(workspace|tab) (?:to|too)$", r"\1 2"),
    (r"\b(workspace|tab) for$", r"\1 4"),
    (r"\bfull screen\b", "fullscreen"),
    (r"\bscreen shot\b", "screenshot"),
    (r"^(?:on|un) mute$", "unmute"),
    (r"^(?:scrolled|scrolls|scrawl|scroll it) ", "scroll "),
    (r"^(?:pays|paused|paws|pose)$", "pause"),
    (r"^(?:paced|pasted|based|taste)$", "paste"),
    (r"^(?:copied|coffee)$", "copy"),
]

KEY_NAMES = {
    "enter": "Return", "return": "Return", "escape": "Escape", "esc": "Escape", "tab": "Tab", "space": "space",
    "spacebar": "space", "space bar": "space", "backspace": "BackSpace", "back space": "BackSpace", "delete": "Delete",
    "up": "Up", "down": "Down", "left": "Left", "right": "Right", "up arrow": "Up", "down arrow": "Down",
    "left arrow": "Left", "right arrow": "Right", "arrow up": "Up", "arrow down": "Down", "arrow left": "Left",
    "arrow right": "Right", "home": "Home", "end": "End", "page up": "Page_Up", "page down": "Page_Down",
    "plus": "plus", "minus": "minus", "slash": "slash", "period": "period", "dot": "period", "comma": "comma",
    "insert": "Insert", **{f"f{i}": f"F{i}" for i in range(1, 13)}, **{f"f {i}": f"F{i}" for i in range(1, 13)},
}
# Letters are often written as words.
LETTERS = {"sea": "c", "see": "c", "tea": "t", "tee": "t", "are": "r", "you": "u", "why": "y", "ex": "x", "bee": "b",
           "be": "b", "el": "l", "jay": "j", "kay": "k", "pea": "p", "queue": "q", "eye": "i", "oh": "o", "ess": "s",
           "ef": "f", "gee": "g", "zed": "z", "zee": "z", "dee": "d", "em": "m", "en": "n", "ay": "a", "vee": "v"}
MODS = {"control": "ctrl", "ctrl": "ctrl", "shift": "shift", "alt": "alt", "alternate": "alt", "option": "alt"}
SHOW = {"Return": "Enter", "Page_Up": "Page Up", "Page_Down": "Page Down", "BackSpace": "Backspace", "space": "Space"}


def show(combo):
    return "+".join(SHOW.get(p, p.capitalize()) for p in combo.split("+"))


def key_action(pc, combo, label=None, times=1, confirm=False):
    pc.need_window()
    what = label or show(combo)
    if times > 1:
        what += f" ×{times}"
    return Action(what, keys(combo, times), confirm=confirm)


def press(pc, spoken):
    words = [w for w in spoken.split() if w not in ("plus", "and", "key")] or spoken.split()
    mods = []
    while words and words[0] in MODS:
        m = MODS[words.pop(0)]
        if m not in mods:
            mods.append(m)
    rest = " ".join(words)
    key = KEY_NAMES.get(rest) or LETTERS.get(rest) or (rest if re.fullmatch(r"[a-z0-9]", rest) else None)
    if not key:
        raise Refused(f"I don't know the key “{spoken}”")
    if key.startswith("F") and key[1:].isdigit() and "ctrl" in mods and "alt" in mods or \
            {"ctrl", "alt"} <= set(mods) and key in ("Delete", "BackSpace"):
        raise Refused("That key combination isn't allowed by voice")
    combo = "+".join(mods + [key])
    risky = "ctrl" in mods and key in ("q", "w") or combo == "alt+F4" or combo == "ctrl+d" and pc.is_terminal()
    return key_action(pc, combo, "Press " + show(combo) + (f" in {pc.name(pc.focused)}" if risky else ""),
                      confirm=risky)


def edit(pc, normal, terminal, label):
    """A shortcut that terminals have differently, or (None) where it would do something else entirely."""
    combo = terminal if pc.is_terminal() else normal
    if not combo:
        raise Refused(f"“{label}” doesn't work in a terminal")
    return key_action(pc, combo, label)


def close_tab(pc):
    w = pc.need_window()
    combo = "ctrl+shift+w" if pc.is_terminal() else "ctrl+w"
    # A browser can reopen a tab. Elsewhere it may end a program or close the whole window.
    return key_action(pc, combo, "Close tab" if pc.is_browser() else f"Close tab in {pc.name(w)}",
                      confirm=not pc.is_browser())


def scroll(pc, direction, amount):
    w = pc.need_window()
    if not POINTER:
        raise Refused(f"Scrolling is off: {POINTER_ERROR}")
    notches = {"little": 2, None: 5, "lot": 15, "end": 150}[amount]
    if direction in ("up", "left"):
        notches = -notches

    def run():
        sh("umbriel", "msg", "window-focus-warp", w["id"])  # the wheel goes to whatever is under the pointer
        time.sleep(0.04)
        POINTER.scroll(notches, direction in ("left", "right"))
    how = {"little": " a little", "lot": " a lot"}.get(amount, "")
    where = {"up": "to the top", "down": "to the bottom"}[direction] if amount == "end" else direction
    return Action(f"Scroll {where}{how}", run)


def close_window(pc):
    w = pc.need_window()
    # By id, so the confirmation closes this window even if another has focus by then.
    return Action(f"Close {pc.name(w)}", umbriel("window-close", w["id"]), confirm=True, repeat=False)


def nth_window(pc, n):
    """Counted along the strip of the focused window's workspace, from the left."""
    space = pc.need_window().get("workspace")
    columns = {}
    for w in pc.windows:
        if w.get("workspace") == space and not w.get("floating") and not w.get("minimized") and not w.get("scratchpad"):
            columns.setdefault(w.get("column", 0), []).append(w)
    if not 1 <= n <= len(columns):
        raise Refused(f"There is no window {n} here")
    column = columns[sorted(columns)[n - 1]]
    w = next((w for w in column if w.get("visible")), column[0])
    return Action(f"Go to {pc.name(w)}", umbriel("window-focus", w["id"]), repeat=False)


def workspaces():
    spaces = ask_json("umbriel", "workspaces", "--json")
    here = next((s for s in spaces if s.get("focused")), None)
    if not here:
        raise Refused("Can't tell which workspace is active")
    return here, [s for s in spaces if s["output"] == here["output"]]


def workspace(n, move=False):
    here, spaces = workspaces()
    if not any(s["index"] == n for s in spaces):  # the compositor would go to the last one instead
        raise Refused(f"There is no workspace {n}")
    verb = "window-move-to-workspace" if move else "workspace-switch"
    return Action(f"Move window to workspace {n}" if move else f"Workspace {n}",
                  umbriel(verb, "--index", str(n), "--output", here["output"]), repeat=False)


def step_workspace(direction, move=False):
    before = workspaces()[0]

    def run():
        sh("umbriel", "msg", ("window-move-to-workspace-" if move else "workspace-") + direction)
        after = workspaces()[0]
        if after["id"] == before["id"]:
            raise Refused(f"There is no {direction} workspace")
        return f"Moved window to workspace {after['index']}" if move else f"Workspace {after['index']}"
    return Action(f"{'Move window to ' if move else ''}{direction} workspace", run)


SINK = "@DEFAULT_AUDIO_SINK@"


def volume(*args):
    def run():
        sh("wpctl", *args)
        out = sh("wpctl", "get-volume", SINK)
        m = re.search(r"([\d.]+)", out)
        if not m:
            raise Refused("Volume changed, but the PC didn't say to what")
        return f"Volume {float(m[1]):.0%}" + (" (muted)" if "MUTED" in out else "")
    return Action("Change volume", run)


def set_volume(n):
    if not 0 <= n <= 100:
        raise Refused("Volume goes from 0 to 100")
    return volume("set-volume", SINK, f"{n / 100:.2f}")


def web(url, label):
    if not re.match(r"https?://", url):
        raise Refused("Not a web address")
    return Action(label, spawn("xdg-open", url), repeat=False)


def squash(s):
    return re.sub(r"[^a-z0-9]", "", " ".join(numbers(s.lower().replace("-", " ").split())))


def likeness(said, name):
    """0 to 1: how well a spoken name fits a real one."""
    a, b = squash(said), squash(name)
    if not a or not b:
        return 0
    if a == b:
        return 1
    if len(a) >= 3 and a in [squash(w) for w in re.split(r"[\s\-_.]+", name)]:
        return 0.95
    if len(a) >= 4 and b.startswith(a):
        return 0.9
    r = difflib.SequenceMatcher(None, a, b).ratio()
    return r if min(len(a), len(b)) >= 4 else r * 0.85


GOOD = 0.78


def best_app(pc, said):
    target = ALIASES.get(said)
    if target:
        app = next((a for a in pc.apps if a["id"] == target), None)
        if app:
            return app, 1
    scored = [(max(likeness(said, a["name"]), likeness(said, a["id"].split(".")[-1])), a) for a in pc.apps]
    score, app = max(scored, key=lambda x: x[0], default=(0, None))
    return (app, score) if score >= GOOD else (None, score)


def go_to(pc, said, new=False, only_open=False):
    said = re.sub(r" (?:window|app|application)$", "", said)
    app, score = best_app(pc, said)
    if not new:
        matches = []
        for w in pc.windows:
            owner = pc.app_of(w)
            s = score if app and owner and owner["id"] == app["id"] else likeness(said, pc.name(w))
            title = w.get("title") or ""
            if s < GOOD and len(squash(said)) >= 4 and squash(said) in squash(title):
                s = 0.9
            if s >= GOOD:
                matches.append((s, w))
        if matches:
            top = max(s for s, _ in matches)
            same = [w for s, w in matches if s == top]
            # Said again, it moves on to the app's next window.
            at = next((i for i, w in enumerate(same) if w.get("focused")), -1)
            w = same[(at + 1) % len(same)]
            return Action(f"Go to {pc.name(w)}", umbriel("window-focus", w["id"]))
    if only_open:
        raise Refused(f"No open window called “{said}”")
    if app:
        return Action(f"Opening {app['name']}", launch(app), repeat=False)
    if said in SITES:
        return web(SITES[said], f"Opening {said} in the browser")
    raise Refused(f"No app or window called “{said}”")


def find(pc, words):
    pc.need_window()
    combo = "ctrl+shift+f" if pc.is_terminal() else "ctrl+f"
    if not words:
        return key_action(pc, combo, "Find")

    def run():
        keys(combo)()
        time.sleep(0.25)
        sh("wtype", "--", words)
    return Action(f"Find “{words}”", run, repeat=False)


def click(button="left", times=1, then=None, label=None):
    if not POINTER:
        raise Refused(f"Clicking is off: {POINTER_ERROR}")

    def run():
        POINTER.click(button, times)
        if then:
            time.sleep(0.12)
            then()
    return Action(label or {2: "Double ", 3: "Triple "}.get(times, "") + (f"{button} click" if button != "left" else "click"), run)


def copy_here(pc, what):
    """Selects what is under the pointer and copies it."""
    copy = keys("ctrl+shift+c" if pc.is_terminal() else "ctrl+c")
    return click(times=2 if what == "word" else 3, then=copy, label=f"Copy this {what}")


def chat():
    import chat as c  # it needs this file first
    return c


def own_keys():
    import keys as k  # it needs this file first
    return k


# ---- your own commands ----

def load_mine():
    try:
        mine = json.loads(MINE.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return {}
    except (OSError, ValueError) as e:
        raise Refused(f"Can't read {MINE.name}: {e}")
    if not isinstance(mine, dict) or not all(isinstance(v, list) and all(isinstance(x, str) for x in v) for v in mine.values()):
        raise Refused(f"{MINE.name} isn't in the right form")
    return {normalize(k): v for k, v in mine.items()}


def store_mine(mine):
    tmp = MINE.with_suffix(".tmp")
    tmp.write_text(json.dumps(mine, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(MINE)


def remember(pc, name):
    """Saves the apps on this workspace, left to right, under a name."""
    if match_rules(pc, name) or name in KEY_NAMES or closest(name):
        raise Refused(f"“{name}” is already a command")
    space = pc.need_window().get("workspace")
    here = [w for w in pc.windows if w.get("workspace") == space and not w.get("minimized") and not w.get("scratchpad")]
    here.sort(key=lambda w: (w.get("column", 0), w.get("row", 0)))
    apps = list(dict.fromkeys(a["id"] for a in map(pc.app_of, here) if a))
    if not apps:
        raise Refused("No windows here that I know how to open")
    mine = load_mine()

    def run():
        mine[name] = ["app:" + a for a in apps]
        store_mine(mine)
    names = ", ".join(next(a["name"] for a in pc.apps if a["id"] == i) for i in apps)
    return Action(f"{'Replace' if name in mine else 'Remember'} “{name}”: {names}", run, confirm=name in mine, repeat=False)


def forget(pc, name):
    mine = load_mine()
    if name not in mine:
        raise Refused(f"You have no command called “{name}”")

    def run():
        del mine[name]
        store_mine(mine)
    return Action(f"Forget “{name}”", run, confirm=True, repeat=False)


def own_command(pc, s):
    mine = load_mine()
    s = re.sub(r"^(?:start|open|run|go to|launch) ", "", s)
    name = s if s in mine else next(iter(difflib.get_close_matches(s, mine, 1, 0.85)), None)
    if not name:
        return None
    steps = mine[name]

    def run():
        for i, step in enumerate(steps, 1):
            try:
                do_step(pc.terminals, step)
            except Refused as e:
                raise Refused(f"“{name}” stopped at step {i} of {len(steps)}: {e}")
        return f"“{name}” done"
    return Action(f"“{name}”", run, repeat=False)


def do_step(terminals, step):
    pc = PC(terminals)
    if not step.startswith("app:"):
        action = understand(pc, step, own=False)
        if action.confirm:
            raise Refused(f"“{step}” needs a confirmation, so it can't be part of a command")
        action.run()
        time.sleep(0.15)
        return
    app = next((a for a in pc.apps if a["id"] == step[4:]), None)
    if not app:
        raise Refused(f"{step[4:]} isn't installed")
    window = next((w for w in pc.windows if pc.app_of(w) is app), None)
    if window:
        sh("umbriel", "msg", "window-focus", window["id"])
        return
    before = {w["id"] for w in pc.windows}
    launch(app)()
    until = time.monotonic() + 12
    while time.monotonic() < until:  # the next one should open beside it, not before it
        time.sleep(0.2)
        if any(w["id"] not in before for w in ask_json("umbriel", "windows", "--json")):
            time.sleep(0.2)
            return
    raise Refused(f"{app['name']} didn't open")


def screenshot(kind):
    def run():
        sh("noctalia", "msg", "screenshot-" + kind, timeout=10)
    return Action("Screenshot of the " + ("window" if kind == "window" else "screen"), run, repeat=False)


def media(action, label):
    return Action(label, lambda: sh("noctalia", "msg", "media", action) and None)


def say_help():
    return Action(HELP, lambda: None, repeat=False)


GO = r"(?:go to |switch to |move to |show |focus |focus on |open )?"
DIRECTION = "(left|right|up|down)"

RULES = [
    (r"(?:help|what can i say|show commands|list commands)", lambda pc: say_help()),
    # Windows
    (r"(?:close|quit|exit)(?: this| current)?(?: window| app)?|close it", lambda pc: close_window(pc)),
    (GO + r"(?:last|previous|other) (?:window|app)|go back to last window|switch(?: back)?(?: windows?)?",
     lambda pc: Action("Previous window", umbriel("window-focus-last"))),
    (GO + r"next window", lambda pc: Action("Next window", umbriel("window-focus-next"))),
    (GO + r"window (?:number )?(\d+)", lambda pc, n: nth_window(pc, int(n))),
    (GO + r"(first|second|third|fourth|fifth) window", lambda pc, o: nth_window(pc, int(ORDINALS[o]))),
    (r"(?:focus|go|look) (?:to )?" + DIRECTION + r"|" + GO + r"window (?:to |on )?" + DIRECTION + r"|" + GO + DIRECTION + r" window",
     lambda pc, a, b, c: Action(f"Window {a or b or c}", umbriel(f"window-focus-{a or b or c}"))),
    (r"(?:move|push|swap) (?:this |it |window |this window )?(?:to )?(left|right)",
     lambda pc, d: Action(f"Move window {d}", umbriel(f"column-move-{d}"))),
    (r"(?:toggle |make it |go |exit |leave )?fullscreen(?: window)?",
     lambda pc: Action("Toggle full screen", umbriel("window-toggle-fullscreen"))),
    (r"(?:maximi[sz]e|un ?maximi[sz]e|restore)(?: window| it| this)?",
     lambda pc: Action("Toggle maximize", umbriel("window-toggle-maximize"))),
    (r"(?:make )?(?:window |it |this )?(wider|narrower|bigger|smaller)",
     lambda pc, d: Action(f"Make window {d}", umbriel("window-modify-primary-extent",
                                                     "0.1" if d in ("wider", "bigger") else "-0.1"))),
    (r"(?:center|centre)(?: window| it| this)?", lambda pc: Action("Center window", umbriel("column-center"))),
    (r"(?:show |see |close |toggle )?all windows", lambda pc: Action("Toggle all windows", umbriel("overview-toggle", "spread"))),
    (r"(?:show |open |close |toggle )?overview",
     lambda pc: Action("Toggle overview", umbriel("overview-toggle"))),
    (r"(?:open |show )?(?:launcher|app launcher|applications|start menu)",
     lambda pc: Action("Toggle launcher", lambda: sh("noctalia", "msg", "panel-toggle", "launcher") and None)),
    # Workspaces
    (r"(?:move|send|put) (?:this |it |window |this window )?(?:to )?workspace (\d+)", lambda pc, n: workspace(int(n), True)),
    (r"(?:move|send|put) (?:this |it |window |this window )?(?:to )?(next|previous|last) workspace",
     lambda pc, d: step_workspace("next" if d == "next" else "previous", True)),
    (GO + r"(next|previous) workspace", lambda pc, d: step_workspace(d)),
    (r"workspace (down|up)", lambda pc, d: step_workspace("next" if d == "down" else "previous")),
    (GO + r"(?:last|other) workspace", lambda pc: Action("Last workspace", umbriel("workspace-focus-last"))),
    (GO + r"workspace (?:number )?(\d+)", lambda pc, n: workspace(int(n))),
    (GO + r"(first|second|third|fourth|fifth) workspace", lambda pc, o: workspace(int(ORDINALS[o]))),
    # Scrolling
    (r"(?:scroll|go) (?:all way )?(?:to )?(?:very )?(top|bottom)|" + r"scroll all way (up|down)",
     lambda pc, a, b: scroll(pc, "up" if "top" == a or b == "up" else "down", "end")),
    (r"scroll(?: " + DIRECTION + r")?(?: (?:just )?(little|lot|bit|little bit|more|much|way))?(?: more)?",
     lambda pc, d, n: scroll(pc, d or "down", "lot" if n in ("lot", "much", "way") else "little" if n in ("little", "bit", "little bit") else None)),
    (r"(?:scroll )?page (up|down)", lambda pc, d: key_action(pc, "Page_" + d.capitalize())),
    # Tabs
    (r"(?:open )?new tab", lambda pc: edit(pc, "ctrl+t", "ctrl+shift+t", "New tab")),
    (r"close(?: this| current)? tab", close_tab),
    (r"(?:reopen|restore|open|bring back) (?:last |closed |last closed )?tab|undo close(?: tab)?",
     lambda pc: edit(pc, "ctrl+shift+t", None, "Reopen tab")),
    (GO + r"next tab|tab right", lambda pc: key_action(pc, "ctrl+Page_Down", "Next tab")),
    (GO + r"previous tab|tab left", lambda pc: key_action(pc, "ctrl+Page_Up", "Previous tab")),
    (GO + r"tab (?:number )?([1-8])", lambda pc, n: key_action(pc, "alt+" + n, "Tab " + n)),
    (GO + r"(first|second|third|fourth|fifth|sixth|seventh|eighth) tab",
     lambda pc, o: key_action(pc, "alt+" + ORDINALS[o], "Tab " + ORDINALS[o])),
    (GO + r"last tab", lambda pc: key_action(pc, "alt+9", "Last tab")),
    # The app and the messages chosen for the phone's own keys
    (r"(?:my|main|t3) (?:app|chat|thread|box)", lambda pc: own_keys().pressed(pc, "app")),
    (GO + r"(next|previous|new) (?:main|t3) (?:chat|thread|conversation|tab)", lambda pc, way: own_keys().pressed(pc, way)),
    (r"search (?:main app|t3(?: code)?)", lambda pc: own_keys().pressed(pc, "search")),
    (r"(?:quick reply|tell t3) (.+)", lambda pc, said: own_keys().pressed(pc, "reply " + said)),
    # Chats
    (r"(?:go to )?(?:chat|message|text) (?:box|field)|write here", lambda pc: chat().go(pc)),
    (r"(?:chat|message|text) (?:box|field) (?:is )?here", lambda pc: chat().set_here(pc)),
    (GO + r"(next|previous) (?:chat|thread|conversation)|(?:start |open )?(?:a )?(new) (?:chat|thread|conversation)",
     lambda pc, a, b: chat().step(pc, a or b)),
    # Pages
    (r"(?:go )?back|(?:go to )?previous page", lambda pc: edit(pc, "alt+Left", None, "Back")),
    (r"(?:go )?forward|(?:go to )?next page", lambda pc: edit(pc, "alt+Right", None, "Forward")),
    (r"(?:refresh|reload)(?: page| tab| this| it)?", lambda pc: edit(pc, "ctrl+r", None, "Refresh")),
    (r"zoom in", lambda pc: key_action(pc, "ctrl+plus", "Zoom in")),
    (r"zoom out", lambda pc: key_action(pc, "ctrl+minus", "Zoom out")),
    (r"(?:reset zoom|zoom reset|normal zoom)", lambda pc: key_action(pc, "ctrl+0", "Reset zoom")),
    (r"(?:address bar|go to address bar|focus address bar)", lambda pc: edit(pc, "ctrl+l", None, "Address bar")),
    # Pointing
    (r"(?:left )?click(?: (?:here|this|that|it))?", lambda pc: click()),
    (r"double click(?: (?:here|this|that|it))?|open this", lambda pc: click(times=2)),
    (r"(right|middle) click(?: (?:here|this|that|it))?", lambda pc, b: click(b)),
    (r"select (?:this |that )?(word|line)", lambda pc, w: click(times=2 if w == "word" else 3, label=f"Select this {w}")),
    (r"copy (?:this |that )?(word|line)", copy_here),
    # Your own
    (r"(?:remember|save) (?:this |these |these windows |this workspace )?as (.+)", remember),
    (r"forget (?:command )?(.+)", forget),
    # Editing
    (r"copy(?: that| this| it)?", lambda pc: edit(pc, "ctrl+c", "ctrl+shift+c", "Copy")),
    (r"paste(?: that| this| it)?", lambda pc: edit(pc, "ctrl+v", "ctrl+shift+v", "Paste")),
    (r"cut(?: that| this| it)?", lambda pc: edit(pc, "ctrl+x", None, "Cut")),
    (r"undo(?: that| this| it)?", lambda pc: edit(pc, "ctrl+z", None, "Undo")),
    (r"redo(?: that| this| it)?", lambda pc: edit(pc, "ctrl+shift+z", None, "Redo")),
    (r"select (?:all|everything)", lambda pc: edit(pc, "ctrl+a", "ctrl+shift+a", "Select all")),
    (r"save(?: that| this| it| file)?", lambda pc: edit(pc, "ctrl+s", None, "Save")),
    (r"delete word|backspace word", lambda pc: edit(pc, "ctrl+BackSpace", "ctrl+w", "Delete word")),
    (r"(?:cancel|stop|interrupt) command", lambda pc: edit(pc, None, "ctrl+c", "Ctrl+C") if pc.is_terminal() else key_action(pc, "Escape")),
    (r"send(?: it| that| message)?|submit", lambda pc: key_action(pc, "Return")),
    (r"cancel|dismiss", lambda pc: key_action(pc, "Escape")),
    # Sound and music
    (r"(?:set )?volume (?:to |at |up to |down to )?(\d+)(?: percent)?", lambda pc, n: set_volume(int(n))),
    (r"(?:turn )?(?:volume |it |sound )?(up|down)(?: volume| sound)|(?:turn )?(?:volume|sound) (up|down)|turn it (up|down)|(louder|quieter|softer)",
     lambda pc, a, b, c, d: volume("set-volume", "-l", "1.0", SINK, "10%+" if (a or b or c) == "up" or d == "louder" else "10%-")),
    (r"mute(?: sound| volume| it)?", lambda pc: volume("set-mute", SINK, "1")),
    (r"unmute(?: sound| volume| it)?", lambda pc: volume("set-mute", SINK, "0")),
    (r"(?:pause|stop)(?: music| video| song| playing| it| playback)?", lambda pc: media("pause", "Pause")),
    (r"(?:play|resume|unpause|continue)(?: music| video| song| playing| it| playback)?", lambda pc: media("play", "Play")),
    (r"(?:next|skip)(?: song| track| video| this song)|skip", lambda pc: media("next", "Next track")),
    (r"(?:previous|last) (?:song|track|video)", lambda pc: media("previous", "Previous track")),
    # Screen
    (r"(?:take )?screenshot(?: of (?:screen|everything))?", lambda pc: screenshot("fullscreen")),
    (r"(?:take )?(?:window screenshot|screenshot (?:of )?(?:this )?window)", lambda pc: screenshot("window")),
    (r"lock(?: screen| computer| pc)?", lambda pc: Action("Lock the PC (unlocking needs the keyboard)",
                                                         lambda: sh("noctalia", "msg", "session", "lock") and None, True, False)),
    # Search
    (r"find(?: (.+))?", lambda pc, words: find(pc, words)),
    # Keys
    (r"(?:press|hit|push|type key) (.+)", press),
]
RULES = [(re.compile(p), f) for p, f in RULES]

SEARCH = re.compile(r"^(?:search|google|search google|look up|search web)(?: for| up| the web for| google for)? (.+)$", re.I)
OPEN = re.compile(r"(open|launch|start|run|go to|switch to|focus|focus on|show|show me|bring up) (new )?(.+)")
DOMAIN = re.compile(r"(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/\S*)?")


def understand(pc, text, own=True):
    """Returns the Action for a spoken command, or raises Refused. own: also look in your own commands."""
    s = normalize(text)
    if not s:
        raise Refused("No command heard")
    times = 1
    m = re.fullmatch(r"(.+?) (?:(\d+) times?|twice)", s)
    if m:
        s, times = m[1], int(m[2] or 2)
    for pattern, fix in MISHEARD:
        s = re.sub(pattern, fix, s)

    # "down 3", "tab" and other bare keys
    m = re.fullmatch(r"(.+?)(?: (\d+))?", s)
    if m and m[1] in KEY_NAMES and not (m[1] == "tab" and m[2]):
        return key_action(pc, KEY_NAMES[m[1]], times=limit(int(m[2] or times)))

    action = find_action(pc, s, text, own)
    if times > 1:
        if action.confirm or not action.repeat:
            raise Refused(f"“{action.label}” can't be repeated")
        once, n = action.run, limit(times)

        def run():
            label = None
            for _ in range(n):
                label = once()
            return label
        action = Action(f"{action.label} ×{n}", run)
    return action


def limit(n):
    if not 1 <= n <= 30:
        raise Refused("That's too many times")
    return n


# Tried when nothing fits exactly: "nest workspace" can only be "next workspace".
COMMON = [
    "close window", "other window", "next window", "window left", "window right", "window up", "window down",
    "focus left", "focus right", "focus up", "focus down", "move window left", "move window right", "fullscreen",
    "maximize", "make it wider", "make it narrower", "overview", "center window", "next workspace",
    "previous workspace", "last workspace", *(f"workspace {n}" for n in range(1, 10)),
    *(f"move window to workspace {n}" for n in range(1, 10)), "scroll down", "scroll up", "scroll down lot",
    "scroll up lot", "scroll down little", "scroll up little", "scroll to top", "scroll to bottom", "page down",
    "page up", "new tab", "close tab", "next tab", "previous tab", "reopen tab", "go back", "go forward", "refresh page",
    "zoom in", "zoom out", "reset zoom", "address bar", "select all", "delete word", "volume up", "volume down",
    "turn volume up", "turn volume down", "unmute", "play music", "pause music", "next song", "previous song",
    "take screenshot", "lock screen",
]


def closest(s):
    """The common command this almost is, if only one is close."""
    if len(s) < 6:
        return None
    # Digits must be right: "workspace 3" is no near miss for "workspace 2".
    same = [p for p in COMMON if len(p.split()) == len(s.split()) and re.findall(r"\d+", p) == re.findall(r"\d+", s)]
    scored = sorted(((difflib.SequenceMatcher(None, s, p).ratio(), p) for p in same), reverse=True)
    if scored and scored[0][0] >= 0.8 and (len(scored) < 2 or scored[0][0] - scored[1][0] >= 0.05):
        return scored[0][1]
    return None


def match_rules(pc, s):
    for pattern, build in RULES:
        m = pattern.fullmatch(s)
        if m:
            return build(pc, *m.groups())
    return None


def find_action(pc, s, text, own):
    action = match_rules(pc, s) or own and own_command(pc, s)
    if action:
        return action
    original = polite(re.sub(r"[\s.!?,]+$", "", " ".join(text.split())))
    m = SEARCH.match(original) or SEARCH.match(re.sub(r"^\w+[,.]? ", "", original) if POLITE_START.match(original.lower().replace(",", "")) else "")
    if m:
        return web("https://www.google.com/search?q=" + urllib.parse.quote_plus(m[1]), f"Searching for “{m[1]}”")
    m = OPEN.fullmatch(s)
    if m:
        verb, new, target = m.groups()
        site = target.replace(" dot ", ".").replace(" slash ", "/")
        site = re.sub(r"^website ", "", site)
        if DOMAIN.fullmatch(site):
            return web("https://" + site, f"Opening {site}")
        new = bool(new) or target.startswith("another ")
        target = re.sub(r"^another ", "", target)
        try:
            return go_to(pc, target, new, only_open=verb in ("focus", "focus on"))
        except Refused:
            if not closest(s):
                raise
    near = closest(s)
    action = near and match_rules(pc, near)
    if action:
        return action
    raise Refused(f"No such command: “{text.strip()}”")
