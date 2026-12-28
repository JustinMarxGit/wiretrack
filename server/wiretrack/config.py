"""Runtime settings, all read from the environment.

In the LXC these come from /etc/wiretrack/wiretrack.env (loaded by the systemd unit and
written by wiretrack-setup). For development, set WIRETRACK_DATABASE_URL and
WIRETRACK_DATA_DIR to somewhere writable.
"""

import os
from pathlib import Path

PACKAGE_DIR = Path(__file__).resolve().parent
VERSION = (PACKAGE_DIR.parent.parent / "VERSION").read_text().strip()
# Bumped when the app and server stop understanding each other; the app checks it on connect
API_VERSION = 1
REPO = os.environ.get("WIRETRACK_REPO", "JustinMarxGit/wiretrack")


def _path(name: str, default: str) -> Path:
    return Path(os.environ.get(name, default))


def database_url() -> str:
    return os.environ.get("WIRETRACK_DATABASE_URL", "postgresql+psycopg://wiretrack@/wiretrack")


DATA_DIR = _path("WIRETRACK_DATA_DIR", "/var/lib/wiretrack")
SECRET_KEY_FILE = _path("WIRETRACK_SECRET_KEY_FILE", "/etc/wiretrack/secret.key")
MEDIA_DIR = _path("WIRETRACK_MEDIA_DIR", "/var/lib/wiretrack/media")
BACKUP_DIR = _path("WIRETRACK_BACKUP_DIR", "/var/lib/wiretrack/backups")

# Public address people use, e.g. https://wiretrack.example.com. OIDC callbacks are built from it.
BASE_URL = os.environ.get("WIRETRACK_BASE_URL", "http://localhost:8000").rstrip("/")
# Other addresses the web admin may be opened at and still sign in with SSO (e.g. a NetBird address), comma separated
EXTRA_ORIGINS = [o.strip().rstrip("/") for o in os.environ.get("WIRETRACK_EXTRA_ORIGINS", "").split(",") if o.strip()]
# The API's own documentation at /api/docs. Off unless asked for: it tells everyone who can reach the server how it's
# built, and its page runs a script from another site (a CDN) at the address where admins sign in
API_DOCS = os.environ.get("WIRETRACK_API_DOCS", "").strip().lower() in ("1", "yes", "true", "on")
TIMEZONE = os.environ.get("WIRETRACK_TZ", os.environ.get("TZ", "UTC"))
