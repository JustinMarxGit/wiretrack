import io
import threading
from datetime import timedelta

from PIL import Image

from tests.conftest import make_user
from wiretrack import config


def _site(client, h, name="Smith House", **kw):
    r = client.post("/api/sites", headers=h, json={"name": name, "address": "12 Volt St", **kw})
    assert r.status_code == 201, r.text
    return r.json()


def _ticket(client, h, title="Replace DB board", **kw):
    r = client.post("/api/tickets", headers=h, json={"title": title, **kw})
    assert r.status_code == 201, r.text
    return r.json()


def test_numbers_count_up_per_day(client, boss):
    from wiretrack.api.work import today
    day = today().strftime("%Y%m%d")
    assert [_ticket(client, boss)["number"] for _ in range(3)] == [f"{day}-1", f"{day}-2", f"{day}-3"]


def test_numbers_never_repeat_under_load(client, boss):
    numbers, errors = [], []

    def make():
        try:
            r = client.post("/api/tickets", headers=boss, json={"title": "x"})
            numbers.append(r.json()["number"])
        except Exception as e:  # pragma: no cover
            errors.append(e)
    threads = [threading.Thread(target=make) for _ in range(30)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert not errors and len(numbers) == 30 and len(set(numbers)) == 30
    assert sorted(int(n.split("-")[1]) for n in numbers) == list(range(1, 31))


def test_offline_ticket_keeps_its_day(client, boss):
    from wiretrack.api.work import today
    yesterday = today() - timedelta(days=1)
    t = _ticket(client, boss, created_on=str(yesterday))
    assert t["number"] == f"{yesterday:%Y%m%d}-1"
    long_ago = today() - timedelta(days=30)
    assert _ticket(client, boss, created_on=str(long_ago))["number"].startswith(today().strftime("%Y%m%d"))


def test_retried_create_returns_the_same_ticket(client, boss):
    import uuid
    tid = str(uuid.uuid4())
    a = _ticket(client, boss, id=tid)
    b = client.post("/api/tickets", headers=boss, json={"title": "again", "id": tid})
    assert b.json()["number"] == a["number"] and b.json()["title"] == a["title"]


def test_ticket_life(client, boss):
    site = _site(client, boss)
    t = _ticket(client, boss, site_id=site["id"], priority="high", description="Main board hums")
    assert t["site"]["name"] == "Smith House" and t["status"] == "open"
    r = client.patch(f"/api/tickets/{t['id']}", headers=boss, json={"status": "done"})
    assert r.json()["closed_at"] is not None and r.json()["rev"] > t["rev"]
    r = client.patch(f"/api/tickets/{t['id']}", headers=boss, json={"status": "open", "clear_site": True})
    assert r.json()["closed_at"] is None and r.json()["site"] is None
    assert client.patch(f"/api/tickets/{t['id']}", headers=boss, json={"status": "nonsense"}).status_code == 400


def test_filters_and_search(client, boss):
    site = _site(client, boss, "Mall")
    _ticket(client, boss, title="Lights out in parking", site_id=site["id"])
    done = _ticket(client, boss, title="Socket loose")
    client.patch(f"/api/tickets/{done['id']}", headers=boss, json={"status": "closed"})
    assert [t["title"] for t in client.get("/api/tickets", headers=boss, params={"open": True}).json()] == \
        ["Lights out in parking"]
    assert len(client.get("/api/tickets", headers=boss, params={"q": "mall"}).json()) == 1
    assert len(client.get("/api/tickets", headers=boss, params={"q": done["number"]}).json()) == 1
    assert len(client.get("/api/tickets", headers=boss, params={"site_id": site["id"]}).json()) == 1
    sites = client.get("/api/sites", headers=boss).json()
    assert sites[0]["tickets_open"] == 1


def test_people_without_view_all_see_their_own_and_unassigned(client, boss):
    client.post("/api/roles", headers=boss, json={"name": "Apprentice",
                                                  "permissions": ["tickets.view", "tickets.create", "tickets.edit"]})
    apprentice = make_user(client, boss, "appy", role="Apprentice")
    boss_id = client.get("/api/me", headers=boss).json()["id"]
    mine = _ticket(client, apprentice, title="Mine")
    theirs = _ticket(client, boss, title="Boss's", assignee_id=boss_id)
    nobodys = _ticket(client, boss, title="Nobody's")
    titles = {t["title"] for t in client.get("/api/tickets", headers=apprentice).json()}
    assert titles == {"Mine", "Nobody's"}  # unassigned tickets are always visible, so none slip through
    assert client.get(f"/api/tickets/{theirs['id']}", headers=apprentice).status_code == 404
    assert client.get(f"/api/tickets/{mine['id']}", headers=apprentice).status_code == 200
    assert client.get(f"/api/tickets/{nobodys['id']}", headers=apprentice).status_code == 200
    # Once someone takes it, it's theirs again
    client.patch(f"/api/tickets/{nobodys['id']}", headers=boss, json={"assignee_id": boss_id})
    assert client.get(f"/api/tickets/{nobodys['id']}", headers=apprentice).status_code == 404
    assert {t["title"] for t in client.get("/api/tickets", headers=apprentice).json()} == {"Mine"}


def test_assigning_needs_permission(client, boss):
    client.post("/api/roles", headers=boss, json={"name": "Apprentice",
                                                  "permissions": ["tickets.view", "tickets.create", "tickets.edit"]})
    apprentice = make_user(client, boss, "appy", role="Apprentice")
    boss_id = client.get("/api/me", headers=boss).json()["id"]
    me_id = client.get("/api/me", headers=apprentice).json()["id"]
    assert client.post("/api/tickets", headers=apprentice, json={"title": "x", "assignee_id": boss_id}).status_code == 403
    assert client.post("/api/tickets", headers=apprentice, json={"title": "x", "assignee_id": me_id}).status_code == 201
    t = _ticket(client, boss, assignee_id=boss_id)
    assert t["assignee"]["id"] == boss_id


def test_notes(client, boss):
    t = _ticket(client, boss)
    n = client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "Isolated at main switch"}).json()
    assert n["visibility"] == "internal" and n["author"] == "boss"
    tech = make_user(client, boss, "sam")
    assert client.patch(f"/api/notes/{n['id']}", headers=tech, json={"body": "hacked"}).status_code == 403
    assert client.patch(f"/api/notes/{n['id']}", headers=boss, json={"body": "Isolated at DB2"}).json()["edited_at"]
    detail = client.get(f"/api/tickets/{t['id']}", headers=boss).json()
    assert [x["body"] for x in detail["notes_list"]] == ["Isolated at DB2"]
    assert client.delete(f"/api/notes/{n['id']}", headers=boss).status_code == 200


