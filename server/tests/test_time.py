import uuid
from datetime import UTC, datetime, timedelta

from tests.conftest import make_user


def _site(client, h, name="Smith House"):
    r = client.post("/api/sites", headers=h, json={"name": name, "latitude": -33.9, "longitude": 18.4})
    assert r.status_code == 201, r.text
    return r.json()


def _ticket(client, h, site_id=None, title="Board swap"):
    r = client.post("/api/tickets", headers=h, json={"title": title, "site_id": site_id})
    assert r.status_code == 201, r.text
    return r.json()


def _at(hours_ago: float) -> str:
    return (datetime.now(UTC) - timedelta(hours=hours_ago)).isoformat()


def test_logging_time_and_the_timer(client, boss):
    t = _ticket(client, boss)
    r = client.post("/api/time", headers=boss, json={"ticket_id": t["id"], "started_at": _at(3), "ended_at": _at(1),
                                                     "note": "Swapped board"})
    assert r.status_code == 201, r.text
    assert r.json()["minutes"] in (119, 120) and r.json()["ticket_number"] == t["number"]
    bad = client.post("/api/time", headers=boss, json={"started_at": _at(1), "ended_at": _at(2)})
    assert bad.status_code == 400 and bad.json()["error"] == "bad_times"
    too_long = client.post("/api/time", headers=boss, json={"started_at": _at(30), "ended_at": _at(1)})
    assert too_long.json()["error"] == "too_long"

    first = client.post("/api/time/timer/start", headers=boss, json={"ticket_id": t["id"]}).json()
    assert first["running"] is True
    second = client.post("/api/time/timer/start", headers=boss, json={}).json()  # stops the first
    assert client.get("/api/time/timer", headers=boss).json()["running"]["id"] == second["id"]
    stopped = client.post("/api/time/timer/stop", headers=boss).json()["stopped"]
    assert stopped["id"] == second["id"] and stopped["running"] is False
    entries = client.get("/api/time", headers=boss, params={"ticket_id": t["id"]}).json()
    assert len(entries) == 2 and not any(e["running"] for e in entries)


def test_retries_and_edits(client, boss):
    eid = str(uuid.uuid4())
    body = {"id": eid, "started_at": _at(2), "ended_at": _at(1)}
    assert client.post("/api/time", headers=boss, json=body).status_code == 201
    assert client.post("/api/time", headers=boss, json=body).json()["id"] == eid  # offline retry: no duplicate
    assert len(client.get("/api/time", headers=boss).json()) == 1
    r = client.put(f"/api/time/{eid}", headers=boss, json={**body, "note": "Fixed", "ended_at": _at(0.5)})
    assert r.json()["note"] == "Fixed" and r.json()["minutes"] in (89, 90)
    assert client.delete(f"/api/time/{eid}", headers=boss).json()["ok"]
    assert client.get("/api/time", headers=boss).json() == []


def test_people_only_see_their_own_time(client, boss):
    sam = make_user(client, boss, "sam")
    viewer = make_user(client, boss, "val", role="Viewer")
    client.post("/api/time", headers=boss, json={"started_at": _at(2), "ended_at": _at(1)})
    mine = client.post("/api/time", headers=sam, json={"started_at": _at(2), "ended_at": _at(1)}).json()
    assert [e["id"] for e in client.get("/api/time", headers=sam).json()] == [mine["id"]]
    assert len(client.get("/api/time", headers=boss).json()) == 2  # admin sees everyone
    boss_id = client.get("/api/me", headers=boss).json()["id"]
    assert client.get("/api/time", headers=sam, params={"user_id": boss_id}).status_code == 403
    assert client.post("/api/time", headers=sam, json={"user_id": boss_id, "started_at": _at(2),
                                                       "ended_at": _at(1)}).status_code == 403
    boss_entry = next(e for e in client.get("/api/time", headers=boss).json() if e["user_id"] == boss_id)
    assert client.delete(f"/api/time/{boss_entry['id']}", headers=sam).status_code == 404
    assert client.get("/api/time", headers=viewer).status_code == 403  # no time.track


