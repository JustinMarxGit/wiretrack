import io
import time
from datetime import date, datetime, timedelta

import pytest

from tests.conftest import make_user
from tests.test_work import _site, _ticket


def _me(client, h):
    return client.get("/api/me", headers=h).json()["id"]


def _inbox(client, h, **params):
    return client.get("/api/inbox", headers=h, params=params).json()


def test_admins_define_statuses(client, boss):
    sam = make_user(client, boss, "sam")
    current = client.get("/api/settings/tickets", headers=boss).json()["statuses"]
    assert [x["key"] for x in current] == ["open", "in_progress", "waiting", "done", "closed"]
    t = _ticket(client, boss)
    client.patch(f"/api/tickets/{t['id']}", headers=boss, json={"status": "waiting"})
    new = [x for x in current if x["key"] != "waiting"] + [{"label": "Quoted", "closed": False, "color": "#1565c0"}]
    assert client.put("/api/settings/tickets", headers=sam, json={"statuses": new}).status_code == 403
    r = client.put("/api/settings/tickets", headers=boss, json={"statuses": new})
    assert r.status_code == 400 and r.json()["error"] == "status_in_use"
    r = client.put("/api/settings/tickets", headers=boss, json={"statuses": new, "replace": {"waiting": "quoted"}})
    assert r.status_code == 200, r.text
    assert r.json()["statuses"][-1] == {"key": "quoted", "label": "Quoted", "closed": False, "color": "#1565C0"}
    assert client.get(f"/api/tickets/{t['id']}", headers=boss).json()["status"] == "quoted"
    assert [x["key"] for x in client.get("/api/meta", headers=sam).json()["statuses"]][-1] == "quoted"
    only_open = [{"label": "Open", "key": "open"}, {"label": "Busy"}]
    assert client.put("/api/settings/tickets", headers=boss,
                      json={"statuses": only_open}).json()["error"] == "need_open_and_closed"
    # Renaming keeps the key, so tickets keep their status
    renamed = [dict(x, label="New") if x["key"] == "open" else x for x in r.json()["statuses"]]
    assert client.put("/api/settings/tickets", headers=boss, json={"statuses": renamed}).json()["statuses"][0] == {
        "key": "open", "label": "New", "closed": False, "color": "#E8A10F"}


def test_sending_tickets_to_each_other(client, boss):
    sam = make_user(client, boss, "sam")
    val = make_user(client, boss, "val", role="Viewer")
    sam_id = _me(client, sam)
    t = _ticket(client, boss)
    r = client.post(f"/api/tickets/{t['id']}/send", headers=boss, json={"user_id": sam_id, "message": "Can you go?"})
    assert r.status_code == 200 and r.json()["assignee"]["id"] == sam_id
    inbox = _inbox(client, sam)
    assert inbox[0]["kind"] == "sent" and inbox[0]["body"] == "Can you go?" and inbox[0]["ticket_number"] == t["number"]
    assert inbox[0]["title"].startswith("boss sent you")
    assert client.get("/api/inbox/count", headers=sam).json()["unread"] == 1
    history = client.get(f"/api/tickets/{t['id']}", headers=boss).json()["history"]
    assert [e["action"] for e in history] == ["created", "sent"] and history[1]["details"]["message"] == "Can you go?"
    mine = client.get("/api/tickets", headers=sam, params={"sent_to_me": True}).json()
    assert [x["id"] for x in mine] == [t["id"]]
    # And back again
    boss_id = _me(client, boss)
    client.post(f"/api/tickets/{t['id']}/send", headers=sam, json={"user_id": boss_id, "message": "Done, check it"})
    assert _inbox(client, boss)[0]["kind"] == "sent"
    assert client.post(f"/api/tickets/{t['id']}/send", headers=val, json={"user_id": sam_id}).status_code == 403
    client.post("/api/inbox/read", headers=sam, json={"all": True})
    assert client.get("/api/inbox/count", headers=sam).json()["unread"] == 0


