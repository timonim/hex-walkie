# Hex Walkie

Push-to-talk dictation from a phone (Galaxy S10e, LineageOS) into the focused window on this PC, transcribed by Hex.

- `server.py`: HTTPS server on port 8765. Runs as the `hex-walkie` systemd user service.
- `index.html`: backup web client. Pair it by scanning `qr.png`.
- `android/`: the phone app. `build.sh` builds it, `install.sh` installs and pairs it over USB.

Bixby button: hold to talk, tap for Enter, double tap to cycle Auto, English, Hebrew.
While holding, the listening buzz gives the mode: short-long = Auto, one pulse = English, two = Hebrew, one long = unknown.
After a double tap: short-long = Auto, one long = English, three quick = Hebrew.
Auto detects the language of each clip (`lid.py`) and treats unsure ones as Hebrew. The mode is separate from the model
selected in Hex, and the models it uses are set at the top of `server.py`.
Working with the screen off needs root; a LineageOS update can remove it.

Dictations go through Hex's own clean-up, which needs `hex settings set labs.api_processing true`. If Hex can't do it,
the raw text is pasted with only the word replacements, and the reason is in `journalctl --user -u hex-walkie`.

Not in git (see `.gitignore`), so back these up separately if they matter: `token`, `key.pem`, `cert.pem` and
`android/signing.jks`. The server creates a new `token` if it is missing; the phone must then be paired again.

`toolchain/` holds what `build.sh` needs: `jdk/` (Temurin 21), `platform/android-36/` (platform-36_r02.zip) and
`bt/android-16/` (build-tools_r36_linux.zip), the last two from https://dl.google.com/android/repository/.