def test_sites(client, boss):
    s = _site(client, boss, latitude=-26.2, longitude=28.04, radius_m=150)
    r = client.put(f"/api/sites/{s['id']}", headers=boss, json={"name": "Smith House", "radius_m": 200,
                                                                "latitude": -26.2, "longitude": 28.04})
    assert r.json()["radius_m"] == 200
    _ticket(client, boss, site_id=s["id"])
    viewer = make_user(client, boss, "val", role="Viewer")
    assert client.post("/api/sites", headers=viewer, json={"name": "x"}).status_code == 403


def test_deleting_a_site(client, boss):
    s = _site(client, boss)
    t = _ticket(client, boss, site_id=s["id"])
    item = client.post("/api/items", headers=boss, json={"name": "Board"}).json()
    r = client.post(f"/api/items/{item['id']}/action", headers=boss, json={"action": "install", "site_id": s["id"]})
    assert r.status_code == 200, r.text
    tech = make_user(client, boss, "sam")
    assert client.delete(f"/api/sites/{s['id']}?confirm=Smith House", headers=tech).status_code == 403  # admins only
    assert client.get(f"/api/sites/{s['id']}/usage", headers=boss).json() == {
        "tickets": 1, "items": 1, "time_entries": 0, "photos": 0}
    wrong = client.delete(f"/api/sites/{s['id']}?confirm=Smith", headers=boss)
    assert wrong.status_code == 400 and wrong.json()["error"] == "confirm_name"
    assert client.delete(f"/api/sites/{s['id']}?confirm=smith  house", headers=boss).json()["ok"]
    assert client.get(f"/api/sites/{s['id']}", headers=boss).status_code == 404
    # The ticket and the item stay, without a site; the item remembers where it was
    assert client.get(f"/api/tickets/{t['id']}", headers=boss).json()["site"] is None
    detail = client.get(f"/api/items/{item['id']}", headers=boss).json()
    assert any(h["action"] == "site_deleted" and h["details"]["site"] == "Smith House" for h in detail["history"])