def test_absorbing_tickets_at_one_site(client, boss):
    site, other = _site(client, boss), _site(client, boss, name="Jones Office")
    xyz = _ticket(client, boss, title="Board swap", site_id=site["id"])
    abc = _ticket(client, boss, title="Light flickers", site_id=site["id"])
    elsewhere = _ticket(client, boss, title="Gate motor", site_id=other["id"])
    client.post(f"/api/tickets/{abc['id']}/notes", headers=boss, json={"body": "Found loose neutral"})
    client.patch(f"/api/tickets/{abc['id']}", headers=boss, json={"status": "in_progress"})
    r = client.post(f"/api/tickets/{xyz['id']}/absorb", headers=boss, json={"ticket_ids": [elsewhere["id"]]})
    assert r.status_code == 400 and r.json()["error"] == "other_site"
    assert client.post(f"/api/tickets/{xyz['id']}/absorb", headers=boss,
                       json={"ticket_ids": [abc["id"]]}).status_code == 200
    a = client.get(f"/api/tickets/{abc['id']}", headers=boss).json()
    assert a["status"] == "closed" and a["closed_at"] and a["absorbed_into"]["number"] == xyz["number"]
    assert a["title"] == "Light flickers" and [n["body"] for n in a["notes_list"]] == ["Found loose neutral"]
    x = client.get(f"/api/tickets/{xyz['id']}", headers=boss).json()
    assert x["absorbed"] == [{"id": abc["id"], "number": abc["number"], "title": "Light flickers", "status": "closed"}]
    assert x["history"][-1]["action"] == "absorbed"
    # Separate again: abc gets its old status back
    s = client.post(f"/api/tickets/{abc['id']}/separate", headers=boss).json()
    assert s["status"] == "in_progress" and s["absorbed_into"] is None and s["closed_at"] is None
    assert client.get(f"/api/tickets/{xyz['id']}", headers=boss).json()["absorbed"] == []


def test_merging_into_a_new_ticket(client, boss):
    site = _site(client, boss)
    a = _ticket(client, boss, title="Plug dead", site_id=site["id"])
    b = _ticket(client, boss, title="Geyser", site_id=site["id"], priority="urgent")
    r = client.post("/api/tickets/merge", headers=boss, json={"ticket_ids": [a["id"], b["id"]]})
    assert r.status_code == 201, r.text
    new = client.get(f"/api/tickets/{r.json()['id']}", headers=boss).json()
    assert new["title"] == "Plug dead" and new["priority"] == "urgent" and new["site"]["id"] == site["id"]
    assert {x["number"] for x in new["absorbed"]} == {a["number"], b["number"]}
    assert client.post("/api/tickets/merge", headers=boss, json={"ticket_ids": [a["id"]]}).status_code == 422


def test_links_mentions_and_following(client, boss):
    sam = make_user(client, boss, "sam")
    pat = make_user(client, boss, "pat")
    t1, t2 = _ticket(client, boss, title="First"), _ticket(client, boss, title="Second")
    assert client.post(f"/api/tickets/{t2['id']}/links", headers=boss,
                       json={"to_id": t1["id"], "kind": "follow_up"}).status_code == 201
    assert client.post(f"/api/tickets/{t1['id']}/links", headers=boss, json={"to_id": t2["id"]}).status_code == 400
    links = client.get(f"/api/tickets/{t1['id']}", headers=boss).json()["links"]
    assert links[0]["kind"] == "followed_up_by" and links[0]["ticket"]["number"] == t2["number"]
    assert client.get(f"/api/tickets/{t2['id']}", headers=boss).json()["links"][0]["kind"] == "follow_up_of"
    assert client.delete(f"/api/ticket-links/{links[0]['id']}", headers=boss).status_code == 200

    client.post(f"/api/tickets/{t1['id']}/notes", headers=boss, json={"body": "@sam can you check the board?"})
    assert _inbox(client, sam)[0]["kind"] == "mention"
    assert _inbox(client, pat) == []
    # sam follows now (mentioned), so boss's next note tells sam; pat follows by hand
    client.post(f"/api/tickets/{t1['id']}/follow", headers=pat)
    client.post(f"/api/tickets/{t1['id']}/notes", headers=boss, json={"body": "Parts ordered"})
    assert [n["kind"] for n in _inbox(client, sam)] == ["note", "mention"]
    assert [n["kind"] for n in _inbox(client, pat)] == ["note"]
    client.patch(f"/api/tickets/{t1['id']}", headers=boss, json={"status": "done"})
    assert _inbox(client, pat)[0]["title"].endswith(": Done")
    client.delete(f"/api/tickets/{t1['id']}/follow", headers=pat)
    client.patch(f"/api/tickets/{t1['id']}", headers=boss, json={"status": "open"})
    assert len(_inbox(client, pat)) == 2
    assert [x["id"] for x in client.get("/api/tickets", headers=sam, params={"following": True}).json()] == [t1["id"]]


