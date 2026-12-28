"""Ways the server used to lose, double or hide people's work."""

import threading
import time
import uuid
from datetime import date

import pytest


def _ticket(client, h, **kw):
    r = client.post("/api/tickets", headers=h, json={"title": "t", **kw})
    assert r.status_code == 201, r.text
    return r.json()


def _item(client, h, **kw):
    r = client.post("/api/items", headers=h, json={"name": "cable", **kw})
    assert r.status_code == 201, r.text
    return r.json()


def _act(client, h, item, **kw):
    r = client.post(f"/api/items/{item['id']}/action", headers=h, json=kw)
    assert r.status_code == 200, r.text
    return r.json()["item"]


def _cursor(client, h, kind):
    since, more = 0, True
    while more:
        p = client.get(f"/api/sync/{kind}?since={since}", headers=h).json()
        since, more = p["next"], p["more"]
    return since


def _changed(client, h, kind, since):
    return [r["id"] for r in client.get(f"/api/sync/{kind}?since={since}", headers=h).json()["rows"]]


def test_a_slow_change_isnt_skipped_by_a_phone_that_synced_meanwhile(client, boss):
    from wiretrack import db
    from wiretrack.models import Site
    with db.session() as slow:
        site = Site(name="slow")
        slow.add(site)
        slow.flush()
        client.post("/api/sites", headers=boss, json={"name": "fast"})
        cursor = _cursor(client, boss, "sites")
    names = [r["name"] for r in client.get(f"/api/sync/sites?since={cursor}", headers=boss).json()["rows"]]
    assert sorted(names) == ["fast", "slow"]
    assert _changed(client, boss, "sites", _cursor(client, boss, "sites")) == []


def test_removing_something_from_a_ticket_reaches_the_phones(client, boss):
    t, other = _ticket(client, boss), _ticket(client, boss)
    note = client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "x"}).json()
    photo = client.post(f"/api/tickets/{t['id']}/media", headers=boss,
                        files={"file": ("a.jpg", b"\xff\xd8\xff" + b"0" * 50)}).json()
    link = client.post(f"/api/tickets/{t['id']}/links", headers=boss, json={"to_id": other["id"]}).json()
    for url in (f"/api/notes/{note['id']}", f"/api/media/{photo['id']}", f"/api/ticket-links/{link['id']}"):
        cursor = _cursor(client, boss, "tickets")
        assert client.delete(url, headers=boss).status_code == 200
        assert t["id"] in _changed(client, boss, "tickets", cursor), url


def test_everything_on_an_item_reaches_the_phones(client, boss):
    i = _item(client, boss, manufacturer="A", model="B")
    twin = _item(client, boss, manufacturer="a", model="b ")
    tpl = client.post("/api/checklist-templates", headers=boss, json={
        "name": "c", "blocks": [{"id": "a", "type": "step", "input": "check", "label": "l"}]}).json()
    made = {}

    def change(name, method, url, **kw):
        cursor = _cursor(client, boss, "items")
        r = client.request(method, url, headers=boss, **kw)
        assert r.status_code < 300, r.text
        made[name] = r.json().get("id")
        return _changed(client, boss, "items", cursor)

    base = f"/api/items/{i['id']}"
    assert i["id"] in change("run", "POST", f"{base}/checklists", json={"template_id": tpl["id"]})
    assert i["id"] in change("", "POST", f"/api/checklists/{made['run']}/answer", json={"key": "a", "value": True})
    assert i["id"] in change("", "DELETE", f"/api/checklists/{made['run']}")
    assert i["id"] in change("", "POST", f"{base}/configs", json={"name": "n", "body": "b"})
    assert i["id"] in change("login", "POST", f"{base}/logins", json={"label": "n"})
    assert i["id"] in change("", "PUT", f"/api/logins/{made['login']}", json={"label": "m"})
    assert i["id"] in change("", "DELETE", f"/api/logins/{made['login']}")
    doc = {"data": {"share_with_model": "true"}, "files": {"file": ("m.txt", b"hello")}}
    assert {i["id"], twin["id"]} <= set(change("doc", "POST", f"{base}/documents", **doc))
    assert {i["id"], twin["id"]} <= set(change("", "DELETE", f"/api/documents/{made['doc']}"))


