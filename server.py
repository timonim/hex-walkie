#!/usr/bin/env python3
"""Hex Walkie: receives phone audio, transcribes it with Hex, pastes it on this PC."""
import collections
import hmac
import html
import http.server
import json
import os
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

import chat
import commands
import keys as own_keys
import lid
import live

HOST = "0.0.0.0"
PORT = int(os.environ.get("HEX_WALKIE_PORT", "8765"))
BASE_DIR = Path(__file__).resolve().parent
TOKEN_FILE = BASE_DIR / "token"
CERT_FILE, KEY_FILE = BASE_DIR / "cert.pem", BASE_DIR / "key.pem"
HEX_BIN = os.environ.get("HEX_WALKIE_HEX", shutil.which("hex") or str(Path.home() / ".local/bin/hex"))
HEX_SETTINGS = Path.home() / ".local/share/hex/settings.json"
HEX_API = Path(os.environ.get("HEX_WALKIE_API", Path.home() / ".local/share/hex/local-api.json"))

MODE_FILE = BASE_DIR / "mode"
MODELS = {"en": "parakeet_unified_en", "he": "ivrit_whisper_large_v3_turbo"}
MODE_NAMES = {"auto": "Auto (English or Hebrew)", "en": "English", "he": "Hebrew"}
SURE = 0.05  # detector confidence below which it is as good as guessing

MAX_BODY = 32 * 1024 * 1024
SOCKET_TIMEOUT = 20

# Terminals paste with Ctrl+Shift+V. Matched against the focused window's app id.
TERMINALS = (
    "ghostty", "kitty", "alacritty", "foot", "konsole", "wezterm", "gnome-terminal",
    "ptyxis", "kgx", "org.gnome.console", "xterm", "tilix", "terminator", "warp", "rio",
)


CLIPBOARD = threading.Lock()  # held from saving the clipboard until it is restored


class WalkieError(Exception):
    """A failure whose message is shown on the phone."""


class NoSpeech(WalkieError):
    def __init__(self):
        super().__init__("No speech heard")


def load_token() -> str:
    try:
        token = TOKEN_FILE.read_text().strip()
        if len(token) >= 32:
            return token
    except FileNotFoundError:
        pass
    token = secrets.token_urlsafe(32)
    fd = os.open(TOKEN_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(token + "\n")
    return token


def own_address() -> str:
    """This PC's address on the network, waiting for one if the network isn't up yet."""
    waiting = False
    while True:
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect(("192.0.2.1", 9))  # sends nothing, only picks the network the PC would use
                return s.getsockname()[0]
        except OSError:
            if not waiting:
                print("[hex-walkie] Waiting for a network, to make the certificate for this PC's address", flush=True)
                waiting = True
            time.sleep(2)


def ensure_cert():
    """Makes the certificate the phone is paired with, if there is none. Never replaces one: that would unpair the phone."""
    if CERT_FILE.exists() and KEY_FILE.exists():
        return
    for there, gone in ((CERT_FILE, KEY_FILE), (KEY_FILE, CERT_FILE)):
        if there.exists():
            sys.exit(f"[hex-walkie] {gone.name} is missing but {there.name} is there. Put {gone.name} back, "
                     f"or delete {there.name} to get a new pair, and then pair the phone again.")
    address = os.environ.get("HEX_WALKIE_ADDRESS") or own_address()
    with tempfile.TemporaryDirectory(dir=BASE_DIR, prefix=".cert-") as tmp:  # private to this user
        key, cert = Path(tmp) / "key.pem", Path(tmp) / "cert.pem"
        try:
            run_checked(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "3650",
                         "-subj", "/CN=hex-walkie", "-addext", f"subjectAltName=IP:{address},DNS:localhost,IP:127.0.0.1",
                         "-keyout", str(key), "-out", str(cert)], "Making the certificate with openssl", timeout=60)
        except WalkieError as e:
            sys.exit(f"[hex-walkie] {e}")
        key.chmod(0o600)
        key.rename(KEY_FILE)
        cert.rename(CERT_FILE)
    print(f"[hex-walkie] Made a certificate for {address}. Pair the phone with android/install.sh", flush=True)


def run_cmd(cmd, timeout=30):
    return subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)


