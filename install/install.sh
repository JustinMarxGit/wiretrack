#!/usr/bin/env bash
# Installs WireTrack inside a Debian 12/13 LXC or VM. ct/wiretrack.sh on the Proxmox host runs
# this for you; to run it by hand inside a fresh Debian container or VM:
#
#   curl -fsSL https://raw.githubusercontent.com/JustinMarxGit/wiretrack/main/install/install.sh | bash
#
# It installs the system packages, PostgreSQL and the app, then runs wiretrack-setup, which
# asks about the database, storage, backups and the admin account (or reads them from the
# WT_* variables listed in wiretrack-setup, for unattended installs).
#
# Environment: WIRETRACK_PORT (8000), WIRETRACK_REPO (JustinMarxGit/wiretrack),
#              WIRETRACK_REF (newest release), TZ (keep current), WIRETRACK_VERBOSE (0),
#              WT_SETUP (interactive | auto | skip)
set -euo pipefail
# pct exec / cloud-init can start us with a minimal PATH and a locale the guest doesn't have
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export LANG=C.UTF-8 LC_ALL=C.UTF-8
unset LANGUAGE

PORT="${WIRETRACK_PORT:-8000}"
REPO="${WIRETRACK_REPO:-JustinMarxGit/wiretrack}"
REF="${WIRETRACK_REF:-}"
APP=/opt/wiretrack
VERBOSE="${WIRETRACK_VERBOSE:-0}"
LOG=/var/log/wiretrack-install.log

GN=$'\e[32m' RD=$'\e[31m' BL=$'\e[36m' CL=$'\e[0m'
step=""
info() { step="$*"; echo -e " ${BL}…${CL} $*"; }
ok() { echo -e " ${GN}✓${CL} $*"; }
fail() { echo -e " ${RD}✗${CL} Failed while: $step. Details: $LOG" >&2; exit 1; }
trap fail ERR
quiet() { if [[ $VERBOSE == 1 ]]; then "$@"; else "$@" >>"$LOG" 2>&1; fi; }

[[ $EUID -eq 0 ]] || { echo "Run as root." >&2; exit 1; }
[[ -f /etc/debian_version ]] || { echo "WireTrack's installer supports Debian only." >&2; exit 1; }
[[ $PORT =~ ^[0-9]+$ ]] && ((PORT > 0 && PORT < 65536)) || { echo "WIRETRACK_PORT must be a port number." >&2; exit 1; }
: >"$LOG"

# Same fixes the community scripts apply: Debian 13 templates can leave / owned by
# nobody, and /etc without o+x stops apt's _apt user from reading resolv.conf
[[ "$(stat -c %U /)" == root ]] || chown root:root /
(( 0$(stat -c %a /etc) & 1 )) || chmod o+x /etc

if [[ -n ${TZ:-} && -f /usr/share/zoneinfo/$TZ ]]; then
    ln -sf "/usr/share/zoneinfo/$TZ" /etc/localtime
    echo "$TZ" >/etc/timezone
    ok "Timezone $TZ"
fi

info "Installing system packages (PostgreSQL, Python, network storage tools)"
export DEBIAN_FRONTEND=noninteractive
quiet apt-get update
quiet apt-get install -y --no-install-recommends \
    ca-certificates curl git sudo python3 python3-venv postgresql postgresql-contrib \
    cifs-utils nfs-common smbclient rclone whiptail procps locales tesseract-ocr
ok "System packages"

info "Creating the wiretrack user and folders"
id wiretrack &>/dev/null || useradd --system --home-dir /var/lib/wiretrack --shell /usr/sbin/nologin wiretrack
install -d -m 0750 -o wiretrack -g wiretrack /var/lib/wiretrack /var/lib/wiretrack/media /var/lib/wiretrack/backups
install -d -m 0755 -o root -g root /etc/wiretrack /mnt/wiretrack
install -d -m 0700 -o root -g root /etc/wiretrack/creds
if [[ ! -f /etc/wiretrack/secret.key ]]; then
    # Encrypts 2FA seeds and SSO secrets in the database (Fernet key: 32 random bytes, base64url)
    python3 -c 'import base64,os; print(base64.urlsafe_b64encode(os.urandom(32)).decode())' >/etc/wiretrack/secret.key
fi
chown root:wiretrack /etc/wiretrack/secret.key
chmod 0640 /etc/wiretrack/secret.key
ok "User and folders"

info "Downloading WireTrack"
if [[ -z $REF ]]; then
    # GitHub sends this page on to the newest release (/releases/tag/v1.2.3), or to /releases if there's none yet. Not
    # through its API, which refuses after 60 questions an hour. Without an answer the install stops: it mustn't
    # quietly put unreleased code into service.
    newest="$(curl -fsSL --retry 3 -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest" 2>>"$LOG")"
    case $newest in
        */releases/tag/*) REF="${newest##*/releases/tag/}" ;;
        */releases) REF=main ;;
        *) echo "Unexpected answer from GitHub: $newest" >>"$LOG"; false ;;
    esac
fi
if [[ -d $APP/.git ]]; then
    quiet git -C "$APP" fetch --tags --force origin
else
    rm -rf "$APP"
    quiet git clone "https://github.com/$REPO.git" "$APP"
fi
quiet git -C "$APP" checkout --force "$REF"
chown -R root:root "$APP"
ok "WireTrack $(cat "$APP/VERSION") ($REF)"

info "Starting PostgreSQL"
# The database may sit on its own disk mounted at /var/lib/postgresql (ct/wiretrack.sh offers that)
chown postgres:postgres /var/lib/postgresql
quiet systemctl enable --now postgresql
ok "PostgreSQL $(sudo -u postgres psql -tAc 'SHOW server_version' | cut -d' ' -f1)"

if [[ ! -f /etc/wiretrack/wiretrack.env ]]; then
    install -m 0640 -o root -g wiretrack /dev/null /etc/wiretrack/wiretrack.env
    cat >/etc/wiretrack/wiretrack.env <<EOF
# WireTrack service settings. wiretrack-setup keeps these up to date; after editing by hand:
#   systemctl restart wiretrack
WIRETRACK_PORT=$PORT
WIRETRACK_WORKERS=$(( $(nproc) > 4 ? 4 : $(nproc) ))
WIRETRACK_REPO=$REPO
WIRETRACK_DATA_DIR=/var/lib/wiretrack
WIRETRACK_SECRET_KEY_FILE=/etc/wiretrack/secret.key
WIRETRACK_DATABASE_URL=postgresql+psycopg:///wiretrack?host=/var/run/postgresql
WIRETRACK_MEDIA_DIR=/var/lib/wiretrack/media
WIRETRACK_BACKUP_DIR=/var/lib/wiretrack/backups
WIRETRACK_BASE_URL=http://$(hostname -I | awk '{print $1}'):$PORT
# Reverse proxies allowed to set X-Forwarded-For (comma-separated IPs, or * to trust any)
WIRETRACK_TRUSTED_PROXIES=127.0.0.1
WIRETRACK_TZ=$(cat /etc/timezone 2>/dev/null || echo UTC)
EOF
    ok "/etc/wiretrack/wiretrack.env"
fi

info "Installing the app and services"
quiet bash "$APP/install/deploy.sh"
ok "App installed"

case "${WT_SETUP:-interactive}" in
    skip) echo "   Run wiretrack-setup to finish (database, storage, backups, admin account)." ;;
    auto) /usr/local/bin/wiretrack-setup --auto ;;
    *) /usr/local/bin/wiretrack-setup ;;
esac