def test_a_shared_manual_outlives_the_item_it_was_added_to(client, boss):
    a, b = _item(client, boss, manufacturer="A", model="B"), _item(client, boss, manufacturer="A", model="B")
    base = f"/api/items/{a['id']}/documents"
    client.post(base, headers=boss, data={"share_with_model": "true"}, files={"file": ("shared.txt", b"manual")})
    client.post(base, headers=boss, files={"file": ("own.txt", b"label")})
    client.delete(f"/api/items/{a['id']}", headers=boss)
    docs = client.get(f"/api/items/{b['id']}", headers=boss).json()["documents"]
    assert [d["title"] for d in docs] == ["shared"]
    assert client.get(f"/api/documents/{docs[0]['id']}/file", headers=boss).content == b"manual"


def test_saving_an_item_cant_undo_stock_used_meanwhile(client, boss):
    i = _item(client, boss, quantity=100, unit="m")
    _act(client, boss, i, action="allocate", ticket_id=_ticket(client, boss)["id"], quantity=20)
    r = client.put(f"/api/items/{i['id']}", headers=boss,
                   json={"name": "renamed", "quantity": 100, "unit": "m", "quantity_was": 100})
    assert r.status_code == 409 and "80 m" in r.json()["message"]
    assert client.put(f"/api/items/{i['id']}", headers=boss,
                      json={"name": "renamed", "quantity": 80, "unit": "m", "quantity_was": 80}).status_code == 200


def test_deleting_a_ticket_frees_its_parts_and_absorbed_tickets(client, boss):
    site = client.post("/api/sites", headers=boss, json={"name": "S"}).json()["id"]
    main, child = _ticket(client, boss, site_id=site), _ticket(client, boss, site_id=site)
    client.post(f"/api/tickets/{main['id']}/absorb", headers=boss, json={"ticket_ids": [child["id"]]})
    roll = _item(client, boss, quantity=100, unit="m")
    spare = _act(client, boss, roll, action="allocate", ticket_id=main["id"], quantity=20)
    fitted = _act(client, boss, roll, action="install", ticket_id=main["id"], quantity=5)
    assert client.delete(f"/api/tickets/{main['id']}?confirm={main['number']}", headers=boss).status_code == 200
    assert client.get(f"/api/items/{spare['id']}", headers=boss).json()["status"] == "in_stock"
    assert client.get(f"/api/items/{fitted['id']}", headers=boss).json()["status"] == "installed"
    c = client.get(f"/api/tickets/{child['id']}", headers=boss).json()
    assert c["status"] == "open" and c["absorbed_into"] is None


def test_part_of_an_installed_stack_keeps_where_and_when(client, boss):
    site = client.post("/api/sites", headers=boss, json={"name": "S"}).json()["id"]
    i = _item(client, boss, quantity=10)
    _act(client, boss, i, action="install", site_id=site, install_location="DB1")
    part = _act(client, boss, i, action="status", status="faulty", quantity=2)
    assert part["install_location"] == "DB1" and part["installed_at"]


def test_a_bulk_change_is_all_or_nothing_per_ticket(client, boss):
    t = _ticket(client, boss)
    r = client.post("/api/tickets/bulk", headers=boss,
                    json={"ids": [t["id"]], "status": "done", "assignee_id": str(uuid.uuid4())}).json()
    assert r["changed"] == 0
    after = client.get(f"/api/tickets/{t['id']}", headers=boss).json()
    assert after["status"] == "open" and [e["action"] for e in after["history"]] == ["created"]


def test_a_status_change_sent_twice_adds_its_note_once(client, boss):
    t = _ticket(client, boss)
    for _ in range(2):
        assert client.patch(f"/api/tickets/{t['id']}", headers=boss, json={
            "status": "done", "note": "Replaced the breaker", "note_id": "6f1a1e0c-0000-4000-8000-000000000001"
        }).status_code == 200
    assert len(client.get(f"/api/tickets/{t['id']}", headers=boss).json()["notes_list"]) == 1