def test_bulk_changes(client, boss):
    sam = make_user(client, boss, "sam")
    ts = [_ticket(client, boss, title=f"T{i}") for i in range(3)]
    r = client.post("/api/tickets/bulk", headers=boss, json={
        "ids": [t["id"] for t in ts], "status": "in_progress", "priority": "high", "add_tags": ["solar"],
        "assignee_id": _me(client, sam), "message": "These are yours"})
    assert r.json()["changed"] == 3, r.text
    for t in ts:
        got = client.get(f"/api/tickets/{t['id']}", headers=boss).json()
        assert (got["status"], got["priority"], got["tags"], got["assignee"]["name"]) == (
            "in_progress", "high", ["solar"], "sam")
    assert len(_inbox(client, sam)) == 3
    assert client.get("/api/tickets/tags", headers=boss).json() == ["solar"]
    assert len(client.get("/api/tickets", headers=boss, params={"tag": "solar"}).json()) == 3


def test_due_dates_sorting_and_reminders(client, boss):
    from wiretrack import db
    from wiretrack.api.templates import run_due
    sam = make_user(client, boss, "sam")
    sam_id = _me(client, sam)
    today = date.today()
    late = _ticket(client, boss, title="Late", due_date=(today - timedelta(days=2)).isoformat(), assignee_id=sam_id)
    now_t = _ticket(client, boss, title="Today", due_date=today.isoformat(), due_time="16:30", assignee_id=sam_id)
    _ticket(client, boss, title="Later", due_date=(today + timedelta(days=20)).isoformat(), priority="urgent")
    assert client.get(f"/api/tickets/{late['id']}", headers=boss).json()["overdue"] is True
    assert [t["title"] for t in client.get("/api/tickets", headers=boss, params={"due": "overdue"}).json()] == ["Late"]
    assert [t["title"] for t in client.get("/api/tickets", headers=boss, params={"due": "today"}).json()] == ["Today"]
    assert [t["title"] for t in client.get("/api/tickets", headers=boss, params={"sort": "due"}).json()] == [
        "Late", "Today", "Later"]
    assert client.get("/api/tickets", headers=boss, params={"sort": "priority"}).json()[0]["title"] == "Later"
    assert client.get(f"/api/tickets/{now_t['id']}", headers=boss).json()["due_time"] == "16:30"
    morning = datetime.combine(today, datetime.min.time()).replace(hour=8)
    with db.session() as s:
        first = run_due(s, at=morning)
    with db.session() as s:
        again = run_due(s, at=morning)
    assert first["reminders"] == 2 and again["reminders"] == 0
    kinds = sorted(n["kind"] for n in _inbox(client, sam) if n["kind"] in ("due_today", "overdue"))
    assert kinds == ["due_today", "overdue"]


def test_templates_and_recurring(client, boss):
    from wiretrack import db
    from wiretrack.api.templates import advance, run_due
    sam = make_user(client, boss, "sam")
    tpl = client.post("/api/ticket-templates", headers=boss, json={"name": "COC", "title": "Issue COC",
                                                                   "priority": "high", "tags": ["coc"]})
    assert tpl.status_code == 201
    assert client.get("/api/ticket-templates", headers=sam).json()[0]["title"] == "Issue COC"
    site = _site(client, boss)
    today = date.today()
    r = client.post("/api/recurring", headers=boss, json={
        "name": "Yearly inspection", "title": "Inspect DB board", "site_id": site["id"], "every": 1, "unit": "year",
        "next_on": today.isoformat(), "assignee_id": _me(client, sam)})
    assert r.status_code == 201, r.text
    with db.session() as s:
        assert run_due(s)["recurring"] == 1
    with db.session() as s:
        assert run_due(s)["recurring"] == 0
    rule = client.get("/api/recurring", headers=boss).json()[0]
    assert rule["next_on"] == advance(today, 1, "year").isoformat()
    made = client.get(f"/api/tickets/{rule['last_ticket_id']}", headers=boss).json()
    assert made["title"] == "Inspect DB board" and made["site"]["id"] == site["id"]
    assert made["history"][0]["action"] == "recurring"
    assert _inbox(client, sam)[0]["kind"] == "recurring"
    assert client.post(f"/api/recurring/{rule['id']}/run-now", headers=boss).status_code == 201
    assert advance(date(2026, 1, 31), 1, "month") == date(2026, 2, 28)


