#!/usr/bin/env bash
# Installs the app on the USB-connected phone and pairs it with this PC.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"
HOST=${1:-$(openssl x509 -in ../cert.pem -noout -ext subjectAltName | grep -oP 'IP Address:\K[\d.]+' | head -1)}
P=local.hexwalkie
adb install -r hex-walkie.apk
adb shell "run-as $P mkdir -p files"
python3 -c 'import json,sys; print(json.dumps({"host":sys.argv[1],"port":int(sys.argv[2]),"token":open(sys.argv[3]).read().strip()}))' "$HOST" "${HEX_WALKIE_PORT:-8765}" "${HEX_WALKIE_TOKEN_FILE:-../token}" \
  | adb shell "run-as $P sh -c 'umask 077; cat > files/pairing.json'"
adb shell "run-as $P sh -c 'umask 077; cat > files/cert.pem'" < ../cert.pem
# Force-stopping makes Android switch the button service off, so turn it back on, keeping any others.
adb shell "am force-stop $P; pm grant $P android.permission.RECORD_AUDIO; pm grant $P android.permission.POST_NOTIFICATIONS
  cmd deviceidle whitelist +$P >/dev/null
  cur=\$(settings get secure enabled_accessibility_services | tr ':' '\n' | grep -v -e '^null\$' -e '^$P/' | tr '\n' ':')
  settings put secure enabled_accessibility_services \"\${cur}$P/.ButtonService\"
  settings put secure accessibility_enabled 1"
echo "Paired with $HOST"
