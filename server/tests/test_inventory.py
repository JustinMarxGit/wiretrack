import io

from PIL import Image

from tests.conftest import make_user


def _item(client, h, **kw):
    body = {"name": "6mm² twin & earth", "quantity": 100, "unit": "m", **kw}
    r = client.post("/api/items", headers=h, json=body)
    assert r.status_code == 201, r.text
    return r.json()


def _ticket(client, h, **kw):
    return client.post("/api/tickets", headers=h, json={"title": "Install inverter", **kw}).json()


def test_categories_with_fields_and_nesting(client, boss):
    solar = client.post("/api/categories", headers=boss, json={"name": "Solar"}).json()
    inv = client.post("/api/categories", headers=boss, json={
        "name": "Inverters", "parent_id": solar["id"],
        "fields": [{"label": "Power (kW)", "type": "number"}, {"label": "Phase", "type": "choice",
                                                               "options": ["Single", "Three"]}]}).json()
    assert [f["key"] for f in inv["fields"]] == ["power__kw", "phase"]
    assert client.post("/api/categories", headers=boss, json={"name": "X", "fields": [
        {"label": "Colour", "type": "choice"}]}).status_code == 400
    # A category can't end up inside itself
    assert client.put(f"/api/categories/{solar['id']}", headers=boss,
                      json={"name": "Solar", "parent_id": inv["id"]}).status_code == 400
    # Filtering by Solar finds items in Inverters too
    _item(client, boss, name="Sunsynk 8kW", quantity=1, unit="pcs", category_id=inv["id"], fields={"power__kw": 8})
    found = client.get("/api/items", headers=boss, params={"category_id": solar["id"]}).json()
    assert [i["name"] for i in found] == ["Sunsynk 8kW"] and found[0]["fields"] == {"power__kw": 8}


def test_serials_are_optional_but_unique_and_single(client, boss):
    _item(client, boss, name="Inverter", quantity=1, unit="pcs", serial="SN-1001")
    r = client.post("/api/items", headers=boss, json={"name": "Other", "serial": "sn-1001"})
    assert r.status_code == 409 and r.json()["error"] == "serial_taken"
    assert client.post("/api/items", headers=boss, json={"name": "Two", "serial": "SN-2", "quantity": 2}
                       ).status_code == 400
    _item(client, boss, name="No serial")  # fine without one
    assert len(client.get("/api/items", headers=boss, params={"has_serial": True}).json()) == 1


def test_allocating_part_of_a_roll_splits_it(client, boss):
    van = client.post("/api/stock-places", headers=boss, json={"name": "Van 1", "kind": "vehicle"}).json()
    site = client.post("/api/sites", headers=boss, json={"name": "Smith House"}).json()
    roll = _item(client, boss, stock_place_id=van["id"])
    t = _ticket(client, boss, site_id=site["id"])
    r = client.post(f"/api/items/{roll['id']}/action", headers=boss,
                    json={"action": "allocate", "ticket_id": t["id"], "quantity": 20}).json()
    assert r["item"]["quantity"] == 20 and r["item"]["status"] == "allocated"
    assert r["item"]["ticket"]["number"] == t["number"] and r["item"]["site"]["name"] == "Smith House"
    assert r["rest"]["quantity"] == 80 and r["rest"]["stock_place"]["name"] == "Van 1"
    part = r["item"]
    # Installed where, exactly
    r = client.post(f"/api/items/{part['id']}/action", headers=boss,
                    json={"action": "install", "install_location": "DB2, circuit 14"}).json()
    assert r["item"]["status"] == "installed" and r["item"]["install_location"] == "DB2, circuit 14"
    assert r["item"]["installed_at"] and r["rest"] is None
    # The ticket lists its parts; the inventory can be searched by ticket number and site
    assert [p["quantity"] for p in client.get(f"/api/tickets/{t['id']}/parts", headers=boss).json()] == [20]
    assert len(client.get("/api/items", headers=boss, params={"ticket": t["number"]}).json()) == 1
    assert len(client.get("/api/items", headers=boss, params={"site_id": site["id"], "status": "installed"}
                          ).json()) == 1
    history = client.get(f"/api/items/{part['id']}", headers=boss).json()["history"]
    assert [h["action"] for h in history] == ["installed", "allocated", "split_from"]


def test_cant_take_more_than_there_is(client, boss):
    roll = _item(client, boss, quantity=10)
    t = _ticket(client, boss)
    r = client.post(f"/api/items/{roll['id']}/action", headers=boss,
                    json={"action": "allocate", "ticket_id": t["id"], "quantity": 11})
    assert r.status_code == 400


def test_serial_devices_dont_split(client, boss):
    dev = _item(client, boss, name="Router", quantity=1, unit="pcs", serial="R-1")
    t = _ticket(client, boss)
    r = client.post(f"/api/items/{dev['id']}/action", headers=boss,
                    json={"action": "allocate", "ticket_id": t["id"]}).json()
    assert r["item"]["id"] == dev["id"] and r["rest"] is None


