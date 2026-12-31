# Hex Walkie

Push-to-talk dictation from a phone (Galaxy S10e, LineageOS) into the focused window on this PC, transcribed by Hex.

[![Hex Walkie: talk, tap and switch windows on the PC from the phone](docs/demo.webp)](docs/demo.mp4)

[Watch the whole demo with sound](docs/demo.mp4) (69 seconds). Real recordings of the app; the voice is computer-generated.

- `server.py`: HTTPS server on port 8765. Runs as the `hex-walkie` systemd user service.
- `commands.py`: spoken commands. `RULES` is the full list, `ALIASES` and `SITES` hold extra names. `test_commands.py` checks them.
- `pointer.py`: virtual scroll wheel, needs `/dev/uinput` (the `input` group) and python-evdev.
- `desk.py`: the pointer for one thumb, moved by exact pixels through the compositor (wlr-virtual-pointer), which also tells
  where it is. `chat.py`: finding an app's chat box again, and stepping through threads and chats.
- `touchpad.py`: with more fingers, the phone as a real multi-touch touchpad, plus a few keys, through `/dev/uinput`.
  `live.py`: the open connection behind it all, which also sends the phone the list of windows.
- `index.html`: backup web client. Pair it by scanning `qr.png`.
- `android/`: the phone app. `Motion.java` is the pointer's speed, `Fan.java` is the geometry of the arcs, `Pie.java` the hold-and-slide menu. `build.sh` builds it, `install.sh` installs and pairs it over USB.

Bixby button: hold to talk, tap for Enter, double tap to cycle Auto, English, Hebrew.

Volume Down: hold and say a command in English ("open Zen", "close window", "scroll down", "volume 30", "what can I say").
A tap still lowers the volume, or confirms when a command asks (long-short-long buzz); saying "yes" or "no" works too.
Only the fixed list in `commands.py` can run, unknown speech does nothing, and commands are never kept for later.

While holding Bixby, the listening buzz gives the mode: short-long = Auto, one pulse = English, two = Hebrew, one long = unknown.
After a double tap: short-long = Auto, one long = English, three quick = Hebrew.
Auto detects the language of each clip (`lid.py`) and treats unsure ones as Hebrew. The mode is separate from the model
selected in Hex, and the models it uses are set at the top of `server.py`.
The app opens on the touchpad screen, made for one hand. Everything to touch lies on arcs around the thumb's joint: the
pad with the scroll strip at the side, then the keys. The palm's corner does nothing. The
first time, sweep the thumb in an arc from the side edge to the bottom; that sets the size and the hand (More > Fit to my
thumb does it again). The arcs stop 82 dp above the bottom, because Android takes downward swipes there.

- Top: what was heard, as large as fits, with what came of it below; failures and a lost connection are in red. While you speak, your
  voice runs along its lower edge (`Words.java`).
- Around the pad: More, Dark, the window in front (where a dictation will go; slide on it for its menu) and the language (tap to
  change it). A dash means it isn't known. Kept recordings and switched-off side buttons show up here too.
- Pad: slow is fine, quick crosses the screen, and a flick makes the pointer fly on until you touch again. Otherwise
  it moves only while the thumb moves: sliding off the pad's edge changes nothing, and to go further, lift and start again. The numbers are at the top of `Motion.java`. Tap, then touch and move, to drag. Hold Volume Up and one thumb counts as three fingers.
- Hold still, then slide: a menu around the thumb where only the direction counts. On the pad it follows the app (Copy is
  always up-left, Paste up-right) and letting go without sliding is a right click. On the scroll strip: top, bottom, dark screen. On the dots key: dark, language, launcher, screenshot, More.
- Apps: hold it and every open app appears, from all workspaces, the last used nearest the thumb. Slide to one and let go.
  Let go without sliding, or slide back, for nothing. Tap to go back to the previous app (`AppGrid.java`).
- Window (after the dots key): move, resize, full screen, close, all windows, for the window in front.
- In the dark screen, where you cannot see the apps, an arc of windows lies outside the pad: sweep to walk through them, tap to
  go there, flick outward or inward for the next or previous workspace, hold for the window menu.
- Scroll strip: slide, flick, or keep circling to scroll without end; circle the other way to go back.
- The two green keys are yours to set up, under More > Your keys. They start as T3 (T3 Code) and Go ("Go ahead").
  - App key: always the same app, from anywhere. Tap to go there (or start it) and dictate, slide up or down for the previous or
    next chat, thread or tab, hold for a new one or search. The shortcuts for that are known for T3 Code, Telegram, browsers and
    terminals (`keys.py`); for other apps type them in.
  - Message key: sends a ready message to that app at once: tap for the first, slide for up to eight others. From another app it
    only brings the right one to the front, so nothing is sent to a chat you can't see. If the app's chat box is known (see Chat), it
    is clicked first; otherwise the message goes where the cursor is.
  - By voice: "main app", "next main chat", "quick reply" and a message's name.
