# Hex Walkie

Push-to-talk dictation from a phone (Galaxy S10e, LineageOS) into the focused window on this PC, transcribed by Hex.

- `server.py`: HTTPS server on port 8765. Runs as the `hex-walkie` systemd user service.
- `commands.py`: spoken commands. `RULES` is the full list, `ALIASES` and `SITES` hold extra names. `test_commands.py` checks them.
- `pointer.py`: virtual scroll wheel, needs `/dev/uinput` (the `input` group) and python-evdev.
- `touchpad.py`: the phone as a real multi-touch touchpad plus a few keys, through `/dev/uinput`. `live.py`: the open
  connection behind it, which also sends the phone the list of windows.
- `index.html`: backup web client. Pair it by scanning `qr.png`.
- `android/`: the phone app. `build.sh` builds it, `install.sh` installs and pairs it over USB.

Bixby button: hold to talk, tap for Enter, double tap to cycle Auto, English, Hebrew.

Volume Down: hold and say a command in English ("open Zen", "close window", "scroll down", "volume 30", "what can I say").
A tap still lowers the volume, or confirms when a command asks (long-short-long buzz); saying "yes" or "no" works too.
Only the fixed list in `commands.py` can run, unknown speech does nothing, and commands are never kept for later.

While holding Bixby, the listening buzz gives the mode: short-long = Auto, one pulse = English, two = Hebrew, one long = unknown.
After a double tap: short-long = Auto, one long = English, three quick = Hebrew.
Auto detects the language of each clip (`lid.py`) and treats unsure ones as Hebrew. The mode is separate from the model
selected in Hex, and the models it uses are set at the top of `server.py`.
Touchpad screen: libinput and Umbriel interpret the fingers. Two scroll, three slide the window strip (sideways) or switch
workspace (up/down), four open the overview; change that in Umbriel under `input.touchpad`. The server turns on
`input.touchpad.natural_scroll` while Umbriel runs, unless the config sets it. Ctrl, Shift, Alt and Super stay down until
the next key. If the phone goes quiet for 3 seconds, everything is released.

Working with the screen off needs root; a LineageOS update can remove it.

Dictations go through Hex's own clean-up, which needs `hex settings set labs.api_processing true`. If Hex can't do it,
the raw text is pasted with only the word replacements, and the reason is in `journalctl --user -u hex-walkie`.

Not in git (see `.gitignore`), so back these up separately if they matter: `token`, `key.pem`, `cert.pem` and
`android/signing.jks`. The server creates a new `token` if it is missing; the phone must then be paired again.

`toolchain/` holds what `build.sh` needs: `jdk/` (Temurin 21), `platform/android-36/` (platform-36_r02.zip) and
`bt/android-16/` (build-tools_r36_linux.zip), the last two from https://dl.google.com/android/repository/.