def test_removing_a_status_takes_it_out_of_the_workflow(client, boss):
    st = client.get("/api/settings/tickets", headers=boss).json()["statuses"]
    assert client.put("/api/settings/workflow", headers=boss, json={
        "statuses": {"open": {"next": ["waiting"]}}, "admins_bypass": False}).status_code == 200
    assert client.put("/api/settings/tickets", headers=boss,
                      json={"statuses": [x for x in st if x["key"] != "waiting"]}).status_code == 200
    r = client.patch(f"/api/tickets/{_ticket(client, boss)['id']}", headers=boss, json={"status": "in_progress"})
    assert r.status_code == 200, r.text


def test_the_31st_comes_back_after_february():
    from wiretrack.api.templates import advance
    d, out = date(2027, 1, 31), []
    for _ in range(3):
        d = advance(d, 1, "month", 31)
        out.append(d.isoformat())
    assert out == ["2027-02-28", "2027-03-31", "2027-04-30"]


def test_only_one_timer_runs(client, boss):
    a = client.post("/api/time/timer/start", headers=boss, json={"note": "a"}).json()
    b = client.post("/api/time/timer/start", headers=boss, json={"note": "b"}).json()
    client.put(f"/api/time/{a['id']}", headers=boss, json={"started_at": a["started_at"], "note": "a"})
    running = [e["id"] for e in client.get("/api/time", headers=boss).json() if e["running"]]
    assert running == [a["id"]] and b["id"] != a["id"]


@pytest.mark.parametrize("url", ["/api/tickets?limit=-1", "/api/tickets?offset=-1", "/api/items?offset=-1",
                                 "/api/inbox?limit=-1", "/api/audit?limit=-1"])
def test_negative_pages_are_refused(client, boss, url):
    assert client.get(url, headers=boss).status_code == 422


def test_any_file_name_can_be_downloaded(client, boss):
    i = _item(client, boss)
    d = client.post(f"/api/items/{i['id']}/documents", headers=boss,
                    files={"file": ("Łódź схема (2).pdf", b"hello")}).json()
    r = client.get(f"/api/documents/{d['id']}/file", headers=boss)
    assert r.status_code == 200 and "filename*=UTF-8''%C5%81" in r.headers["content-disposition"]
    t = _ticket(client, boss, title="Schéma Łódź")
    assert client.get(f"/api/tickets/{t['id']}/report.pdf", headers=boss).status_code == 200


def test_repeats_inside_repeats_stay_a_sensible_size():
    from wiretrack import checklist
    block = {"id": "s", "type": "step", "input": "check", "label": "x"}
    for n in range(8):
        block = {"id": f"r{n}", "type": "repeat", "times": {"value": 50}, "blocks": [block]}
    r = checklist.evaluate({"blocks": [block]}, {}, {})
    assert len(r["rows"]) == checklist.MAX_ROWS and not r["complete"]


def test_reading_a_scan_doesnt_hold_up_other_pdfs(monkeypatch):
    from fpdf import FPDF

    from wiretrack import pdfwords
    pdf = FPDF()
    pdf.add_page()
    reading, finish = threading.Event(), threading.Event()
    monkeypatch.setattr(pdfwords, "ocr_available", lambda: True)
    monkeypatch.setattr(pdfwords, "_ocr", lambda image: reading.set() or finish.wait(10) and [])
    data = bytes(pdf.output())
    scan = threading.Thread(target=pdfwords.extract, args=(data,))
    scan.start()
    try:
        assert reading.wait(10)
        start = time.monotonic()
        pdfwords.extract(data, ocr=False)
        assert time.monotonic() - start < 5
    finally:
        finish.set()
        scan.join()


def test_an_automount_without_its_nas_isnt_connected(monkeypatch):
    from pathlib import Path

    from wiretrack.api import media
    trap = "40 30 0:35 / /mnt/wiretrack/media rw - autofs systemd-1 rw\n"
    nas = "41 40 0:36 / /mnt/wiretrack/media rw - cifs //nas/share rw\n"
    monkeypatch.setattr(Path, "read_text", lambda self: trap)
    assert not media.is_mounted("/mnt/wiretrack/media")
    monkeypatch.setattr(Path, "read_text", lambda self: trap + nas)
    assert media.is_mounted("/mnt/wiretrack/media")
