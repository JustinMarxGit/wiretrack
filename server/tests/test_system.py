import json
import os

import httpx
import pytest

from tests.conftest import make_user
from wiretrack import config
from wiretrack.api import system

real_exists = os.path.exists


@pytest.fixture
def github(monkeypatch):
    release = {"tag_name": "v9.0.0", "name": "WireTrack v9.0.0", "body": "New things", "html_url": "https://x",
               "assets": [{"name": "WireTrack-9.0.0.apk", "browser_download_url": "https://x/app.apk"}]}
    system.transport = httpx.MockTransport(lambda r: httpx.Response(200, json=release))
    system._latest.update(at=0.0, value=None, checking=False)
    monkeypatch.setattr(system.os.path, "exists", lambda p: str(p).endswith("wiretrack-update.path") or real_exists(p))
    config.DATA_DIR.mkdir(parents=True, exist_ok=True)
    for f in ("update-request", "update.json"):
        (config.DATA_DIR / f).unlink(missing_ok=True)
    yield release
    system.transport = None
    (config.DATA_DIR / "update-request").unlink(missing_ok=True)


def _status(client, boss):
    """The GitHub check runs in the background; ask until it's done, like the app does."""
    import time
    for _ in range(50):
        r = client.get("/api/system/update", headers=boss).json()
        if not r["checking"]:
            return r
        time.sleep(0.05)
    raise AssertionError("still checking")


def test_status_answers_at_once(client, boss, github):
    import time
    started = time.monotonic()
    r = client.get("/api/system/update", headers=boss).json()
    assert time.monotonic() - started < 1 and "checking" in r and r["version"] == config.VERSION


def test_storage_report(client, boss):
    r = client.get("/api/system/storage", headers=boss).json()
    assert r["media"]["kind"] == "local" and any("own disk" in w for w in r["warnings"])
    tech = make_user(client, boss, "sam")
    assert client.get("/api/system/storage", headers=tech).status_code == 403


def test_admin_sees_update_and_can_start_it(client, boss, github):
    r = _status(client, boss)
    assert r["update_available"] and r["latest"]["tag"] == "v9.0.0" and r["latest"]["apk_url"].endswith(".apk")
    assert client.post("/api/system/update", headers=boss).json()["to"] == "v9.0.0"
    request = json.loads((config.DATA_DIR / "update-request").read_text())
    assert request["by"] == "boss" and request["to"] == "v9.0.0"
    # A second press while it runs is refused
    assert client.post("/api/system/update", headers=boss).status_code == 409
    assert client.get("/api/system/update", headers=boss).json()["requested"] is True


def test_progress_is_reported(client, boss, github):
    (config.DATA_DIR / "update.json").write_text(json.dumps({"state": "running", "step": "install", "at": 1}))
    assert _status(client, boss)["progress"]["step"] == "install"


def test_technicians_only_see_the_version(client, boss, github):
    tech = make_user(client, boss, "sam")
    assert client.get("/api/system/update", headers=tech).json() == {"version": config.VERSION}
    assert client.post("/api/system/update", headers=tech).status_code == 403


def test_no_update_when_current(client, boss, github):
    github["tag_name"] = "v" + config.VERSION
    system._latest.update(at=0.0, value=None)
    assert _status(client, boss)["update_available"] is False
    assert client.post("/api/system/update", headers=boss).json()["error"] == "up_to_date"


def test_version_compare():
    assert system._parse("v0.10.0") > system._parse("0.9.9")
    assert system._parse("v0.2.0") > system._parse("0.1.1")
