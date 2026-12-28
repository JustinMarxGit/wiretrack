"""Updating the server from the app.

The server runs as an unprivileged user and can't update itself. To ask for an update it
writes DATA_DIR/update-request; a root systemd path unit (wiretrack-update.path) sees the
file and runs wiretrack-update, which backs up the database, installs the newest release,
rolls back if it doesn't start, and reports each step in DATA_DIR/update.json.
"""

import json
import os
import shutil
import threading
import time

import httpx
from fastapi import APIRouter, Request

from .. import audit, config
from ..auth import CurrentCaller, client_ip, requires
from ..errors import ApiError
from .media import is_mounted

router = APIRouter(prefix="/api/system")

_latest: dict = {"at": 0.0, "value": None, "checking": False}
_lock = threading.Lock()
CACHE_SECONDS = 600
# Tests swap in an httpx.MockTransport
transport: httpx.BaseTransport | None = None


def _parse(v: str) -> tuple:
    parts = []
    for p in v.lstrip("v").split("-")[0].split("."):
        parts.append(int(p) if p.isdigit() else 0)
    return tuple(parts)


def _client() -> httpx.Client:
    headers = {"Accept": "application/vnd.github+json", "User-Agent": f"WireTrack/{config.VERSION}"}
    # IPv4 only: containers often get an IPv6 address with no route out, and every request would
    # first wait for IPv6 to time out
    t = transport or httpx.HTTPTransport(local_address="0.0.0.0", retries=1)
    return httpx.Client(timeout=httpx.Timeout(8, connect=4), transport=t, headers=headers)


def latest_release(force: bool = False) -> dict | None:
    """Newest full GitHub release (test builds are pre-releases and never offered to servers)."""
    if not force and _latest["value"] is not None and time.monotonic() - _latest["at"] < CACHE_SECONDS:
        return _latest["value"]
    try:
        with _client() as c:
            r = c.get(f"https://api.github.com/repos/{config.REPO}/releases/latest")
        if r.status_code != 200:
            return None
        data = r.json()
        apk = next((a for a in data.get("assets", []) if a.get("name", "").endswith(".apk")), None)
        value = {"tag": data.get("tag_name", ""), "name": data.get("name", ""),
                 "notes": (data.get("body") or "")[:4000],
                 "url": data.get("html_url", ""), "published_at": data.get("published_at"),
                 "apk_url": apk.get("browser_download_url") if apk else None}
    except (httpx.HTTPError, ValueError):
        return None
    _latest.update(at=time.monotonic(), value=value)
    return value


def refresh_in_background(force: bool = False) -> bool:
    """Starts a GitHub check unless one is running or the answer is fresh. True while checking."""
    fresh = _latest["value"] is not None and time.monotonic() - _latest["at"] < CACHE_SECONDS
    with _lock:
        if _latest["checking"]:
            return True
        if fresh and not force:
            return False
        _latest["checking"] = True

    def run():
        try:
            latest_release(force=True)
        finally:
            _latest["checking"] = False
    threading.Thread(target=run, daemon=True, name="release-check").start()
    return True


def _progress() -> dict | None:
    try:
        with open(config.DATA_DIR / "update.json") as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def _requested() -> bool:
    return (config.DATA_DIR / "update-request").exists()


@router.get("/update")
def update_status(c: CurrentCaller, refresh: bool = False):
    """Everyone may see the version; only admins see the rest and may act."""
    out = {"version": config.VERSION}
    if not c.has("settings.manage"):
        return out
    # Answers straight away; the GitHub check runs in the background and the app asks again
    checking = refresh_in_background(force=refresh)
    latest = _latest["value"]
    out.update({
        "checking": checking,
        "latest": latest,
        "update_available": bool(latest and latest["tag"] and _parse(latest["tag"]) > _parse(config.VERSION)),
        "requested": _requested(),
        "progress": _progress(),
        # The path unit only exists on servers installed with the installer
        "can_update": os.path.exists("/etc/systemd/system/wiretrack-update.path"),
    })
    return out


@router.post("/update")
def start_update(c: requires("settings.manage"), request: Request):
    if not os.path.exists("/etc/systemd/system/wiretrack-update.path"):
        raise ApiError(409, "not_supported", "This server wasn't installed with the WireTrack installer. "
                                             "Update it the way it was installed.")
    progress = _progress()
    if _requested() or (progress and progress.get("state") == "running" and time.time() - progress.get("at", 0) < 900):
        raise ApiError(409, "already_running", "An update is already running.")
    latest = latest_release(force=True)
    if not latest or _parse(latest["tag"]) <= _parse(config.VERSION):
        raise ApiError(409, "up_to_date", f"WireTrack {config.VERSION} is the newest release.")
    request_file = config.DATA_DIR / "update-request"
    tmp = request_file.with_suffix(".tmp")
    tmp.write_text(json.dumps({"by": c.user.username, "to": latest["tag"], "at": int(time.time())}))
    os.replace(tmp, request_file)
    from ..db import session
    with session() as s:
        audit.record(s, "server_update_requested", actor=c.user, ip=client_ip(request), to=latest["tag"],
                     current=config.VERSION)
    return {"ok": True, "to": latest["tag"]}


# Storage --------------------------------------------------------------------------------------

def _setup_conf() -> dict:
    out = {}
    try:
        for line in open("/etc/wiretrack/setup.conf"):
            if "=" in line:
                k, v = line.rstrip("\n").split("=", 1)
                out[k] = v
    except OSError:
        pass
    return out


def _place(path, kind: str, source: str) -> dict:
    info = {"path": str(path), "kind": kind or "local", "source": source, "connected": None, "writable": False,
            "free": None, "total": None}
    mount = "/mnt/wiretrack/media" if "/mnt/wiretrack/media" in str(path) else \
        "/mnt/wiretrack/backup" if "/mnt/wiretrack/backup" in str(path) else None
    if kind in ("smb", "nfs") and mount:
        try:
            os.listdir(mount)  # wakes the automount
        except OSError:
            pass
        info["connected"] = is_mounted(mount)
    try:
        info["writable"] = os.access(path, os.W_OK)
        u = shutil.disk_usage(path)
        info["free"], info["total"] = u.free, u.total
    except OSError:
        pass
    return info


@router.get("/storage")
def storage(c: requires("settings.manage")):
    """Where photos and backups really go, so a NAS that isn't in use is noticed."""
    conf = _setup_conf()
    media = _place(config.MEDIA_DIR, conf.get("MEDIA", ""), conf.get("MEDIA_SOURCE", str(config.MEDIA_DIR)))
    backups = _place(config.BACKUP_DIR, conf.get("BACKUP", ""), conf.get("BACKUP_SOURCE", str(config.BACKUP_DIR)))
    try:
        backups["last"] = (config.DATA_DIR / "last-backup").read_text().strip()
    except OSError:
        backups["last"] = None
    warnings = []
    if media["kind"] == "local":
        warnings.append("Photos and videos are on the server's own disk, not a NAS. Run wiretrack-setup to move them.")
    elif media["connected"] is False:
        warnings.append("The photo share isn't connected. Check the NAS, then run wiretrack-setup.")
    if conf.get("BACKUP") == "none":
        warnings.append("Backups are turned off.")
    elif backups["kind"] == "local":
        warnings.append("Backups are on the server's own disk, so they'd be lost with it. Run wiretrack-setup to "
                        "send them to a NAS.")
    elif backups["connected"] is False:
        warnings.append("The backup share isn't connected.")
    return {"media": media, "backups": backups, "warnings": warnings}