def test_job_report(client, boss):
    site = _site(client, boss)
    t = _ticket(client, boss, title="Board swap – DB2", site_id=site["id"])
    client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "Replaced 20A breaker, tested ✓"})
    client.put("/api/settings/report", headers=boss, json={"company": "Sparky Electrical", "phone": "021 555 0100"})
    r = client.get(f"/api/tickets/{t['id']}/report.pdf", headers=boss)
    assert r.status_code == 200 and r.headers["content-type"] == "application/pdf"
    assert r.content.startswith(b"%PDF")


def test_notes_with_parts_show_the_part(client, boss):
    t = _ticket(client, boss)
    item = client.post("/api/items", headers=boss, json={"name": "Surfix cable 2.5mm", "quantity": 100, "unit": "m"}).json()
    r = client.post(f"/api/items/{item['id']}/action", headers=boss,
                    json={"action": "install", "ticket_id": t["id"], "quantity": 25, "install_location": "DB2",
                          "note": "Ran new circuit for the geyser"})
    assert r.status_code == 200, r.text
    notes = client.get(f"/api/tickets/{t['id']}", headers=boss).json()["notes_list"]
    assert notes[0]["body"] == "Ran new circuit for the geyser"
    part = notes[0]["part"]
    assert (part["name"], part["amount"], part["installed"], part["spot"]) == ("Surfix cable 2.5mm", "25 m", True, "DB2")
    # Without a note nothing is added
    client.post(f"/api/items/{item['id']}/action", headers=boss,
                json={"action": "allocate", "ticket_id": t["id"], "quantity": 5})
    assert len(client.get(f"/api/tickets/{t['id']}", headers=boss).json()["notes_list"]) == 1


def test_pdf_text_for_copying(client, boss):
    from fpdf import FPDF
    pdf = FPDF()
    for i in (1, 2):
        pdf.add_page()
        pdf.set_font("Helvetica", "", 12)
        pdf.cell(0, 10, f"Torque setting page {i}: 2.5 Nm")
    item = client.post("/api/items", headers=boss, json={"name": "Inverter"}).json()
    doc = client.post(f"/api/items/{item['id']}/documents", headers=boss, data={"title": "Manual"},
                      files={"file": ("m.pdf", bytes(pdf.output()), "application/pdf")}).json()
    pages = client.get(f"/api/documents/{doc['id']}/text", headers=boss).json()["pages"]
    assert pages == ["Torque setting page 1: 2.5 Nm", "Torque setting page 2: 2.5 Nm"]
    t = _ticket(client, boss, title="Board swap")
    text = client.get(f"/api/tickets/{t['id']}/report.txt", headers=boss).json()["pages"]
    assert "Board swap" in text[0]
    # Word positions for selecting text: worked out in the background after the upload
    from wiretrack import pdfwords
    for _ in range(100):
        words = client.get(f"/api/documents/{doc['id']}/words", headers=boss).json()
        if words["status"] != "working":
            break
        time.sleep(0.05)
    assert words["status"] == "ready" and pdfwords.page_text(words["pages"][1]) == "Torque setting page 2: 2.5 Nm"
    x0, y0, x1, y1, text, line = words["pages"][0]["words"][0]
    assert text == "Torque" and 0 < x0 < x1 < 1 and 0 < y0 < y1 < 0.2 and line == 0
    report_words = client.get(f"/api/tickets/{t['id']}/report.words", headers=boss).json()
    assert "Board" in [w[4] for w in report_words["pages"][0]["words"]]


def test_scanned_pages_are_read_with_ocr():
    import shutil
    import subprocess

    from PIL import Image, ImageDraw, ImageFont

    from wiretrack import pdfwords
    if not shutil.which("tesseract") or "eng" not in subprocess.run(["tesseract", "--list-langs"],
                                                                    capture_output=True, text=True).stdout:
        pytest.skip("Tesseract with English isn't installed")
    img = Image.new("RGB", (1240, 1754), "white")
    ImageDraw.Draw(img).text((100, 200), "Torque 2.5 Nm max", fill="black", font=ImageFont.load_default(48))
    buf = io.BytesIO()
    img.save(buf, "PDF", resolution=150)
    pages = pdfwords.extract(buf.getvalue())
    assert "Torque" in pdfwords.page_text(pages[0])


