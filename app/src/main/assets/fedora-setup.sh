#!/data/data/com.termux/files/usr/bin/bash
# ShineView, based on NovaVR.
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Installs Fedora with KDE in Termux (no root, no virtual machine) and a
# "fedora" command that starts it for ShineView's Fedora page.
# Usage: setup.sh PASSWORD    Running it again updates the scripts and
# continues an interrupted installation; it keeps your files.
set -eu
NAME=shineview-fedora
PASSWORD=${1:?Copy the whole command from the Fedora page in ShineView}
case $PASSWORD in *[!A-Za-z0-9]*) echo "Bad password"; exit 1;; esac
say() { printf '\n\033[1;34m== %s\033[0m\n' "$*"; }

[ -n "${PREFIX:-}" ] && [ -d "$PREFIX" ] || { echo "Run this in Termux."; exit 1; }
free=$(df -Pk "$HOME" | awk 'NR==2 {print int($4 / 1048576)}')
need=6; [ ! -e "$PREFIX/bin/fedora" ] || need=1 # already installed once
[ "$free" -ge "$need" ] || { echo "Fedora needs $need GB of free storage; only $free GB left."; exit 1; }

say "1/4  Termux tools"
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y -o Dpkg::Options::=--force-confold proot-distro

inside() { proot-distro login "$NAME" -- "$@"; }

say "2/4  Fedora"
if inside true 2>/dev/null; then
    echo "Already installed."
else
    proot-distro install --name "$NAME" registry.fedoraproject.org/fedora:44 ||
        proot-distro install --name "$NAME" fedora:44 ||
        proot-distro install --override-alias "$NAME" fedora
fi

say "3/4  KDE (about 1 GB to download, this takes a while)"
# KDE after 6.6 needs a graphics chip that apps on Android cannot reach, so KDE
# and Qt stay at Fedora 44's original version. Everything else is updated.
inside /bin/bash -ec '
cat > /etc/dnf/libdnf5.conf.d/80-shineview.conf <<EOF
[main]
install_weak_deps=False
tsflags=nodocs,nocaps
max_parallel_downloads=6
EOF
dnf -y config-manager setopt "updates.excludepkgs=plasma*,kwin*,qt6*,kf6*,libplasma*,kscreen*,libkscreen*,layer-shell-qt*,kdecoration*,breeze*,kglobalacceld*,kwayland*,libkworkspace*,libksysguard*,ksystemstats*,kactivitymanagerd*,kpipewire*,milou*,konsole*,dolphin*,kwrite*,kate*,aurorae*,kde-*,polkit-kde*,xdg-desktop-portal-kde*,powerdevil*,python3-pyqt6*"
dnf -y install plasma-desktop plasma-workspace plasma-workspace-x11 kwin-x11 \
    breeze-icon-theme plasma-breeze konsole dolphin kwrite firefox \
    tigervnc-server-minimal dbus-daemon dbus-tools mesa-dri-drivers \
    google-noto-sans-vf-fonts google-noto-sans-mono-vf-fonts xkeyboard-config \
    procps-ng sudo passwd
dnf clean packages
id fedora >/dev/null 2>&1 || useradd -m fedora
echo "fedora ALL=(ALL) NOPASSWD: ALL" > /etc/sudoers.d/shineview
chmod 4755 /usr/bin/sudo # proot has to read it
# The account has no password, so a locked screen could never be opened again.
mkdir -p /etc/xdg
grep -qs "action/lock_screen" /etc/xdg/kdeglobals ||
    printf "\n[KDE Action Restrictions][\$i]\naction/lock_screen=false\n" >> /etc/xdg/kdeglobals
'

say "4/4  Start command"
inside /bin/bash -ec '
cat > /usr/local/bin/shineview-desktop
chmod 755 /usr/local/bin/shineview-desktop' <<'DESKTOP'
#!/bin/bash
# KDE on a VNC display that only this phone can reach, drawn by the processor.
export LANG=C.UTF-8 DISPLAY=:7 XDG_RUNTIME_DIR=/tmp/runtime-$(id -u)
export LIBGL_ALWAYS_SOFTWARE=1 QT_QUICK_BACKEND=software MOZ_ENABLE_WAYLAND=0
# Firefox's own sandbox cannot work without a Linux kernel of our own.
export MOZ_DISABLE_CONTENT_SANDBOX=1 MOZ_DISABLE_GMP_SANDBOX=1 MOZ_DISABLE_RDD_SANDBOX=1 MOZ_DISABLE_SOCKET_PROCESS_SANDBOX=1
rm -rf "$XDG_RUNTIME_DIR" /tmp/.X7-lock /tmp/.X11-unix/X7
mkdir -p -m 700 "$XDG_RUNTIME_DIR"; mkdir -p -m 1777 /tmp/.X11-unix /tmp/.ICE-unix
mkdir -p ~/.config/autostart
if [ ! -e ~/.config/shineview-defaults ]; then
    set_() { kwriteconfig6 --file "$1" --group "$2" --key "$3" "$4"; }
    set_ startkderc General systemdBoot false
    set_ kscreenlockerrc Daemon Autolock false
    set_ kwinrc Compositing Enabled false
    set_ kdeglobals KDE AnimationDurationFactor 0
    set_ baloofilerc "Basic Settings" Indexing-Enabled false
    set_ ksmserverrc General loginMode emptySession
    set_ kwalletrc Wallet Enabled false
    # Android limits the number of background processes.
    for a in org.kde.kaccess gmenudbusmenuproxy xembedsniproxy polkit-kde-authentication-agent-1 powerdevil org.kde.discover.notifier geoclue-demo-agent at-spi-dbus-bus; do
        [ -e "/etc/xdg/autostart/$a.desktop" ] && printf '[Desktop Entry]\nType=Application\nHidden=true\n' > ~/.config/autostart/$a.desktop
    done
    touch ~/.config/shineview-defaults
fi
Xvnc :7 -geometry 1280x720 -depth 24 -rfbport 5907 -localhost -SecurityTypes VncAuth \
    -PasswordFile ~/.config/shineview-vnc -AlwaysShared >/tmp/shineview-vnc.log 2>&1 &
vnc=$!
trap 'kill $vnc 2>/dev/null' EXIT
for _ in $(seq 100); do [ -S /tmp/.X11-unix/X7 ] && break; sleep .1; done
dbus-run-session -- startplasma-x11 >/tmp/shineview-kde.log 2>&1
DESKTOP
printf '%s' "$PASSWORD" | inside /bin/bash -ec '
install -d -o fedora -g fedora -m 700 /home/fedora/.config
vncpasswd -f > /home/fedora/.config/shineview-vnc
chmod 600 /home/fedora/.config/shineview-vnc
chown fedora:fedora /home/fedora/.config/shineview-vnc'

cat > "$PREFIX/bin/fedora" <<E2
#!$PREFIX/bin/bash
# Starts Fedora KDE for ShineView. "fedora shell" opens a command line in it.
if [ "\${1:-}" = shell ]; then exec proot-distro login $NAME --user fedora; fi
echo "Fedora is starting. Open Fedora in ShineView. Ctrl+C here stops it."
proot-distro login $NAME --user fedora -- /usr/local/bin/shineview-desktop
echo "Fedora has stopped."
E2
chmod 700 "$PREFIX/bin/fedora"
say "Done. Type  fedora  to start it, then open Fedora in ShineView."
