#!/usr/bin/env bash
# Puts the checked-out code in /opt/wiretrack into service: Python packages, console tools,
# systemd units. Run by install.sh and wiretrack-update; safe to run again.
set -euo pipefail
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

APP=/opt/wiretrack
VENV=$APP/.venv

# OCR for scanned PDFs (older installs didn't have it); WireTrack works without it if this fails
if ! command -v tesseract >/dev/null && command -v apt-get >/dev/null; then
    { apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends tesseract-ocr; } >/dev/null 2>&1 ||
        echo "Couldn't install tesseract-ocr; scanned PDFs won't have selectable text" >&2
fi

[[ -d $VENV ]] || python3 -m venv "$VENV"
"$VENV/bin/pip" install --quiet --upgrade pip
"$VENV/bin/pip" install --quiet -r "$APP/server/requirements.txt"

for tool in wiretrack-setup wiretrack-update wiretrack-backup; do
    install -m 0755 "$APP/install/$tool" "/usr/local/bin/$tool"
done
# "wiretrack <command>" runs the server's console commands as the service user
cat >/usr/local/bin/wiretrack <<'EOF'
#!/usr/bin/env bash
# WireTrack console commands, e.g.: wiretrack status | reset-admin | password-login on
set -a; . /etc/wiretrack/wiretrack.env; set +a
cd /opt/wiretrack/server && exec sudo -E -u wiretrack /opt/wiretrack/.venv/bin/python -m wiretrack.cli "$@"
EOF
chmod 0755 /usr/local/bin/wiretrack

install -m 0644 "$APP"/install/systemd/*.service "$APP"/install/systemd/*.timer "$APP"/install/systemd/*.path \
    /etc/systemd/system/
# Some containers can't give services their own mount namespace; then run without the sandbox
dropin=/etc/systemd/system/wiretrack.service.d/no-sandbox.conf
if systemd-run --quiet --wait --collect -p ProtectSystem=strict -p ProtectHome=yes -p PrivateTmp=yes \
    -p PrivateDevices=yes -p ProtectKernelTunables=yes -p ProtectControlGroups=yes /bin/true 2>/dev/null; then
    rm -f "$dropin"
else
    mkdir -p "$(dirname "$dropin")"
    cat >"$dropin" <<'EOF'
# Written by deploy.sh: this container doesn't support systemd's sandboxing
[Service]
ProtectSystem=no
ProtectHome=no
PrivateTmp=no
PrivateDevices=no
ProtectKernelTunables=no
ProtectKernelModules=no
ProtectControlGroups=no
EOF
fi
systemctl daemon-reload
systemctl enable --quiet wiretrack.service wiretrack-backup.timer
# "Update server" in the app; started here too so it works right after an update
systemctl enable --quiet --now wiretrack-update.path