def test_moving_back_to_stock_and_marking_faulty(client, boss):
    store = client.post("/api/stock-places", headers=boss, json={"name": "Warehouse"}).json()
    dev = _item(client, boss, name="Breaker", quantity=5, unit="pcs")
    r = client.post(f"/api/items/{dev['id']}/action", headers=boss,
                    json={"action": "status", "status": "faulty", "quantity": 1, "note": "Burnt contact"}).json()
    assert r["item"]["status"] == "faulty" and r["rest"]["quantity"] == 4
    r = client.post(f"/api/items/{r['item']['id']}/action", headers=boss,
                    json={"action": "move", "stock_place_id": store["id"]}).json()
    assert r["item"]["status"] == "in_stock" and r["item"]["stock_place"]["name"] == "Warehouse"


def test_low_stock(client, boss):
    _item(client, boss, name="Lugs", quantity=3, unit="pcs", low_stock=5)
    _item(client, boss, name="Glands", quantity=50, unit="pcs", low_stock=5)
    low = client.get("/api/items", headers=boss, params={"low": True}).json()
    assert [i["name"] for i in low] == ["Lugs"] and low[0]["is_low"]


def test_search_and_meta(client, boss):
    _item(client, boss, name="Surge arrestor", manufacturer="Hager", part_number="SPN215", tags=["DB", "solar"])
    assert len(client.get("/api/items", headers=boss, params={"q": "spn215"}).json()) == 1
    assert len(client.get("/api/items", headers=boss, params={"tag": "solar"}).json()) == 1
    meta = client.get("/api/inventory/meta", headers=boss).json()
    assert "Hager" in meta["manufacturers"] and "m" in meta["units"] and "solar" in meta["tags"]


def test_configs_keep_every_version(client, boss):
    dev = _item(client, boss, name="Inverter", quantity=1, unit="pcs", serial="INV-9")
    client.post(f"/api/items/{dev['id']}/configs", headers=boss, json={"name": "Settings", "body": "grid=on"})
    client.post(f"/api/items/{dev['id']}/configs", headers=boss,
                json={"name": "Settings", "body": "grid=off", "note": "island mode"})
    r = client.post(f"/api/items/{dev['id']}/configs/file", headers=boss, data={"name": "Backup"},
                    files={"file": ("../../etc/passwd backup.cfg", b"\x00binary", "application/octet-stream")})
    assert r.status_code == 201 and r.json()["filename"] == "passwd backup.cfg"
    item = client.get(f"/api/items/{dev['id']}", headers=boss).json()
    settings = next(c for c in item["configs"] if c["name"] == "Settings")
    assert settings["version"] == 2 and settings["body"] == "grid=off" and settings["versions"] == 2
    versions = client.get(f"/api/items/{dev['id']}/configs/Settings", headers=boss).json()
    assert [v["body"] for v in versions] == ["grid=off", "grid=on"]
    d = client.get(f"/api/configs/{r.json()['id']}/download", headers=boss)
    assert d.content == b"\x00binary" and "attachment" in d.headers["content-disposition"]


def test_permissions(client, boss):
    dev = _item(client, boss, name="Meter")
    viewer = make_user(client, boss, "val", role="Viewer")
    assert client.get("/api/items", headers=viewer).status_code == 200
    assert client.post("/api/items", headers=viewer, json={"name": "x"}).status_code == 403
    assert client.post(f"/api/items/{dev['id']}/configs", headers=viewer, json={"name": "a", "body": "b"}
                       ).status_code == 403
    assert "configs" not in client.get(f"/api/items/{dev['id']}", headers=viewer).json()
    tech = make_user(client, boss, "sam")  # Technician: edit but no delete
    assert client.delete(f"/api/items/{dev['id']}", headers=tech).status_code == 403
    assert client.delete(f"/api/items/{dev['id']}", headers=boss).status_code == 200


def test_item_photos(client, boss):
    dev = _item(client, boss, name="Inverter", quantity=1, unit="pcs")
    buf = io.BytesIO()
    Image.new("RGB", (800, 600), (10, 20, 30)).save(buf, "JPEG")
    m = client.post(f"/api/items/{dev['id']}/media", headers=boss,
                    files={"file": ("label.jpg", buf.getvalue(), "image/jpeg")}).json()
    assert m["kind"] == "photo"
    assert client.get(f"/api/media/{m['id']}/thumb", headers=boss).status_code == 200
    assert client.get(f"/api/items/{dev['id']}", headers=boss).json()["media_list"][0]["id"] == m["id"]


def test_deleting_a_category_keeps_its_items(client, boss):
    parent = client.post("/api/categories", headers=boss, json={"name": "Electrical"}).json()
    child = client.post("/api/categories", headers=boss, json={"name": "Cable", "parent_id": parent["id"]}).json()
    item = _item(client, boss, category_id=child["id"])
    client.delete(f"/api/categories/{child['id']}", headers=boss)
    assert client.get(f"/api/items/{item['id']}", headers=boss).json()["category"]["name"] == "Electrical"


