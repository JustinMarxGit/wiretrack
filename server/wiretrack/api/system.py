"""Updating the server from the app.

The server runs as an unprivileged user and can't update itself. To ask for an update it
writes DATA_DIR/update-request; a root systemd path unit (wiretrack-update.path) sees the
file and runs wiretrack-update, which backs up the database, installs the newest release,
rolls back if it doesn't start, and reports each step in DATA_DIR/update.json.
"""

import json
import os
import time

import httpx
from fastapi import APIRouter, Request

from .. import audit, config
from ..auth import CurrentCaller, client_ip, requires
from ..errors import ApiError

router = APIRouter(prefix="/api/system")

_latest: dict = {"at": 0.0, "value": None}
CACHE_SECONDS = 600
# Tests swap in an httpx.MockTransport
transport: httpx.BaseTransport | None = None


def _parse(v: str) -> tuple:
    parts = []
    for p in v.lstrip("v").split("-")[0].split("."):
        parts.append(int(p) if p.isdigit() else 0)
    return tuple(parts)


def latest_release(force: bool = False) -> dict | None:
    """Newest full GitHub release (test builds are pre-releases and never offered to servers)."""
    if not force and _latest["value"] is not None and time.monotonic() - _latest["at"] < CACHE_SECONDS:
        return _latest["value"]
    try:
        headers = {"Accept": "application/vnd.github+json", "User-Agent": f"WireTrack/{config.VERSION}"}
        with httpx.Client(timeout=10, transport=transport, headers=headers) as c:
            r = c.get(f"https://api.github.com/repos/{config.REPO}/releases/latest")
        if r.status_code != 200:
            return None
        data = r.json()
        apk = next((a for a in data.get("assets", []) if a.get("name", "").endswith(".apk")), None)
        value = {"tag": data.get("tag_name", ""), "name": data.get("name", ""), "notes": data.get("body", "")[:4000],
                 "url": data.get("html_url", ""), "published_at": data.get("published_at"),
                 "apk_url": apk.get("browser_download_url") if apk else None}
    except (httpx.HTTPError, ValueError):
        return None
    _latest.update(at=time.monotonic(), value=value)
    return value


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
    latest = latest_release(force=refresh)
    out.update({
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
