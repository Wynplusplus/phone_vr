#!/bin/bash
# Lets ShineView on the phone (connected by USB) show the screen of a Raspberry Pi that runs macOS (ProjectMalum).
# Usage: tools/pair-pi.sh PI_COMMAND PI_ROOT_COMMAND [adb serial]
#   the first two run a shell command on the Pi over SSH, as the normal user and as root.
# The phone's key may only start fbview.sh (view only): no shell, no forwarding. Running this again replaces the old key.
set -euo pipefail
PI=$1 PIROOT=$2; ADB=(${ADB:-$HOME/Android/Sdk/platform-tools/adb}); [ -n "${3:-}" ] && ADB+=(-s "$3")
P=org.shineview.app D=/sdcard/Android/data/$P/files V="/Library/Application Support/Malum/fbview.sh"
"${ADB[@]}" shell am start -n $P/org.novavr.app.theater.TheaterActivity -a $P.PI >/dev/null
KEY=; for _ in $(seq 15); do KEY=$("${ADB[@]}" shell cat $D/pi_key.pub 2>/dev/null | tr -d '\r' || true); [[ $KEY == ecdsa-sha2-nistp256\ * ]] && break; sleep 1; done
[[ $KEY =~ ^ecdsa-sha2-nistp256\ [A-Za-z0-9+/=]+\ ShineView$ ]] || { echo "ShineView did not provide its key"; exit 1; }
USER_=$("$PI" 'id -un'); [[ $USER_ =~ ^[A-Za-z0-9_.-]+$ ]]
HOST=$("$PI" 'ipconfig getifaddr en1 || ipconfig getifaddr en0')
HOSTKEY=$("$PI" "cut -d' ' -f2 /etc/ssh/ssh_host_ecdsa_key.pub"); [[ $HOSTKEY =~ ^[A-Za-z0-9+/=]+$ ]]
"$PI" "umask 077; mkdir -p ~/.ssh; touch ~/.ssh/authorized_keys; { grep -v ' ShineView\$' ~/.ssh/authorized_keys || true; echo 'restrict,command=\"/usr/bin/sudo -n \\\"$V\\\"\" $KEY'; } > ~/.ssh/ak.new && mv ~/.ssh/ak.new ~/.ssh/authorized_keys"
"$PIROOT" "umask 227; echo '$USER_ ALL=(root) NOPASSWD: ${V// /\\ } \"\"' > /private/tmp/shineview.sudo && visudo -cf /private/tmp/shineview.sudo && install -o root -g wheel -m 440 /private/tmp/shineview.sudo /private/etc/sudoers.d/shineview; rm -f /private/tmp/shineview.sudo; visudo -c >/dev/null && echo 'sudo rule checked'"
T=$(mktemp); trap 'rm -f "$T"' EXIT
printf '{"name":"Raspberry Pi","user":"%s","host":"%s","hostKey":"%s"}\n' "$USER_" "$HOST" "$HOSTKEY" > "$T"
"${ADB[@]}" push "$T" $D/pi.json >/dev/null
"${ADB[@]}" shell am force-stop $P
echo "Paired with $USER_@$HOST"
