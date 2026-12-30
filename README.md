# Hex Walkie

Push-to-talk dictation from a phone (Galaxy S10e, LineageOS) into the focused window on this PC, transcribed by Hex.

- `server.py`: HTTPS server on port 8765. Runs as the `hex-walkie` systemd user service.
- `commands.py`: spoken commands. `RULES` is the full list, `ALIASES` and `SITES` hold extra names. `test_commands.py` checks them.
- `pointer.py`: virtual scroll wheel, needs `/dev/uinput` (the `input` group) and python-evdev.
- `touchpad.py`: the phone as a real multi-touch touchpad plus a few keys, through `/dev/uinput`. `live.py`: the open
  connection behind it, which also sends the phone the list of windows.
- `index.html`: backup web client. Pair it by scanning `qr.png`.
- `android/`: the phone app. `Fan.java` is the geometry of the arcs, `Pie.java` the hold-and-slide menu. `build.sh` builds it, `install.sh` installs and pairs it over USB.

Bixby button: hold to talk, tap for Enter, double tap to cycle Auto, English, Hebrew.

Volume Down: hold and say a command in English ("open Zen", "close window", "scroll down", "volume 30", "what can I say").
A tap still lowers the volume, or confirms when a command asks (long-short-long buzz); saying "yes" or "no" works too.
Only the fixed list in `commands.py` can run, unknown speech does nothing, and commands are never kept for later.

While holding Bixby, the listening buzz gives the mode: short-long = Auto, one pulse = English, two = Hebrew, one long = unknown.
After a double tap: short-long = Auto, one long = English, three quick = Hebrew.
Auto detects the language of each clip (`lid.py`) and treats unsure ones as Hebrew. The mode is separate from the model
selected in Hex, and the models it uses are set at the top of `server.py`.
The app opens on the touchpad screen, made for one hand. Everything to touch lies on arcs around the thumb's joint: the
windows at its reach, then the pad with the scroll strip at the side, then the keys. The palm's corner does nothing. The
first time, sweep the thumb in an arc from the side edge to the bottom; that sets the size and the hand (More > Fit to my
thumb does it again). The arcs stop 82 dp above the bottom, because Android takes downward swipes there.

- Pad: a laptop touchpad. Stretch to the end of your reach and stay, and the pointer keeps going. Tap, then hold and move,
  to drag. Hold Volume Up and one thumb counts as three fingers.
- Hold still, then slide: a menu around the thumb where only the direction counts. On the pad it follows the app (Copy is
  always up-left, Paste up-right) and letting go without sliding is a right click. On a window: move, resize, full screen,
  close. On the scroll strip: top, bottom, dark screen. On the dots key: dark, language, launcher, screenshot, More.
- Window arc: sweep to walk through them, tap to go there, flick outward or inward for the next or previous workspace,
  hold and let go for all windows.
- Scroll strip: slide, flick, or keep circling to scroll without end; circle the other way to go back.
- Keys: Enter, up for a new line. Backspace, left to delete words. Dots: slide to move the text cursor, tap for modifiers
  and arrows. Ctrl, Shift, Alt and Super stay down until the next key.
- For 20 seconds after a dictation a second arc offers Send, the other language and Remove. By voice it works for 60 seconds.
  Only in the same window.
- Triple tap Bixby: opens this screen, also from a dark, locked phone.

Pointing by voice: "click", "double click", "right click", "copy this line". After dictating: "scratch that", "other language".
"Remember this as work mode" saves the apps on this workspace as a command and "forget work mode" drops it. They are in
`my-commands.json`; a step is `app:` with a desktop file id, or anything you could say.

The app needs no PIN: it shows over the lock screen, so whoever holds the phone controls the PC.

libinput and Umbriel interpret the fingers. The server sets `natural_scroll`, `drag_lock` and, from the speed slider,
`sensitivity` under `input.touchpad`. That lasts until Umbriel restarts, and the first two are left alone if the config sets
them. If the phone goes quiet for 3 seconds, everything is released.

Working with the screen off needs root; a LineageOS update can remove it.

Dictations go through Hex's own clean-up, which needs `hex settings set labs.api_processing true`. If Hex can't do it,
the raw text is pasted with only the word replacements, and the reason is in `journalctl --user -u hex-walkie`.

Not in git (see `.gitignore`), so back these up separately if they matter: `my-commands.json`, `token`, `key.pem`, `cert.pem` and
`android/signing.jks`. The server creates a new `token` if it is missing; the phone must then be paired again.

`toolchain/` holds what `build.sh` needs: `jdk/` (Temurin 21), `platform/android-36/` (platform-36_r02.zip) and
`bt/android-16/` (build-tools_r36_linux.zip), the last two from https://dl.google.com/android/repository/.