def _jpeg(w=1200, h=800) -> bytes:
    buf = io.BytesIO()
    Image.new("RGB", (w, h), (200, 120, 10)).save(buf, "JPEG")
    return buf.getvalue()


def test_photo_upload_and_download(client, boss):
    t = _ticket(client, boss)
    r = client.post(f"/api/tickets/{t['id']}/media", headers=boss,
                    files={"file": ("x.bin", _jpeg(), "application/octet-stream")}, data={"caption": "Before"})
    assert r.status_code == 201, r.text
    m = r.json()
    assert m["kind"] == "photo" and m["content_type"] == "image/jpeg" and m["width"] == 1200 and m["has_thumb"]
    stored = list((config.MEDIA_DIR / "tickets" / t["number"]).iterdir())
    assert [p.name for p in stored] == [f"{m['id']}.jpg"]
    f = client.get(f"/api/media/{m['id']}/file", headers=boss)
    assert f.status_code == 200 and f.content[:3] == b"\xff\xd8\xff"
    th = client.get(f"/api/media/{m['id']}/thumb", headers=boss)
    assert th.status_code == 200 and max(Image.open(io.BytesIO(th.content)).size) <= 480
    assert client.get(f"/api/media/{m['id']}/file").status_code == 401
    assert client.get(f"/api/tickets/{t['id']}", headers=boss).json()["media_list"][0]["id"] == m["id"]
    assert client.delete(f"/api/media/{m['id']}", headers=boss).status_code == 200
    assert not (config.MEDIA_DIR / "tickets" / t["number"] / f"{m['id']}.jpg").exists()


def test_video_with_phone_thumbnail(client, boss):
    t = _ticket(client, boss)
    video = b"\x00\x00\x00\x18ftypmp42" + b"\x00" * 2000
    r = client.post(f"/api/tickets/{t['id']}/media", headers=boss, data={"duration_ms": "4200"},
                    files={"file": ("v.mp4", video, "video/mp4"), "thumb": ("t.jpg", _jpeg(320, 180), "image/jpeg")})
    m = r.json()
    assert m["kind"] == "video" and m["duration_ms"] == 4200 and m["has_thumb"]
    assert client.get(f"/api/media/{m['id']}/file", headers=boss).status_code == 200


def test_only_photos_and_videos(client, boss):
    t = _ticket(client, boss)
    r = client.post(f"/api/tickets/{t['id']}/media", headers=boss,
                    files={"file": ("evil.jpg", b"<html><script>alert(1)</script>", "image/jpeg")})
    assert r.status_code == 400 and r.json()["error"] == "unsupported_type"
    assert list((config.MEDIA_DIR / "tickets" / t["number"]).glob("*")) == []


def test_upload_size_limit(client, boss, monkeypatch):
    from wiretrack.api import media
    monkeypatch.setattr(media, "MAX_BYTES", 1000)
    t = _ticket(client, boss)
    r = client.post(f"/api/tickets/{t['id']}/media", headers=boss, files={"file": ("x.jpg", _jpeg(), "image/jpeg")})
    assert r.status_code == 413


def test_deletes_leave_tombstones(client, boss):
    t = _ticket(client, boss)
    client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "n"})
    assert client.delete(f"/api/tickets/{t['id']}", headers=boss).json()["error"] == "confirm_number"
    assert client.delete(f"/api/tickets/{t['id']}", headers=boss, params={"confirm": "20990101-1"}).status_code == 400
    assert client.delete(f"/api/tickets/{t['id']}", headers=boss, params={"confirm": t["number"]}).status_code == 200
    assert client.get(f"/api/tickets/{t['id']}", headers=boss).status_code == 404
    from wiretrack import db
    from wiretrack.models import Tombstone
    with db.session() as s:
        assert {x.table for x in s.query(Tombstone).all()} == {"tickets", "notes"}


