"""Team queues and the workflow: rules that move tickets, and limits on how they move."""

from tests.conftest import make_user, role_id
from tests.test_work import _ticket


def _me(client, h):
    return client.get("/api/me", headers=h).json()["id"]


def _queue(client, h, name, members=(), **kw):
    r = client.post("/api/queues", headers=h, json={"name": name, "members": list(members), **kw})
    assert r.status_code == 201, r.text
    return r.json()


def _workflow(client, h, **body):
    r = client.put("/api/settings/workflow", headers=h, json=body)
    assert r.status_code == 200, r.text
    return r.json()["workflow"]


def _office_role(client, boss):
    r = client.post("/api/roles", headers=boss, json={"name": "Office", "permissions": ["tickets.view", "tickets.edit"]})
    assert r.status_code == 201, r.text
    return r.json()["id"]


def test_done_tickets_go_to_the_accounts_queue(client, boss):
    sam = make_user(client, boss, "sam")
    _office_role(client, boss)
    amy = make_user(client, boss, "amy", role="Office")   # can't see other people's tickets by herself
    amy_id = _me(client, amy)
    assert client.post("/api/queues", headers=sam, json={"name": "Nope"}).status_code == 403
    accounts = _queue(client, boss, "Accounts", [amy_id], color="#2e7d32")
    assert accounts["color"] == "#2E7D32" and accounts["members"][0]["name"] == "amy"
    assert client.post("/api/queues", headers=boss, json={"name": "accounts"}).status_code == 409

    _workflow(client, boss, rules=[{"name": "Invoice it", "to": "done", "queue": accounts["id"], "assign": "clear",
                                    "add_tags": ["#invoice"]}])
    t = _ticket(client, sam, assignee_id=_me(client, sam))
    assert client.get(f"/api/tickets/{t['id']}", headers=amy).status_code == 404

    client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "in_progress"})
    assert client.get(f"/api/tickets/{t['id']}", headers=sam).json()["queue"] is None  # only Done moves it
    r = client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "done"})
    assert r.status_code == 200, r.text
    got = r.json()
    assert got["queue"]["name"] == "Accounts" and got["assignee"] is None and got["tags"] == ["invoice"]

    # Amy sees it, in her queue, and was told
    seen = client.get(f"/api/tickets/{t['id']}", headers=amy).json()
    actions = [(e["action"], e["details"].get("rule")) for e in seen["history"]]
    assert ("queue", "Invoice it") in actions and ("assigned", "Invoice it") in actions
    assert [x["id"] for x in client.get("/api/tickets", headers=amy, params={"queue": "mine"}).json()] == [t["id"]]
    inbox = client.get("/api/inbox", headers=amy).json()
    assert inbox[0]["kind"] == "queue" and "waiting in Accounts" in inbox[0]["title"]
    meta = client.get("/api/meta", headers=amy).json()
    assert meta["queues"] == [{"id": accounts["id"], "name": "Accounts", "color": "#2E7D32", "mine": True}]

    # She takes it and closes it; taking it out of the queue by hand works too
    client.patch(f"/api/tickets/{t['id']}", headers=amy, json={"assignee_id": amy_id, "clear_queue": True})
    assert client.get(f"/api/tickets/{t['id']}", headers=amy).json()["queue"] is None
    assert client.get("/api/queues", headers=sam).json()[0]["waiting"] == 0

    # Deleting the queue stops rules naming it
    client.delete(f"/api/queues/{accounts['id']}", headers=boss)
    assert client.get("/api/settings/workflow", headers=boss).json()["workflow"]["rules"][0]["queue"] is None


def test_limits_on_how_tickets_move(client, boss):
    sam = make_user(client, boss, "sam")
    office = _office_role(client, boss)
    amy = make_user(client, boss, "amy", role="Office")
    tech = role_id(client, boss, "Technician")
    accounts = _queue(client, boss, "Accounts", [_me(client, amy)])
    bad = client.put("/api/settings/workflow", headers=boss, json={"statuses": {"nope": {"next": ["open"]}}})
    assert bad.status_code == 400 and bad.json()["error"] == "unknown_status"
    _workflow(client, boss, statuses={
        "open": {"next": ["in_progress"]},
        "done": {"requires": ["note", "photo"], "roles": [tech]},
        "closed": {"queues": [accounts["id"]]},
    })
    t = _ticket(client, sam)

    r = client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "closed"})
    assert r.status_code == 409 and r.json()["error"] == "status_not_next" and r.json()["allowed"] == ["in_progress"]
    assert "can only go to In progress" in r.json()["message"]
    client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "in_progress"})

    r = client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "done"})
    assert r.status_code == 409 and r.json()["needs"] == ["note", "photo"]
    assert r.json()["message"] == "Before Done, the ticket needs a note saying what was done and a photo."
    client.post(f"/api/tickets/{t['id']}/media", headers=sam, data={"id": "11111111-1111-4111-8111-111111111111"},
                files={"file": ("a.jpg", _jpeg(), "image/jpeg")})
    r = client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "done", "note": "Swapped the breaker"})
    assert r.status_code == 200, r.text
    detail = client.get(f"/api/tickets/{t['id']}", headers=sam).json()
    assert detail["notes_list"][-1]["body"] == "Swapped the breaker"

    # Only the Accounts queue closes; Office (not in the queue) and technicians can't, Amy can
    assert client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"status": "closed"}).json()["error"] == \
        "status_not_yours"
    client.post(f"/api/tickets/{t['id']}/follow", headers=sam)
    r = client.patch(f"/api/tickets/{t['id']}", headers=amy, json={"status": "closed"})
    assert r.status_code == 404  # she can't see it until it's in her queue
    client.patch(f"/api/tickets/{t['id']}", headers=sam, json={"queue_id": accounts["id"]})
    assert client.patch(f"/api/tickets/{t['id']}", headers=amy, json={"status": "closed"}).status_code == 200

    # Bulk changes are checked per ticket; admins go past the limits unless that's switched off
    t2 = _ticket(client, sam)
    r = client.post("/api/tickets/bulk", headers=sam, json={"ids": [t2["id"]], "status": "done"}).json()
    assert r["changed"] == 0 and "can only go to" in r["results"][0]["message"]
    assert client.patch(f"/api/tickets/{t2['id']}", headers=boss, json={"status": "done"}).status_code == 200
    wf = client.get("/api/settings/workflow", headers=boss).json()["workflow"]
    _workflow(client, boss, statuses=wf["statuses"], rules=wf["rules"], admins_bypass=False)
    t3 = _ticket(client, boss)
    assert client.patch(f"/api/tickets/{t3['id']}", headers=boss, json={"status": "done"}).status_code == 409
    assert office  # the role exists for amy


def _jpeg() -> bytes:
    import io

    from PIL import Image
    buf = io.BytesIO()
    Image.new("RGB", (8, 8), "red").save(buf, "JPEG")
    return buf.getvalue()