- Talk, by the thumb's joint: hold it while you speak, like Bixby. Touching the pad meanwhile drops it, because then it was the palm.
- Chat (after the dots key): for the other apps. Tap to go to the app's chat box, slide up or down for the previous or next thread (T3 Code), chat (Telegram) or tab
  (browsers, terminals), sideways for the windows, hold for a new one. A chat box is remembered once you click low in the middle of a window and then
  dictate, or with hold > Box is here; they are in `chat-boxes.json`. T3 Code takes a dictation without any click, unless
  another text field or a terminal has the cursor.
- Keys: Enter, up for a new line. Backspace, left to delete words. Dots: slide to move the text cursor, tap for Esc,
  modifiers, arrows, Chat and Window. Ctrl, Shift, Alt and Super stay down until the next key.
- For 20 seconds after a dictation a second arc offers Send, the other language and Remove. By voice it works for 60 seconds.
  Only in the same window.
- Triple tap Bixby: opens this screen, also from a dark, locked phone.

Pointing by voice: "click", "double click", "right click", "copy this line". After dictating: "scratch that", "other language".
"Remember this as work mode" saves the apps on this workspace as a command and "forget work mode" drops it. They are in
`my-commands.json`; a step is `app:` with a desktop file id, or anything you could say.

The app needs no PIN: it shows over the lock screen, so whoever holds the phone controls the PC.

libinput and Umbriel interpret two or more fingers. With one thumb, clicking and dragging are decided in
`PadView.java`. The server sets `natural_scroll` and `drag_lock` under `input.touchpad`. That lasts until Umbriel restarts,
and they are left alone if the config sets them. If the phone goes quiet for 3 seconds, everything is released.

Working with the screen off needs root; a LineageOS update can remove it.

Dictations go through Hex's own clean-up, which needs `hex settings set labs.api_processing true`. If Hex can't do it,
the raw text is pasted with only the word replacements, and the reason is in `journalctl --user -u hex-walkie`.

More > Pointer speed and Scroll speed: the middle is the default (`DEFAULT` in `Motion.java`, `GAIN` in `RailView.java`), and the
slider catches there. The ends are half and twice as fast.

Not in git (see `.gitignore`), so back these up separately if they matter: `my-commands.json`, `chat-boxes.json`, `keys.json`, `token`, `key.pem`, `cert.pem` and
`android/signing.jks`. The server creates a new `token` if it is missing; the phone must then be paired again.

`toolchain/` holds what `build.sh` needs: `jdk/` (Temurin 21), `platform/android-36/` (platform-36_r02.zip) and
`bt/android-16/` (build-tools_r36_linux.zip), the last two from https://dl.google.com/android/repository/.

## Running it on another PC

It is made for one setup, so a PC needs all of this: Linux with the Umbriel compositor (windows, workspaces and the pointer's place
come from its `umbriel` command), Hex with the models named in `MODELS` in `server.py`, `wtype`, `ffmpeg`, python-evdev and access
to `/dev/uinput`. The phone needs Android 14 or later and a USB cable for `install.sh`. The Bixby button is
particular to Samsung phones, but the Talk key does the same on any; working with the screen off needs root.

To start the server with the desktop, put this folder in `~/.local/share/hex-walkie` (or change the path in `hex-walkie.service`), then:

    mkdir -p ~/.config/systemd/user
    cp hex-walkie.service ~/.config/systemd/user/
    systemctl --user daemon-reload
    systemctl --user enable --now hex-walkie

The first start makes the `token` and, with `openssl`, the certificate (`cert.pem`, `key.pem`). Then build the app and pair the phone
over USB: `android/build.sh`, `android/install.sh`. The certificate is for the PC's address on the network, so give the PC a fixed one in
the router. If the address does change, or it picked the wrong network (a VPN), delete `cert.pem` and `key.pem`, start the server once
more, with `HEX_WALKIE_ADDRESS` set to choose the address yourself, and run `install.sh` again.

It has to start after Umbriel, which the file takes care of. Started earlier, it takes dictations but can't find any windows.

Never pass on `token`, `key.pem`, `android/signing.jks` or an installed app's data: whoever has the token controls the PC.

## Licence

MIT, see `LICENSE`. The language detection in `lid/` comes from [TinyASR](https://github.com/dkaraush/tinyasr) and stays under
its own licence, Apache 2.0 (`lid/LICENSE`).
