"""Delta sync: only what changed, deletions, visibility, paging."""

from tests.conftest import make_user
from tests.test_work import _site, _ticket


def _sync(client, h, kind, since=0, **params):
    r = client.get(f"/api/sync/{kind}", headers=h, params={"since": since, **params})
    assert r.status_code == 200, r.text
    return r.json()


def test_only_what_changed(client, boss):
    a = _ticket(client, boss, title="A")
    b = _ticket(client, boss, title="B")
    first = _sync(client, boss, "tickets")
    assert {r["title"] for r in first["rows"]} == {"A", "B"} and not first["more"]
    assert "notes_list" in first["rows"][0] and "history" in first["rows"][0]
    cursor = first["next"]
    assert _sync(client, boss, "tickets", cursor)["rows"] == []
    # A note on B is a change to B
    client.post(f"/api/tickets/{b['id']}/notes", headers=boss, json={"body": "Checked the earth"})
    again = _sync(client, boss, "tickets", cursor)
    assert [r["title"] for r in again["rows"]] == ["B"] and again["rows"][0]["notes_list"][0]["body"] == "Checked the earth"
    # Editing A
    client.patch(f"/api/tickets/{a['id']}", headers=boss, json={"title": "A2"})
    assert [r["title"] for r in _sync(client, boss, "tickets", again["next"])["rows"]] == ["A2"]


def test_deletions_and_other_kinds(client, boss):
    site = _site(client, boss)
    t = _ticket(client, boss)
    assert [r["name"] for r in _sync(client, boss, "sites")["rows"]] == ["Smith House"]
    cursor = _sync(client, boss, "deleted")["next"]
    client.delete(f"/api/tickets/{t['id']}", headers=boss, params={"confirm": t["number"]})
    gone = _sync(client, boss, "deleted", cursor)["rows"]
    assert {"table": "tickets", "id": t["id"]} in gone
    item = client.post("/api/items", headers=boss, json={"name": "Breaker", "quantity": 2, "unit": "pcs"}).json()
    rows = _sync(client, boss, "items")["rows"]
    assert rows[0]["id"] == item["id"] and "history" in rows[0]
    assert site["id"]


def test_visibility_and_paging(client, boss):
    client.post("/api/roles", headers=boss, json={"name": "Apprentice", "permissions": ["tickets.view"]})
    appy = make_user(client, boss, "appy", role="Apprentice")
    boss_id = client.get("/api/me", headers=boss).json()["id"]
    hidden = _ticket(client, boss, title="Boss's", assignee_id=boss_id)
    for i in range(5):
        _ticket(client, boss, title=f"Open {i}")
    seen, since, pages = [], 0, 0
    while True:
        page = _sync(client, appy, "tickets", since, limit=2)
        seen += [r["title"] for r in page["rows"]]
        since, pages = page["next"], pages + 1
        if not page["more"]:
            break
    assert sorted(seen) == [f"Open {i}" for i in range(5)] and pages >= 3
    ids = set(_sync(client, appy, "ticket-ids")["ids"])
    assert hidden["id"] not in ids and len(ids) == 5
    # Asking for a ticket you can't see gives nothing
    assert _sync(client, appy, "tickets", ids=hidden["id"])["rows"] == []