def test_filter_by_several_categories(client, boss):
    elec = client.post("/api/categories", headers=boss, json={"name": "Electrical"}).json()
    cable = client.post("/api/categories", headers=boss, json={"name": "Cable", "parent_id": elec["id"]}).json()
    solar = client.post("/api/categories", headers=boss, json={"name": "Solar"}).json()
    tools = client.post("/api/categories", headers=boss, json={"name": "Tools"}).json()
    _item(client, boss, name="Breaker", category_id=elec["id"])
    _item(client, boss, name="6mm cable", category_id=cable["id"])
    _item(client, boss, name="Panel", category_id=solar["id"])
    _item(client, boss, name="Drill", category_id=tools["id"])
    _item(client, boss, name="Loose bits")

    def names(cats):
        r = client.get("/api/items", headers=boss, params={"category_id": cats, "sort": "name"})
        assert r.status_code == 200, r.text
        return [i["name"] for i in r.json()]

    assert names(elec["id"]) == ["6mm cable", "Breaker"]  # a parent includes its subcategories
    assert names(f"{cable['id']},{solar['id']}") == ["6mm cable", "Panel"]
    assert names("none") == ["Loose bits"]
    assert names(f"{tools['id']},none") == ["Drill", "Loose bits"]
    assert client.get("/api/items", headers=boss, params={"category_id": "nope"}).status_code == 422


def test_documents_and_sharing_by_model(client, boss):
    a = _item(client, boss, name="Inverter A", quantity=1, unit="pcs", manufacturer="Sunsynk", model="SUN-8K")
    b = _item(client, boss, name="Inverter B", quantity=1, unit="pcs", manufacturer="sunsynk", model="sun-8k")
    other = _item(client, boss, name="Other", quantity=1, unit="pcs", manufacturer="Deye", model="SUN-8K")
    pdf = b"%PDF-1.7\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF"
    r = client.post(f"/api/items/{a['id']}/documents", headers=boss, data={"title": "Installer manual",
                    "share_with_model": "true"}, files={"file": ("manual.pdf", pdf, "application/pdf")})
    assert r.status_code == 201 and r.json()["content_type"] == "application/pdf" and r.json()["shared"]
    client.post(f"/api/items/{a['id']}/documents", headers=boss, data={"title": "CoC"},
                files={"file": ("coc.docx", b"PK\x03\x04docx", "application/octet-stream")})
    docs_b = client.get(f"/api/items/{b['id']}", headers=boss).json()["documents"]
    assert [d["title"] for d in docs_b] == ["Installer manual"] and docs_b[0]["from_other_item"]
    assert client.get(f"/api/items/{other['id']}", headers=boss).json()["documents"] == []
    f = client.get(f"/api/documents/{r.json()['id']}/file", headers=boss)
    assert f.content == pdf and f.headers["content-type"] == "application/pdf"
    assert f.headers["content-disposition"].startswith("inline") and "sandbox" in f.headers["content-security-policy"]
    word = next(d for d in client.get(f"/api/items/{a['id']}", headers=boss).json()["documents"] if d["title"] == "CoC")
    w = client.get(f"/api/documents/{word['id']}/file", headers=boss)
    assert w.headers["content-disposition"].startswith("attachment")
    assert w.headers["content-type"] == "application/octet-stream"
    # Sharing needs a manufacturer and model
    plain = _item(client, boss, name="Plain")
    assert client.post(f"/api/items/{plain['id']}/documents", headers=boss, data={"share_with_model": "true"},
                       files={"file": ("x.pdf", pdf, "application/pdf")}).status_code == 400


def test_lists_show_each_items_photo(client, boss):
    dev = _item(client, boss, name="Breaker 20A", quantity=10, unit="pcs")
    plain = _item(client, boss, name="No photo")
    buf = io.BytesIO()
    Image.new("RGB", (640, 480), (200, 10, 10)).save(buf, "JPEG")
    m = client.post(f"/api/items/{dev['id']}/media", headers=boss,
                    files={"file": ("breaker.jpg", buf.getvalue(), "image/jpeg")}).json()
    found = {i["name"]: i["photo"] for i in client.get("/api/items", headers=boss, params={"q": "breaker"}).json()}
    assert found == {"Breaker 20A": m["id"]}
    assert next(i for i in client.get("/api/items", headers=boss).json() if i["id"] == plain["id"])["photo"] is None


def test_split_pieces_show_the_rolls_photo(client, boss):
    roll = _item(client, boss)
    buf = io.BytesIO()
    Image.new("RGB", (100, 100), (0, 0, 0)).save(buf, "JPEG")
    m = client.post(f"/api/items/{roll['id']}/media", headers=boss, files={"file": ("r.jpg", buf.getvalue(),
                                                                                    "image/jpeg")}).json()
    t = _ticket(client, boss)
    part = client.post(f"/api/items/{roll['id']}/action", headers=boss,
                       json={"action": "allocate", "ticket_id": t["id"], "quantity": 5}).json()["item"]
    assert part["photo"] == m["id"]