def test_visits_become_suggestions(client, boss):
    site = _site(client, boss)
    t = _ticket(client, boss, site["id"])
    v1, v2, blip = (str(uuid.uuid4()) for _ in range(3))
    visits = [
        {"id": v1, "site_id": site["id"], "entered_at": _at(5), "left_at": _at(4)},
        # back after 3 minutes at the van: joined with the first
        {"id": v2, "site_id": site["id"], "entered_at": _at(4 - 3 / 60), "left_at": _at(2)},
        {"id": blip, "site_id": site["id"], "entered_at": _at(1), "left_at": _at(1 - 1 / 60)},  # drove past
    ]
    assert client.post("/api/visits", headers=boss, json={"visits": visits}).json()["saved"] == 3
    assert client.post("/api/visits", headers=boss, json={"visits": visits}).json()["saved"] == 3  # resend is fine
    assert len(client.get("/api/visits", headers=boss).json()) == 3

    sug = client.get("/api/time/suggestions", headers=boss, params={"ticket_id": t["id"]}).json()
    assert len(sug) == 1 and sug[0]["minutes"] in (179, 180)
    assert sug[0]["tickets"] == [{"id": t["id"], "number": t["number"], "title": t["title"]}]

    # Logging the first hour leaves only the rest to suggest
    client.post("/api/time", headers=boss, json={"ticket_id": t["id"], "started_at": sug[0]["start"],
                                                 "ended_at": _at(4), "source": "suggested"})
    left = client.get("/api/time/suggestions", headers=boss).json()
    assert len(left) == 1 and left[0]["minutes"] in (119, 120)


def test_report_totals(client, boss):
    site = _site(client, boss)
    a, b = _ticket(client, boss, site["id"], "A"), _ticket(client, boss, None, "B")
    for ticket, start, end in ((a, 5, 4), (a, 3, 2.5), (b, 2, 1)):
        client.post("/api/time", headers=boss, json={"ticket_id": ticket["id"], "started_at": _at(start),
                                                     "ended_at": _at(end)})
    today = datetime.now(UTC).date()
    r = client.get("/api/time/report", headers=boss, params={"start": (today - timedelta(days=1)).isoformat(),
                                                             "end": (today + timedelta(days=1)).isoformat(),
                                                             "group": "ticket"}).json()
    assert r["total_minutes"] in range(149, 152)
    by_label = {g["label"]: g for g in r["groups"]}
    assert by_label[f"{a['number']} A"]["entries"] == 2
    sites = client.get("/api/time/report", headers=boss, params={"start": today.isoformat(), "end": today.isoformat(),
                                                                 "group": "site"}).json()
    assert {g["label"] for g in sites["groups"]} <= {"Smith House", "No site"}


def test_prefs_follow_the_person(client, boss):
    sam = make_user(client, boss, "sam")
    assert client.get("/api/me/prefs", headers=sam).json() == {"prefs": {}, "default_look": {}}
    look = {"look": {"theme": "dark", "primary": "#1565C0", "font": "atkinson", "gloves": True}}
    assert client.put("/api/me/prefs", headers=sam, json={"prefs": look}).json()["prefs"] == look
    assert client.get("/api/me/prefs", headers=sam).json()["prefs"] == look
    assert client.get("/api/me/prefs", headers=boss).json()["prefs"] == {}  # only sam's
    too_big = client.put("/api/me/prefs", headers=sam, json={"prefs": {"x": "a" * 70000}})
    assert too_big.status_code == 400

    assert client.put("/api/settings/look", headers=sam, json={"theme": "light"}).status_code == 403
    client.put("/api/settings/look", headers=boss, json={"theme": "light", "density": "compact"})
    client.put("/api/settings/look", headers=boss, json={"theme": "light"})  # replaced, not merged
    assert client.get("/api/me/prefs", headers=sam).json()["default_look"] == {"theme": "light"}

    assert client.get("/api/settings/time", headers=sam).json() == {"merge_gap_minutes": 5, "min_visit_minutes": 3}
    assert client.put("/api/settings/time", headers=boss, json={"merge_gap_minutes": 10,
                                                                "min_visit_minutes": 5}).status_code == 200
