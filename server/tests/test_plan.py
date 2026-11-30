import uuid
from datetime import date, timedelta

from tests.conftest import make_user
from tests.test_work import _site, _ticket


def test_my_plan(client, boss):
    sam = make_user(client, boss, "sam")
    site = _site(client, boss)
    t = _ticket(client, boss, title="DB board tripping", site_id=site["id"])
    today = date.today().isoformat()
    a = client.post("/api/todos", headers=boss, json={"title": "Fetch breakers", "day": today}).json()
    b = client.post("/api/todos", headers=boss, json={"title": "Replace breaker", "day": today, "start_time": "09:30",
                                                      "duration_min": 60, "ticket_id": t["id"]}).json()
    assert b["site"] == "Smith House" and b["ticket_number"] == t["number"]  # the ticket's site comes along
    tid = str(uuid.uuid4())
    body = {"id": tid, "title": "Order parts"}
    assert client.post("/api/todos", headers=boss, json=body).status_code == 201
    assert client.post("/api/todos", headers=boss, json=body).json()["id"] == tid  # retry: no duplicate
    assert [x["title"] for x in client.get("/api/todos", headers=boss).json()] == [
        "Fetch breakers", "Replace breaker", "Order parts"]
    client.post("/api/todos/reorder", headers=boss, json={"ids": [b["id"], a["id"]]})
    assert [x["title"] for x in client.get("/api/todos", headers=boss, params={"start": today}).json()] == [
        "Replace breaker", "Fetch breakers"]
    done = client.post(f"/api/todos/{a['id']}/done", headers=boss, json={"done": True}).json()
    assert done["done"] is True
    assert len(client.get("/api/todos", headers=boss, params={"done": False}).json()) == 2
    # Personal: sam sees none of boss's and can't touch them
    assert client.get("/api/todos", headers=sam).json() == []
    assert client.post(f"/api/todos/{a['id']}/done", headers=sam, json={"done": False}).status_code == 404
    assert client.post("/api/todos", headers=boss, json={"title": "x", "start_time": "09:00"}).status_code == 400
    edited = client.put(f"/api/todos/{a['id']}", headers=boss, json={"title": "Fetch 2 breakers", "day": today}).json()
    assert edited["title"] == "Fetch 2 breakers" and edited["done"] is False
    assert client.delete(f"/api/todos/{tid}", headers=boss).json()["ok"]


def test_calendar(client, boss):
    sam = make_user(client, boss, "sam")
    sam_id = client.get("/api/me", headers=sam).json()["id"]
    d = date.today() + timedelta(days=3)
    client.post("/api/todos", headers=sam, json={"title": "Inspect", "day": d.isoformat()})
    _ticket(client, boss, title="Due one", due_date=d.isoformat(), assignee_id=sam_id)
    _ticket(client, boss, title="Not sam's", due_date=d.isoformat())
    cal = client.get("/api/calendar", headers=sam, params={"start": date.today().isoformat(),
                                                           "end": (d + timedelta(days=1)).isoformat()}).json()
    assert [x["title"] for x in cal["todos"]] == ["Inspect"]
    assert [x["title"] for x in cal["due"]] == ["Due one"]


def test_ticket_summary(client, boss):
    site = _site(client, boss)
    t = _ticket(client, boss, title="Geyser", site_id=site["id"], due_date=(date.today() - timedelta(days=1)).isoformat())
    cable = client.post("/api/items", headers=boss, json={"name": "Cable", "quantity": 50, "unit": "m"}).json()
    client.post(f"/api/items/{cable['id']}/action", headers=boss, json={"action": "install", "ticket_id": t["id"],
                                                                       "quantity": 10, "install_location": "DB1"})
    breaker = client.post("/api/items", headers=boss, json={"name": "Breaker 20A"}).json()
    client.post(f"/api/items/{breaker['id']}/action", headers=boss, json={"action": "allocate", "ticket_id": t["id"]})
    client.post("/api/todos", headers=boss, json={"title": "Test RCD", "ticket_id": t["id"]})
    s = client.get(f"/api/tickets/{t['id']}/summary", headers=boss).json()
    assert s["status"] == "Open" and s["overdue"] is True
    assert any("installed" in x and "10 m Cable at DB1" in x for x in s["done"])
    assert any(x.startswith("Install 1 pcs Breaker 20A") for x in s["todo"])
    assert any(x.startswith("Test RCD") for x in s["todo"])
    assert any(x.startswith("Overdue") for x in s["todo"])
    assert any(x.startswith("Nobody has it yet") for x in s["todo"])