def test_viewer_cannot_change_tickets(client, boss):
    t = _ticket(client, boss)
    viewer = make_user(client, boss, "val", role="Viewer")
    assert client.get(f"/api/tickets/{t['id']}", headers=viewer).status_code == 200
    assert client.patch(f"/api/tickets/{t['id']}", headers=viewer, json={"title": "x"}).status_code == 403
    assert client.post(f"/api/tickets/{t['id']}/notes", headers=viewer, json={"body": "x"}).status_code == 403
    assert client.post("/api/tickets", headers=viewer, json={"title": "x"}).status_code == 403


def test_only_people_who_may_delete_can(client, boss):
    t = _ticket(client, boss)
    tech = make_user(client, boss, "sam")  # Technician: no tickets.delete
    r = client.delete(f"/api/tickets/{t['id']}", headers=tech, params={"confirm": t["number"]})
    assert r.status_code == 403


def test_photos_are_turned_upright_and_can_be_rotated(client, boss):
    t = _ticket(client, boss)
    # A camera that only noted "turn 90°" (EXIF orientation 6) instead of turning the pixels
    buf = io.BytesIO()
    img = Image.new("RGB", (400, 200), (200, 120, 10))
    exif = img.getexif()
    exif[0x0112] = 6
    img.save(buf, "JPEG", exif=exif)
    r = client.post(f"/api/tickets/{t['id']}/media", headers=boss, files={"file": ("p.jpg", buf.getvalue(), "image/jpeg")})
    assert r.status_code == 201, r.text
    m = r.json()
    assert (m["width"], m["height"]) == (200, 400)
    stored = client.get(f"/api/media/{m['id']}/file", headers=boss).content
    with Image.open(io.BytesIO(stored)) as im:
        assert im.size == (200, 400) and im.getexif().get(0x0112, 1) == 1
    turned = client.post(f"/api/media/{m['id']}/rotate", headers=boss, json={"degrees": 90}).json()
    assert (turned["width"], turned["height"]) == (400, 200) and turned["rev"] > m["rev"]
    assert client.post(f"/api/media/{m['id']}/rotate", headers=boss, json={"degrees": 45}).status_code == 400
    viewer = make_user(client, boss, "val", role="Viewer")
    assert client.post(f"/api/media/{m['id']}/rotate", headers=viewer, json={"degrees": 90}).status_code == 403


def test_counts_match_the_lists_and_respect_who_can_see(client, boss):
    """The numbers beside the lists are what the lists show, also for someone who may not see every ticket."""
    from wiretrack.api.work import today
    day = today()
    sam = make_user(client, boss, "sam")
    roles = client.get("/api/roles", headers=boss).json()
    tech = next(r for r in roles if r["name"] == "Technician")
    r = client.post("/api/roles", headers=boss, json={"name": "Own work", "description": "",
                    "permissions": [p for p in tech["permissions"] if p != "tickets.view_all"]})
    assert r.status_code == 201, r.text
    own = make_user(client, boss, "own", role="Own work")
    ids = {p["username"]: p["id"] for p in client.get("/api/people", headers=boss).json()}
    q = client.post("/api/queues", headers=boss, json={"name": "Accounts", "members": []}).json()
    _ticket(client, boss, "a", assignee_id=ids["sam"], due_date=str(day - timedelta(days=1)), priority="urgent")
    b = _ticket(client, boss, "b", assignee_id=ids["sam"], due_date=str(day))
    _ticket(client, boss, "c", priority="high")
    _ticket(client, boss, "d", assignee_id=ids["own"])
    _ticket(client, boss, "e", assignee_id=ids["sam"], status="done")
    client.patch(f"/api/tickets/{b['id']}", headers=boss, json={"queue_id": q["id"]})
    for who in (boss, sam, own):
        n = client.get("/api/tickets/counts", headers=who).json()

        def rows(query, who=who):
            return len(client.get(f"/api/tickets?{query}", headers=who).json())
        assert n["open"] == rows("open=true")
        assert n["mine"] == rows("open=true&assignee=me")
        assert n["unassigned"] == rows("open=true&assignee=none")
        assert n["overdue"] == rows("due=overdue")
        assert n["today"] == rows("due=today")
        assert n["queues"].get(q["id"], 0) == rows(f"open=true&queue={q['id']}")
    assert client.get("/api/tickets/counts", headers=own).json()["open"] == 2
    assert [t["title"] for t in client.get("/api/tickets?priority=urgent,high&sort=priority", headers=boss).json()] == ["a", "c"]
