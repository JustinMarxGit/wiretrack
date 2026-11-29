from tests.conftest import ADMIN_PASSWORD, bearer, login, make_user, role_id


def _uid(client, headers):
    return client.get("/api/me", headers=headers).json()["id"]


def _boss_id(client, boss):
    return _uid(client, boss)


def test_technician_cannot_reach_user_control(client, boss):
    tech = make_user(client, boss, "sam")
    for method, url in [("get", "/api/users"), ("get", "/api/roles"), ("get", "/api/audit"),
                        ("get", "/api/sso/providers"), ("get", "/api/settings/sign-in")]:
        assert getattr(client, method)(url, headers=tech).status_code == 403, url


def test_global_admin_is_untouchable(client, boss):
    gid = _boss_id(client, boss)
    assert client.patch(f"/api/users/{gid}", headers=boss, json={"disabled": True}).status_code == 403
    assert client.delete(f"/api/users/{gid}", headers=boss).status_code == 403
    viewer = role_id(client, boss, "Viewer")
    assert client.patch(f"/api/users/{gid}", headers=boss, json={"role_id": viewer}).status_code == 403


def _manager_role(client, boss, perms=("users.manage", "tickets.view")):
    r = client.post("/api/roles", headers=boss, json={"name": "Office", "permissions": list(perms)})
    assert r.status_code == 201, r.text
    return r.json()["id"]


def test_no_privilege_escalation(client, boss):
    _manager_role(client, boss)
    office = make_user(client, boss, "olivia", role="Office")
    admin_role = role_id(client, boss, "Admin")
    tech_role = role_id(client, boss, "Technician")
    # Can't hand out a role stronger than their own
    r = client.post("/api/users", headers=office, json={"username": "mallory", "role_id": admin_role})
    assert r.status_code == 403
    r = client.post("/api/users", headers=office, json={"username": "mallory", "role_id": tech_role})
    assert r.status_code == 403  # Technician holds permissions Office doesn't
    viewer_like = client.post("/api/roles", headers=boss, json={"name": "Peek", "permissions": ["tickets.view"]})
    r = client.post("/api/users", headers=office, json={"username": "pete", "role_id": viewer_like.json()["id"]})
    assert r.status_code == 201
    # Can't touch the global admin or someone stronger
    assert client.post(f"/api/users/{_boss_id(client, boss)}/reset-password", headers=office).status_code == 403
    tech = make_user(client, boss, "sam")
    assert client.patch(f"/api/users/{_uid(client, tech)}", headers=office, json={"disabled": True}).status_code == 403
    # Can't change their own role, even to a weaker one
    assert client.patch(f"/api/users/{_uid(client, office)}", headers=office,
                        json={"role_id": viewer_like.json()["id"]}).status_code == 403


def test_role_rules(client, boss):
    assert client.post("/api/roles", headers=boss, json={"name": "X", "permissions": ["made.up"]}).status_code == 400
    admin_role = role_id(client, boss, "Admin")
    r = client.put(f"/api/roles/{admin_role}", headers=boss, json={"name": "Admin", "permissions": ["tickets.view"]})
    assert r.status_code == 400
    assert client.delete(f"/api/roles/{admin_role}", headers=boss).status_code == 403
    rid = _manager_role(client, boss)
    make_user(client, boss, "olivia", role="Office")
    assert client.delete(f"/api/roles/{rid}", headers=boss).status_code == 409  # still in use


def test_role_changes_apply_on_the_next_request(client, boss):
    rid = _manager_role(client, boss)
    office = make_user(client, boss, "olivia", role="Office")
    assert client.get("/api/users", headers=office).status_code == 200
    client.put(f"/api/roles/{rid}", headers=boss, json={"name": "Office", "permissions": ["tickets.view"]})
    assert client.get("/api/users", headers=office).status_code == 403


def test_reset_password_signs_the_user_out(client, boss):
    sam = make_user(client, boss, "sam")
    temp = client.post(f"/api/users/{_uid(client, sam)}/reset-password", headers=boss).json()["temporary_password"]
    assert client.get("/api/me", headers=sam).status_code == 401
    assert login(client, "sam", temp)["restrictions"] == ["password_change"]


def test_require_2fa_role_forces_setup(client, boss):
    rid = role_id(client, boss, "Technician")
    client.put(f"/api/roles/{rid}", headers=boss, json={"name": "Technician", "permissions": ["tickets.view"],
                                                         "require_2fa": True})
    client.post("/api/users", headers=boss, json={"username": "sam", "role_id": rid, "password": "Temp-pass-123!"})
    t = login(client, "sam", "Temp-pass-123!")
    assert t["restrictions"] == ["password_change", "mfa_setup"]


def test_password_login_admin_only(client, admin):
    headers, _ = admin
    from tests.conftest import enable_2fa
    sam = None
    # Not allowed before the admin has 2FA and an SSO provider exists
    enable_2fa(client, headers)
    sam = make_user(client, headers, "sam")
    r = client.patch("/api/settings/sign-in", headers=headers, json={"local_login": "admin_only"})
    assert r.status_code == 400 and "single sign-on" in r.json()["message"]
    client.post("/api/sso/providers", headers=headers, json={
        "name": "NetBird", "preset": "netbird", "issuer": "https://idp.example.com", "client_id": "wt"})
    r = client.patch("/api/settings/sign-in", headers=headers, json={"local_login": "admin_only"})
    assert r.status_code == 200
    # Sam's password session ended and his password no longer works
    assert client.get("/api/me", headers=sam).status_code == 401
    r = client.post("/api/auth/login", json={"username": "sam", "password": "Sparky-Wires-42"})
    assert r.status_code == 403 and r.json()["error"] == "password_login_off"
    assert client.get("/api/auth/options").json()["password"] is False
    # The global admin still gets in (with 2FA) — but only from allowed networks once set
    assert client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD}).json()["mfa_required"]
    client.patch("/api/settings/sign-in", headers=headers, json={"admin_networks": ["10.99.0.0/16"]})
    r = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD})
    assert r.status_code == 403


def test_console_can_restore_password_login(client, admin):
    from wiretrack import cli, db, settings
    cli.main(["password-login", "off"])
    with db.session() as s:
        assert settings.get(s, "sign_in")["local_login"] == "admin_only"
    cli.main(["password-login", "on"])
    with db.session() as s:
        assert settings.get(s, "sign_in")["local_login"] == "enabled"


def test_console_reset_admin(client, admin, monkeypatch):
    from wiretrack import cli
    headers, _ = admin
    monkeypatch.setenv("WIRETRACK_ADMIN_PASSWORD", "Brand-new-secret-77")
    assert cli.main(["reset-admin", "--clear-2fa"]) == 0
    assert client.get("/api/me", headers=headers).status_code == 401
    assert "access_token" in login(client, "boss", "Brand-new-secret-77")


def test_admin_actions_are_audited(client, boss):
    make_user(client, boss, "sam")
    actions = {r["action"] for r in client.get("/api/audit", headers=boss).json()}
    assert {"user_created", "login", "password_changed", "2fa_enabled", "global_admin_created"} <= actions


def test_users_cannot_see_other_peoples_devices(client, boss):
    sam = make_user(client, boss, "sam")
    boss_device = client.get("/api/me", headers=boss).json()["device_id"]
    assert client.delete(f"/api/me/devices/{boss_device}", headers=sam).status_code == 404
    assert client.get("/api/me", headers=boss).status_code == 200
    assert bearer  # imported helper used elsewhere
