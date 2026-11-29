from tests.conftest import make_user

INVERTER = {"name": "Inverter commissioning", "blocks": [
    {"type": "heading", "id": "h", "label": "Safety"},
    {"type": "step", "id": "iso", "label": "AC and DC isolated", "input": "check", "required": True},
    {"type": "step", "id": "strings", "label": "How many strings?", "input": "number", "min": 1, "max": 4, "required": True},
    {"type": "repeat", "id": "s", "label": "String", "times": {"step": "strings"}, "blocks": [
        {"type": "step", "id": "voc", "label": "Voc (V)", "input": "number", "required": True}]},
    {"type": "if", "id": "ph", "branches": [
        {"when": {"op": "eq", "left": {"field": "phase"}, "right": {"value": "Three"}}, "blocks": [
            {"type": "step", "id": "rot", "label": "Phase rotation correct", "input": "check", "required": True}]}
    ], "else": [{"type": "step", "id": "single", "label": "Single-phase breaker 40A", "input": "check"}]},
]}


def _template(client, h, body=INVERTER):
    r = client.post("/api/checklist-templates", headers=h, json=body)
    assert r.status_code == 201, r.text
    return r.json()


def test_bad_templates_are_refused(client, boss):
    r = client.post("/api/checklist-templates", headers=boss, json={"name": "x", "blocks": [
        {"type": "step", "id": "a", "label": "A", "input": "check", "show_if": {"op": "answered", "left": {"step": "b"}}},
        {"type": "step", "id": "b", "label": "B", "input": "check"}]})
    assert r.status_code == 400 and r.json()["problems"][0]["code"] == "forward_reference"
    check = client.post("/api/checklist-templates/check", headers=boss, json={"name": "x", "blocks": []}).json()
    assert check["problems"][0]["code"] == "empty"


def test_category_starts_checklists_on_new_items(client, boss):
    t = _template(client, boss)
    cat = client.post("/api/categories", headers=boss, json={"name": "Inverters", "checklists": [t["id"]],
                                                             "fields": [{"label": "Phase", "type": "choice",
                                                                         "options": ["Single", "Three"]}]}).json()
    item = client.post("/api/items", headers=boss, json={"name": "Sunsynk", "category_id": cat["id"],
                                                         "fields": {"phase": "Three"}}).json()
    detail = client.get(f"/api/items/{item['id']}", headers=boss).json()
    assert [c["name"] for c in detail["checklists"]] == ["Inverter commissioning"]
    assert detail["checklists"][0]["status"] == "open"


def test_filling_in_a_checklist(client, boss):
    t = _template(client, boss)
    item = client.post("/api/items", headers=boss, json={"name": "Inverter", "fields": {"phase": "Three"}}).json()
    run = client.post(f"/api/items/{item['id']}/checklists", headers=boss, json={"template_id": t["id"]}).json()
    keys = [r["key"] for r in run["rows"] if r["kind"] == "step"]
    assert keys == ["iso", "strings", "rot"]  # three-phase: rotation, no single-phase step

    def ans(key, value, status=200):
        r = client.post(f"/api/checklists/{run['id']}/answer", headers=boss, json={"key": key, "value": value})
        assert r.status_code == status, r.text
        return r.json()

    ans("strings", 9, 400)  # above the step's max of 4
    out = ans("strings", 2)
    assert [r["key"] for r in out["rows"] if r["kind"] == "step"] == ["iso", "strings", "voc@1", "voc@2", "rot"]
    assert [r["label"] for r in out["rows"] if r["kind"] == "round"] == ["String 1", "String 2"]
    ans("voc@3", 400, 400)  # not showing
    for key, value in [("iso", True), ("voc@1", 410), ("voc@2", 415)]:
        out = ans(key, value)
    assert out["status"] == "open" and out["answered"] == 4
    out = ans("rot", True)
    assert out["status"] == "done" and out["completed_at"] and out["answers"]["rot"]["by"] == "boss"
    # Un-ticking opens it again
    assert ans("rot", None)["status"] == "open"
    filtered = client.get("/api/items", headers=boss, params={"open_checklist": True}).json()
    assert [i["id"] for i in filtered] == [item["id"]]


def test_all_optional_checklist_needs_every_step(client, boss):
    t = _template(client, boss, {"name": "Tidy up", "blocks": [
        {"type": "step", "id": "a", "label": "Swept", "input": "check"},
        {"type": "step", "id": "b", "label": "Bins out", "input": "check"}]})
    item = client.post("/api/items", headers=boss, json={"name": "Board"}).json()
    run = client.post(f"/api/items/{item['id']}/checklists", headers=boss, json={"template_id": t["id"]}).json()
    url = f"/api/checklists/{run['id']}/answer"
    assert client.post(url, headers=boss, json={"key": "a", "value": True}).json()["status"] == "open"
    assert client.post(url, headers=boss, json={"key": "b", "value": True}).json()["status"] == "done"


