#!/usr/bin/env bash
# Puts the checked-out code in /opt/wiretrack into service: Python packages, console tools,
# systemd units. Run by install.sh and wiretrack-update; safe to run again.
set -euo pipefail

APP=/opt/wiretrack
VENV=$APP/.venv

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

install -m 0644 "$APP"/install/systemd/*.service "$APP"/install/systemd/*.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --quiet wiretrack.service wiretrack-backup.timer