def run_checked(cmd, what, timeout=5):
    try:
        res = run_cmd(cmd, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise WalkieError(f"{what} timed out")
    except OSError as e:
        raise WalkieError(f"{what} failed: {e}")
    if res.returncode != 0:
        detail = (res.stderr or res.stdout).decode("utf-8", "replace").strip()[:200]
        raise WalkieError(f"{what} failed: {detail or 'exit ' + str(res.returncode)}")
    return res.stdout


class Mode:
    """What the phone dictates in: "auto", "en" or "he". Separate from the model selected in Hex."""

    CYCLE = ("auto", "en", "he")

    def __init__(self):
        try:
            self.detector = lid.Detector()
        except (OSError, RuntimeError) as e:
            print(f"[hex-walkie] Auto mode off, no language detector: {e}", flush=True)
            self.detector = None
        try:
            saved = MODE_FILE.read_text().strip()
        except OSError:
            saved = "auto"
        self.current = saved if saved in self.available() else self.available()[0]

    def available(self):
        return self.CYCLE if self.detector else self.CYCLE[1:]

    def next(self):
        modes = self.available()
        self.set(modes[(modes.index(self.current) + 1) % len(modes)])

    def set(self, mode):
        if mode not in self.available():
            raise WalkieError(f"{MODE_NAMES.get(mode, 'That language')} isn't available on the PC")
        self.current = mode
        try:
            MODE_FILE.write_text(self.current + "\n")
        except OSError as e:
            print(f"[hex-walkie] mode not saved: {e}", flush=True)

    def pick(self, path):
        """Returns (language, sure) for a clip."""
        if self.current != "auto":
            return self.current, True
        guess, p = None, 0.0
        try:
            guess, p = self.detector.detect(lid.louder(lid.load(path)[:60 * 16000]))
        except (OSError, RuntimeError, subprocess.SubprocessError) as e:
            print(f"[hex-walkie] detection failed: {e}", flush=True)
        if guess and p >= SURE:
            language, sure = guess, True
        else:
            # Unsure clips were Hebrew 86 times out of 97 in tests. The Hebrew model also copes with
            # English, while the English one turns Hebrew into nonsense.
            language, sure = "he", False
        print(f"[hex-walkie] heard {guess} {p:.0%}, using {language}", flush=True)
        return language, sure


def get_status():
    """Unknown values are None, never a guess: the phone shows them as a dash."""
    try:
        json.loads(run_checked([HEX_BIN, "status", "--json"], "Hex status"))
    except (WalkieError, ValueError) as e:
        return {"ok": False, "model": None, "language": None, "error": str(e)}
    return {"ok": True, "language": MODE.current, "model": MODE_NAMES[MODE.current]}


def apply_hex_replacements(text: str) -> str:
    try:
        cfg = json.loads(HEX_SETTINGS.read_text(encoding="utf-8"))
        reps = cfg.get("dictation_processing", {}).get("default_mode", {}).get("replacements", [])
        for r in reps:
            phrase = (r.get("matched_phrase") or "").strip()
            output = r.get("output") or ""
            if phrase and output:
                pattern = r"(?<!\w)" + re.escape(phrase) + r"(?!\w)"
                text = re.sub(pattern, lambda _m, o=output: o, text, flags=re.IGNORECASE)
    except Exception as e:
        print(f"[hex-walkie] replacements skipped: {e}", flush=True)
    return text


def process_text(raw: str) -> str:
    """The text Hex itself would paste: clean-up, corrections, replacements and any rewrite.

    `hex transcribe` returns raw text, so this asks the running Hex (needs its labs.api_processing
    setting). If that fails, the raw text with our own replacements is still worth pasting.
    """
    # Judged by the text, as Hebrew mode also writes English. Hex's clean-up is English only.
    language = "he" if re.search("[\u0590-\u05ff]", raw) else "en"
    try:
        api = json.loads(HEX_API.read_text(encoding="utf-8"))
        req = urllib.request.Request(
            f"http://127.0.0.1:{int(api['port'])}/processing?process=global&language={language}",
            data=json.dumps({"text": raw}).encode("utf-8"),
            headers={"Authorization": f"Bearer {api['token']}", "Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=35) as res:  # Hex allows an AI rewrite 30 s
            processed = json.loads(res.read())["processed"].strip()
        if processed:
            return processed
    except urllib.error.HTTPError as e:
        print(f"[hex-walkie] Hex processing refused: {e.code} {e.read(200).decode('utf-8', 'replace')}", flush=True)
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as e:
        print(f"[hex-walkie] Hex processing unavailable: {type(e).__name__}: {e}", flush=True)
    return apply_hex_replacements(raw)


def hex_transcribe(path: str, language: str) -> str:
    try:
        res = run_cmd([HEX_BIN, "transcribe", path, "--model", MODELS[language], "--language", language, "--json"],
                      timeout=90)
    except subprocess.TimeoutExpired:
        raise WalkieError("Hex took too long to transcribe")
    out = res.stdout.decode("utf-8", "replace")
    try:
        parsed = json.loads(out[out.index("{"):])
    except ValueError:
        detail = res.stderr.decode("utf-8", "replace").strip()[-200:]
        raise WalkieError(f"Hex gave no result: {detail or 'exit ' + str(res.returncode)}")
    if parsed.get("status") == "error":
        if parsed.get("code") == "no-speech":
            raise NoSpeech()
        raise WalkieError(parsed.get("message") or "Hex couldn't transcribe that")
    text = (parsed.get("text") or "").strip()
    if not text:
        raise NoSpeech()
    return text


def transcribe(body: bytes, ctype: str, language=None):
    """Returns (raw text, language). Without a language, the mode decides."""
    ext = next((e for k, e in (("wav", ".wav"), ("ogg", ".ogg"), ("mp4", ".mp4")) if k in ctype), ".webm")
    with tempfile.TemporaryDirectory(prefix="hex-walkie-") as d:
        src = os.path.join(d, "in" + ext)
        with open(src, "wb") as f:
            f.write(body)
        if ext != ".wav":
            # Android's MediaRecorder writes WebM without a duration; a WAV avoids surprises.
            wav = os.path.join(d, "out.wav")
            run_checked(["ffmpeg", "-y", "-loglevel", "error", "-i", src, "-ac", "1", "-ar", "16000", wav],
                        "Audio conversion", timeout=30)
            src = wav
        language, sure = (language, True) if language else MODE.pick(src)
        try:
            return hex_transcribe(src, language), language
        except NoSpeech:
            if sure:
                raise
            other = "en" if language == "he" else "he"
            return hex_transcribe(src, other), other


def set_clipboard(data: bytes, mime: str):
    # wl-copy leaves a child serving the clipboard, so its pipes must not be captured.
    res = subprocess.run(["wl-copy", "--type", mime], input=data, timeout=5,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if res.returncode != 0:
        raise WalkieError("Couldn't set the PC clipboard")


def save_clipboard():
    """Current clipboard as (bytes, mime), or None if empty or not something we can restore."""
    try:
        types = run_cmd(["wl-paste", "--list-types"], timeout=2)
        if types.returncode != 0:
            return None
        offered = types.stdout.decode("utf-8", "replace").split("\n")
        if any("password" in t.lower() for t in offered):
            return None
        for mime in ("image/png", "text/plain;charset=utf-8", "text/plain"):
            if mime in offered:
                res = run_cmd(["wl-paste", "--no-newline", "--type", mime], timeout=3)
                return (res.stdout, mime) if res.returncode == 0 and res.stdout else None
    except (subprocess.TimeoutExpired, OSError):
        pass
    return None


def focused_app():
    """App id of the focused window; '' if nothing is focused, None if it can't be determined."""
    try:
        res = run_cmd(["umbriel", "focused-window"], timeout=2)
    except (subprocess.TimeoutExpired, OSError):
        return None
    if res.returncode != 0:
        return None
    line = res.stdout.decode("utf-8", "replace").strip()
    return line.lstrip("* ").split("\t")[0].strip().lower()


def focused_window():
    """Id of the focused window, or None if there is none or it can't be told."""
    try:
        return next((w["id"] for w in json.loads(run_cmd(["umbriel", "windows", "--json"], timeout=2).stdout) if w.get("focused")), None)
    except (subprocess.TimeoutExpired, OSError, ValueError, KeyError, TypeError):
        return None


JOIN_SECONDS = 60
last_paste = None  # (app id, time) while the cursor is probably still right after our text


def paste_text(text: str, auto_send: bool = False):
    """Callers hold WALKIE.lock. Returns the text as pasted, with any space before it."""
    global last_paste
    app = focused_app()
    follows = last_paste and app and last_paste[0] == app and time.monotonic() - last_paste[1] < JOIN_SECONDS
    last_paste = None
    if follows and text[0] not in ".,!?;:)":
        text = " " + text
    if app == "":
        raise WalkieError("No window is focused on the PC")
    keys = ["wtype", "-M", "ctrl", "-k", "v", "-m", "ctrl"]
    if app and any(t in app for t in TERMINALS):
        keys = ["wtype", "-M", "ctrl", "-M", "shift", "-k", "v", "-m", "shift", "-m", "ctrl"]
    CLIPBOARD.acquire()
    previous = None
    try:
        previous = save_clipboard()
        set_clipboard(text.encode("utf-8"), "text/plain;charset=utf-8")
        time.sleep(0.05)
        run_checked(keys, "Paste")
        if auto_send:
            time.sleep(0.12)
            run_checked(["wtype", "-k", "Return"], "Enter key")
        else:
            last_paste = (app, time.monotonic())
    finally:
        # Restored in the background so the phone gets its answer right away.
        threading.Thread(target=restore_clipboard, args=(previous,), daemon=True).start()
    return text


def text_waits():
    """Whether our own text is probably still right before the cursor, not sent."""
    return bool(last_paste and last_paste[0] == focused_app() and time.monotonic() - last_paste[1] < JOIN_SECONDS)


def send_text(text, joined):
    """Callers hold WALKIE.lock."""
    global last_paste
    paste_text(" " + text if joined else text)
    last_paste = None
    time.sleep(0.25)  # the paste may have to put the cursor in the message box first
    run_checked(["wtype", "-k", "Return"], "Enter key")


own_keys.send, own_keys.unsent = send_text, text_waits


def restore_clipboard(previous):
    """Releases CLIPBOARD, which paste_text acquired."""
    try:
        if previous:
            time.sleep(0.6)  # let the app read the clipboard first
            set_clipboard(*previous)
    except (WalkieError, subprocess.TimeoutExpired, OSError) as e:
        print(f"[hex-walkie] clipboard not restored: {e}", flush=True)
    finally:
        CLIPBOARD.release()


KEY_ACTIONS = {
    "enter": (["wtype", "-k", "Return"], "Enter key"),
    "undo": (["wtype", "-M", "ctrl", "-k", "z", "-m", "ctrl"], "Undo"),
    "clear": (["wtype", "-M", "ctrl", "-k", "a", "-m", "ctrl", "-k", "BackSpace"], "Clear"),
}


CONFIRM_SECONDS = 10
YES = {"yes", "yeah", "yep", "confirm", "do it", "sure", "yes do it"}
NO = {"no", "nope", "cancel", "never mind", "nevermind", "don't", "stop"}
SCRATCH = {"scratch that", "scratch it", "remove that", "delete that", "take that back"}
OTHER_LANGUAGE = {"other language", "in other language", "try other language", "wrong language"}
FIX_SECONDS = 60
AGAIN = {"again", "repeat", "repeat that", "do it again", "do that again", "once more", "1 more time"}


class Notifier:
    """One desktop notification that is replaced each time, saying what a command was understood as."""

    def __init__(self):
        self.lock = threading.Lock()
        self.id = None

    def show(self, title, body="", ms=2500):
        threading.Thread(target=self._show, args=(title, body, ms), daemon=True).start()

    def _show(self, title, body, ms):
        with self.lock:
            cmd = ["notify-send", "-a", "Hex Walkie", "-e", "-p", "-t", str(ms)]
            if self.id:
                cmd += ["-r", self.id]
            try:
                self.id = run_cmd(cmd + ["--", title, html.escape(body, quote=False)], timeout=5).stdout.decode().strip() or None
            except (subprocess.TimeoutExpired, OSError) as e:
                print(f"[hex-walkie] no notification: {e}", flush=True)


def learn_chat_box():
    try:
        chat.dictated()
    except (commands.Refused, OSError, KeyError) as e:
        print(f"[hex-walkie] chat box not learned: {e}", flush=True)


class Walkie:
    """One job at a time, so two pastes can't interleave."""

    def __init__(self):
        self.lock = threading.Lock()
        self.last_text = None
        self.done = collections.OrderedDict()  # clip id -> reply, so a retry never pastes twice
        self.pending = None  # (id, action, deadline) of a command waiting for its confirmation
        self.last_command = None  # what "again" repeats
        self.fixable = None  # the dictation that can still be taken back
        self.notifier = Notifier()

    def remember(self, clip_id, reply):
        if clip_id:
            self.done[clip_id] = reply
            while len(self.done) > 50:
                self.done.popitem(last=False)
        return reply

    def dictate(self, body, ctype, auto_send, clip_id):
        with self.lock:
            if clip_id and clip_id in self.done:
                return self.done[clip_id]
            t0 = time.monotonic()
            raw, language = transcribe(body, ctype)
            text = process_text(raw)
            self.last_text = text
            reply = {"ok": True, "text": text, "auto_send": auto_send}
            self.fixable = None
            try:
                pasted = paste_text(text, auto_send)
                learn_chat_box()
                if not auto_send:
                    self.fixable = {"body": body, "ctype": ctype, "pasted": pasted, "language": language,
                                    "window": focused_window(), "until": time.monotonic() + FIX_SECONDS}
                    reply["fixable"] = True
            except (WalkieError, subprocess.TimeoutExpired) as e:
                reply = {"ok": False, "text": text, "error": f"Heard you, but not pasted: {e}"}
            reply["language"] = language
            reply["elapsed_ms"] = int((time.monotonic() - t0) * 1000)
            return self.remember(clip_id, reply)

    def moved_on(self):
        """A key was pressed, so the cursor may no longer be right after the dictation."""
        global last_paste
        self.fixable = last_paste = None

    def fix(self, action):
        with self.lock:
            return self.fix_last(action)

    def fix_last(self, action):
        """Takes the last dictation back; "other" then pastes the same recording in the other language."""
        global last_paste
        if action not in ("remove", "other"):
            raise WalkieError("Bad request")
        f = self.fixable
        if not f or time.monotonic() > f["until"]:
            raise WalkieError("The last dictation can't be changed any more")
        window = focused_window()
        if not window or window != f["window"]:
            raise WalkieError("Go back to the window you dictated into first")
        text = language = None
        if action == "other":  # first, so a failure leaves the text alone
            language = "en" if f["language"] == "he" else "he"
            text = process_text(transcribe(f["body"], f["ctype"], language)[0])
        self.fixable = last_paste = None
        if any(t in (focused_app() or "") for t in TERMINALS):
            presses = ["-k", "BackSpace"] * len(f["pasted"])
        else:
            presses = ["-M", "ctrl", "-k", "z", "-m", "ctrl"]  # unlike deleting, this can itself be undone
        run_checked(["wtype", *presses], "Removing the text", timeout=15)
        if action == "remove":
            return {"ok": True, "did": "Removed"}
        time.sleep(0.15)
        self.last_text = text
        try:
            pasted = paste_text(" " + text if f["pasted"].startswith(" ") else text)
        except (WalkieError, subprocess.TimeoutExpired) as e:
            return {"ok": False, "text": text, "error": f"Removed the old text, but the new one wasn't pasted: {e}"}
        self.fixable = dict(f, pasted=pasted, language=language, until=time.monotonic() + FIX_SECONDS)
        return {"ok": True, "did": "Redone in " + MODE_NAMES[language], "text": text, "language": language, "fixable": True}

    def do(self, text):
        """A command from a key on the phone rather than from speech."""
        with self.lock:
            try:
                return self.obey(text, quiet=True)
            except (WalkieError, commands.Refused) as e:
                self.pending = None
                return {"ok": False, "error": str(e)}
            except Exception as e:
                print(f"[hex-walkie] {type(e).__name__}: {e}", flush=True)
                return {"ok": False, "error": f"Server error: {e}"}

    def command(self, body, ctype, clip_id):
        with self.lock:
            if clip_id and clip_id in self.done:
                return self.done[clip_id]
            t0 = time.monotonic()
            heard = None
            try:
                heard, _ = transcribe(body, ctype, "en")
                reply = self.obey(heard)
            except (WalkieError, commands.Refused) as e:
                self.pending = None
                reply = {"ok": False, "error": str(e)}
                untouched = heard is None or isinstance(e, commands.Refused)
                self.notifier.show(str(e), "Nothing was done" if untouched else "")
            reply["heard"] = heard
            reply["elapsed_ms"] = int((time.monotonic() - t0) * 1000)
            print(f"[hex-walkie] command {'ok' if reply['ok'] else 'refused'} in {reply['elapsed_ms']} ms", flush=True)
            return self.remember(clip_id, reply)

    def obey(self, heard, quiet=False):
        said = commands.normalize(heard)
        pending, self.pending = self.pending, None  # any other command drops the question
        if pending and time.monotonic() < pending[2]:
            if said in YES:
                return self.run(pending[1])
            if said in NO:
                self.notifier.show("Cancelled")
                return {"ok": True, "did": "Cancelled"}
        if said in AGAIN:
            if not self.last_command:
                raise WalkieError("No command to repeat")
            heard = self.last_command
        if said in SCRATCH or said in OTHER_LANGUAGE:
            reply = self.fix_last("remove" if said in SCRATCH else "other")
            self.notifier.show(reply.get("did") or reply["error"])
            return reply
        pc = commands.PC(TERMINALS)
        action = own_keys.pressed(pc, heard[1:]) if heard.startswith("@") else commands.understand(pc, heard)  # @: one of the phone's own keys
        if action.confirm:
            token = secrets.token_hex(8)
            self.pending = (token, action, time.monotonic() + CONFIRM_SECONDS)
            self.notifier.show(action.label + "?", "Tap Volume Down or say yes", CONFIRM_SECONDS * 1000)
            return {"ok": True, "confirm": token, "seconds": CONFIRM_SECONDS, "did": action.label}
        reply = self.run(action, quiet)
        self.last_command = heard if action.repeat else None
        return reply

    def run(self, action, quiet=False):
        self.moved_on()  # the cursor may be anywhere now
        try:
            did = action.run() or action.label
        except commands.Refused as e:
            raise WalkieError(str(e))  # it had started, so no longer a plain refusal
        if not quiet:
            self.notifier.show(did, ms=15000 if did == commands.HELP else 2500)
        return {"ok": True, "did": did}

    def confirm(self, token, cancel=False):
        with self.lock:
            if cancel:
                if self.pending and self.pending[0] == token:
                    self.pending = None
                    self.notifier.show("Cancelled")
                return {"ok": True, "did": "Cancelled"}
            pending, self.pending = self.pending, None
            if not pending or pending[0] != token or time.monotonic() >= pending[2]:
                raise WalkieError("Too late to confirm. Nothing was done")
            return self.run(pending[1])

    def key(self, action):
        with self.lock:
            if action != "paste-last":
                self.moved_on()  # Enter, Undo and Clear all move away from our text
            if action == "paste-last":
                if not self.last_text:
                    raise WalkieError("Nothing dictated from the phone yet")
                paste_text(self.last_text)
            elif action in KEY_ACTIONS:
                run_checked(*KEY_ACTIONS[action])
            else:
                raise WalkieError(f"Unknown action: {action}")
        return {"ok": True, "action": action}

    def toggle(self):
        with self.lock:
            MODE.next()
            return get_status()

    def set_mode(self, mode):
        with self.lock:
            MODE.set(mode)
            return get_status()


try:
    from touchpad import Touchpad
    TOUCHPAD, TOUCHPAD_ERROR = Touchpad(), None
except Exception as err:  # no evdev or no permission: dictation and commands still work
    TOUCHPAD, TOUCHPAD_ERROR = None, str(err)
    print(f"[hex-walkie] touchpad off: {err}", flush=True)

MODE = Mode()
WALKIE = Walkie()
TOKEN = load_token()


class WalkieHandler(http.server.BaseHTTPRequestHandler):
    timeout = SOCKET_TIMEOUT

    def log_message(self, fmt, *args):
        print(f"[hex-walkie] {self.address_string()} - {fmt % args}", flush=True)

    def send_body(self, body, ctype, status=200):
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        self.end_headers()
        self.wfile.write(body)

    def send_json(self, payload, status=200):
        self.send_body(json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                       "application/json; charset=utf-8", status)

    def authorized(self):
        # A custom header also stops other websites: browsers won't send it cross-origin.
        given = self.headers.get("X-Walkie-Token", "")
        if hmac.compare_digest(given.encode("utf-8", "replace"), TOKEN.encode()):
            return True
        self.close_connection = True
        self.send_json({"ok": False, "code": "unpaired", "error": "Not paired. Scan the QR code on the PC."}, 401)
        return False

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            self.send_body((BASE_DIR / "index.html").read_bytes(), "text/html; charset=utf-8")
        elif self.path == "/api/status":
            if self.authorized():
                self.send_json(get_status())
        elif self.path == "/api/keys":
            if self.authorized():
                try:
                    self.send_json({"ok": True, **own_keys.to_edit(commands.PC(TERMINALS))})
                except commands.Refused as e:
                    self.send_json({"ok": False, "error": str(e)})
        else:
            self.send_json({"ok": False, "error": "not found"}, 404)

    def do_POST(self):
        if not self.authorized():
            return
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            self.send_json({"ok": False, "error": "Length required"}, 411)
            return
        if not 0 <= length <= MAX_BODY:
            self.close_connection = True
            self.send_json({"ok": False, "error": "Recording too long"}, 413)
            return
        if self.path == "/api/live":
            self.go_live()
            return
        body = self.rfile.read(length)
        if len(body) < length:
            return  # the phone dropped off mid-upload; it will retry
        try:
            self.send_json(self.route(body))
        except WalkieError as e:
            self.send_json({"ok": False, "error": str(e)})
        except OSError:
            raise
        except Exception as e:
            print(f"[hex-walkie] {type(e).__name__}: {e}", flush=True)
            self.send_json({"ok": False, "error": f"Server error: {e}"}, 500)

    def go_live(self):
        """Turns this connection into the touchpad's two-way stream."""
        self.close_connection = True
        if not TOUCHPAD:
            self.send_json({"ok": False, "error": f"Touchpad is off on the PC: {TOUCHPAD_ERROR}"}, 503)
            return
        self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.connection.settimeout(live.QUIET)
        self.send_response(101)
        self.send_header("Upgrade", "hex-walkie")
        self.send_header("Connection", "Upgrade")
        self.end_headers()
        live.Live(TOUCHPAD, self.rfile, self.wfile, TERMINALS, WALKIE.moved_on, WALKIE.do, chat.DESK, chat.click_happened,
                  lambda: own_keys.told(TERMINALS)).run()

    def route(self, body):
        if self.path == "/api/transcribe":
            if len(body) < 100:
                raise WalkieError("Recording too short")
            return WALKIE.dictate(
                body,
                (self.headers.get("Content-Type") or "audio/webm").lower(),
                self.headers.get("X-Auto-Send", "0") == "1",
                self.headers.get("X-Clip-Id", "")[:64],
            )
        if self.path == "/api/command":
            if len(body) < 100:
                raise WalkieError("Recording too short")
            return WALKIE.command(body, (self.headers.get("Content-Type") or "audio/webm").lower(),
                                  self.headers.get("X-Clip-Id", "")[:64])
        if self.path == "/api/confirm":
            try:
                asked = json.loads(body)
                token, cancel = str(asked.get("id", "")), asked.get("cancel") is True
            except (ValueError, AttributeError):
                raise WalkieError("Bad request")
            return WALKIE.confirm(token, cancel)
        if self.path == "/api/toggle-lang":
            return WALKIE.toggle()
        if self.path == "/api/fix":
            try:
                action = json.loads(body).get("action", "")
            except (ValueError, AttributeError):
                raise WalkieError("Bad request")
            return WALKIE.fix(action)
        if self.path == "/api/mode":
            try:
                mode = str(json.loads(body).get("mode", ""))
            except (ValueError, AttributeError):
                raise WalkieError("Bad request")
            return WALKIE.set_mode(mode)
        if self.path == "/api/keys":
            try:
                given = json.loads(body)["keys"]
            except (ValueError, KeyError, TypeError):
                raise WalkieError("Bad request")
            try:
                own_keys.save(given)
                return {"ok": True, **own_keys.to_edit(commands.PC(TERMINALS))}
            except commands.Refused as e:
                raise WalkieError(str(e))
        if self.path == "/api/key":
            try:
                action = json.loads(body).get("action", "")
            except (ValueError, AttributeError):
                raise WalkieError("Bad request")
            return WALKIE.key(action)
        raise WalkieError("Not found")


class WalkieServer(http.server.ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 32

    def __init__(self, addr, handler, ctx):
        self.ctx = ctx
        super().__init__(addr, handler)

    def process_request_thread(self, request, client_address):
        # Handshake here, not in accept(), so a stalled client only holds its own thread.
        try:
            request.settimeout(SOCKET_TIMEOUT)
            request = self.ctx.wrap_socket(request, server_side=True)
        except (OSError, ValueError):
            self.shutdown_request(request)
            return
        super().process_request_thread(request, client_address)

    def handle_error(self, request, client_address):
        print(f"[hex-walkie] {client_address[0]} connection dropped", flush=True)


def main():
    ensure_cert()
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(certfile=str(CERT_FILE), keyfile=str(KEY_FILE))
    server = WalkieServer((HOST, PORT), WalkieHandler, ctx)
    print(f"[hex-walkie] Listening on https://{HOST}:{PORT}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