def test_job_card_edits(client, boss):
    from wiretrack.report import pdf_text
    site = _site(client, boss)
    t = _ticket(client, boss, title="DB board tripping", site_id=site["id"])
    keep = client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "Replced breaker 14"}).json()
    drop = client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "Customer was rude"}).json()
    card = client.get(f"/api/tickets/{t['id']}/jobcard", headers=boss).json()
    assert card["edited"] is False and len(card["notes"]) == 2
    assert card["filename"] == f"Job {t['number']} - DB board tripping.pdf"
    r = client.put(f"/api/tickets/{t['id']}/jobcard", headers=boss, json={
        "title": "Board repair", "summary": "Found and replaced a faulty breaker.", "recommendations": "Add surge arrester",
        "hidden_notes": [drop["id"]], "note_text": {keep["id"]: "Replaced breaker 14"}, "photos": [],
        "show": {"customer": False}})
    assert r.json()["edited"] is True and r.json()["card"]["show"]["customer"] is False
    pdf = client.get(f"/api/tickets/{t['id']}/report.pdf", headers=boss)
    assert f'filename="Job {t["number"]} - Board repair.pdf"' in pdf.headers["content-disposition"]
    text = " ".join(pdf_text(pdf.content))
    assert "Board repair" in text and "Found and replaced" in text and "Replaced breaker 14" in text
    assert "rude" not in text and "Replced" not in text and "surge arrester" in text
    back = client.delete(f"/api/tickets/{t['id']}/jobcard", headers=boss).json()
    assert back["edited"] is False and back["card"]["title"] == "DB board tripping"


def test_people_choose_what_they_are_told(client, boss):
    sam = make_user(client, boss, "sam")
    sam_id = _me(client, sam)
    r = client.get("/api/inbox/settings", headers=sam).json()
    assert r["settings"]["kinds"]["note"] == {"level": "phone", "scope": "following"}
    assert r["settings"]["follow"]["noted"] is True and r["settings"]["quiet"]["on"] is False
    assert {k["key"] for k in r["kinds"]} >= {"sent", "mention", "note", "status", "due_today"}

    bad = client.put("/api/inbox/settings", headers=sam, json={"quiet": {"on": True, "start": "25:00"}})
    assert bad.status_code == 422
    r = client.put("/api/inbox/settings", headers=sam, json={
        "kinds": {"note": {"level": "off"}, "status": {"level": "inbox"}, "made_up": {"level": "off"}},
        "follow": {"noted": False},
        "quiet": {"on": True, "start": "20:00", "end": "06:30", "days": [6, 7, 6], "mode": "hide"},
    })
    assert r.status_code == 200, r.text
    got = r.json()["settings"]
    assert got["kinds"]["note"]["level"] == "off" and "made_up" not in got["kinds"]
    assert got["quiet"]["days"] == [6, 7] and got["kinds"]["sent"]["level"] == "phone"

    t = _ticket(client, boss)
    client.post(f"/api/tickets/{t['id']}/send", headers=boss, json={"user_id": sam_id})
    assert [n["kind"] for n in _inbox(client, sam)] == ["sent"] and _inbox(client, sam)[0]["push"] is True
    client.post(f"/api/tickets/{t['id']}/notes", headers=boss, json={"body": "Breaker swapped"})
    client.patch(f"/api/tickets/{t['id']}", headers=boss, json={"status": "in_progress"})
    lines = _inbox(client, sam)
    # Notes are off; status changes are in the inbox but not sent to the phone
    assert [n["kind"] for n in lines] == ["status", "sent"] and lines[0]["push"] is False

    # Writing a note no longer makes sam follow a ticket
    other = _ticket(client, boss)
    client.post(f"/api/tickets/{other['id']}/notes", headers=sam, json={"body": "Had a look"})
    assert client.get(f"/api/tickets/{other['id']}", headers=sam).json()["following"] is False

    # Status changes only for tickets assigned to sam
    client.put("/api/inbox/settings", headers=sam, json={"kinds": {"status": {"level": "phone", "scope": "mine"}}})
    client.post(f"/api/tickets/{other['id']}/follow", headers=sam)
    client.patch(f"/api/tickets/{other['id']}", headers=boss, json={"status": "waiting"})
    client.patch(f"/api/tickets/{t['id']}", headers=boss, json={"status": "waiting"})
    statuses = [n for n in _inbox(client, sam) if n["kind"] == "status"]
    assert [n["ticket_id"] for n in statuses] == [t["id"], t["id"]] and statuses[0]["push"] is True