def test_started_checklists_keep_their_copy(client, boss):
    t = _template(client, boss)
    item = client.post("/api/items", headers=boss, json={"name": "Inverter"}).json()
    run = client.post(f"/api/items/{item['id']}/checklists", headers=boss, json={"template_id": t["id"]}).json()
    changed = {**INVERTER, "blocks": [{"type": "step", "id": "new", "label": "New", "input": "check"}]}
    t2 = client.put(f"/api/checklist-templates/{t['id']}", headers=boss, json=changed).json()
    assert t2["version"] == 2
    again = client.get(f"/api/checklists/{run['id']}", headers=boss).json()
    assert again["template_version"] == 1 and "iso" in [r["key"] for r in again["rows"]]


def test_checklist_permissions(client, boss):
    t = _template(client, boss)
    viewer = make_user(client, boss, "val", role="Viewer")
    assert client.get("/api/checklist-templates", headers=viewer).status_code == 200
    assert client.post("/api/checklist-templates", headers=viewer, json=INVERTER).status_code == 403
    item = client.post("/api/items", headers=boss, json={"name": "x"}).json()
    run = client.post(f"/api/items/{item['id']}/checklists", headers=boss, json={"template_id": t["id"]}).json()
    assert client.post(f"/api/checklists/{run['id']}/answer", headers=viewer,
                       json={"key": "iso", "value": True}).status_code == 403


def test_device_logins_are_secret(client, boss):
    from wiretrack import db
    from wiretrack.models import ItemCredential
    item = client.post("/api/items", headers=boss, json={"name": "Router", "serial": "R-1"}).json()
    r = client.post(f"/api/items/{item['id']}/logins", headers=boss, json={
        "label": "Admin web page", "username": "admin", "secret": "Hunter2!", "address": "http://192.168.1.1"})
    login = r.json()
    assert r.status_code == 201 and "secret" not in login and login["has_secret"]
    with db.session() as s:
        stored = s.get(ItemCredential, login["id"]).secret
        assert stored.startswith("enc:v1:") and "Hunter2" not in stored
    # Not in lists or the item page, only when asked for (and that's audited)
    assert "Hunter2" not in client.get("/api/items", headers=boss).text
    detail = client.get(f"/api/items/{item['id']}", headers=boss).json()
    assert detail["logins"][0]["label"] == "Admin web page" and "secret" not in detail["logins"][0]
    shown = client.post(f"/api/logins/{login['id']}/reveal", headers=boss).json()
    assert shown["secret"] == "Hunter2!"
    assert any(a["action"] == "device_login_shown" for a in client.get("/api/audit", headers=boss).json())
    # Editing without a new secret keeps the old one
    client.put(f"/api/logins/{login['id']}", headers=boss, json={"label": "Admin", "username": "root"})
    assert client.post(f"/api/logins/{login['id']}/reveal", headers=boss).json()["secret"] == "Hunter2!"
    # Viewers can't see them at all
    viewer = make_user(client, boss, "val", role="Viewer")
    assert client.get(f"/api/items/{item['id']}/logins", headers=viewer).status_code == 403
    assert client.post(f"/api/logins/{login['id']}/reveal", headers=viewer).status_code == 403
    assert "logins" not in client.get(f"/api/items/{item['id']}", headers=viewer).json()
    # Technicians can (the built-in role has the permission)
    tech = make_user(client, boss, "sam")
    assert client.post(f"/api/logins/{login['id']}/reveal", headers=tech).status_code == 200


def test_signature_steps(client, boss):
    t = _template(client, boss, {"name": "Handover", "blocks": [
        {"type": "step", "id": "sig", "label": "Customer signature", "input": "signature", "required": True}]})
    item = client.post("/api/items", headers=boss, json={"name": "Board"}).json()
    run = client.post(f"/api/items/{item['id']}/checklists", headers=boss, json={"template_id": t["id"]}).json()
    out = client.post(f"/api/checklists/{run['id']}/answer", headers=boss,
                      json={"key": "sig", "value": "Signed by Mrs Smith · 2026-11-29 15:40"}).json()
    assert out["status"] == "done" and out["answers"]["sig"]["value"].startswith("Signed by Mrs Smith")
