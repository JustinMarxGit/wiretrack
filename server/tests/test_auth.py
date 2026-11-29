import time

import pyotp

from tests.conftest import ADMIN_PASSWORD, bearer, enable_2fa, login, make_user, role_id


def test_status_reports_setup(client):
    assert client.get("/api/status").json()["setup_complete"] is False
    r = client.get("/api/status")
    assert r.headers["x-wiretrack-version"]
    assert r.headers["cache-control"] == "no-store"


def test_login_and_me(client, admin):
    headers, tokens = admin
    me = client.get("/api/me", headers=headers).json()
    assert me["username"] == "boss" and me["is_global_admin"]
    # The Admin role requires 2FA, so nothing is allowed until it's set up
    assert tokens["restrictions"] == ["mfa_setup"] and me["permissions"] == []
    enable_2fa(client, headers)
    assert "users.manage" in client.get("/api/me", headers=headers).json()["permissions"]


def test_no_token_no_access(client, admin):
    assert client.get("/api/me").status_code == 401
    assert client.get("/api/me", headers={"Authorization": "Bearer nonsense"}).status_code == 401
    assert client.get("/api/users").status_code == 401


def test_wrong_password_and_unknown_user_look_the_same(client, admin):
    a = client.post("/api/auth/login", json={"username": "boss", "password": "nope-nope-nope"})
    b = client.post("/api/auth/login", json={"username": "ghost", "password": "nope-nope-nope"})
    assert a.status_code == b.status_code == 401
    assert a.json() == b.json()


def test_lockout_after_repeated_failures(client, admin):
    for _ in range(5):
        client.post("/api/auth/login", json={"username": "boss", "password": "wrong-password-x"})
    r = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD})
    assert r.status_code == 429 and r.json()["error"] == "locked"


def test_rate_limit_per_ip(client, admin):
    codes = [client.post("/api/auth/login", json={"username": f"x{i}", "password": "whatever-123"}).status_code
             for i in range(25)]
    assert 429 in codes


def test_new_user_must_change_password_first(client, boss):
    headers = boss
    r = client.post("/api/users", headers=headers, json={"username": "sam", "role_id": role_id(client, headers,
                                                                                           "Technician")})
    temp = r.json()["temporary_password"]
    t = login(client, "sam", temp)
    assert t["restrictions"] == ["password_change"]
    r = client.get("/api/me/devices", headers=bearer(t))
    assert r.status_code == 403 and r.json()["error"] == "restricted"
    assert client.post("/api/me/password", headers=bearer(t), json={"current": temp, "new": "short"}).status_code == 400
    r = client.post("/api/me/password", headers=bearer(t), json={"current": temp, "new": "Long-enough-pass-1"})
    assert r.json()["restrictions"] == []
    assert client.get("/api/me/devices", headers=bearer(t)).status_code == 200


def test_admin_sets_up_2fa_then_signs_in_with_it(client, admin):
    headers, _ = admin
    assert client.get("/api/users", headers=headers).status_code == 403  # restricted until 2FA is on
    secret, codes = enable_2fa(client, headers)
    assert client.get("/api/users", headers=headers).status_code == 200

    r = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD})
    assert r.json()["mfa_required"] is True and "access_token" not in r.json()
    challenge = r.json()["challenge"]
    assert client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": "000000"}).status_code == 401
    # A code that was already used (during enable) is refused, the next one works
    totp = pyotp.TOTP(secret)
    next_code = totp.at(time.time() + 30)
    r = client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": next_code})
    assert r.status_code == 200 and r.json()["restrictions"] == []

    # Replaying the same code on a new login fails
    challenge = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD}).json()["challenge"]
    assert client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": next_code}).status_code == 401

    # Recovery codes work once
    r = client.post("/api/auth/login/mfa", json={"challenge": challenge, "recovery_code": codes[0].upper()})
    assert r.status_code == 200
    challenge = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD}).json()["challenge"]
    assert client.post("/api/auth/login/mfa", json={"challenge": challenge, "recovery_code": codes[0]}).status_code == 401


def test_challenge_dies_after_five_bad_codes(client, admin):
    headers, _ = admin
    secret, _ = enable_2fa(client, headers)
    challenge = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD}).json()["challenge"]
    for _ in range(5):
        client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": "123456"})
    r = client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": pyotp.TOTP(secret).at(time.time() + 30)})
    assert r.json()["error"] == "challenge_expired"


def test_2fa_required_role_cannot_turn_it_off(client, admin):
    headers, _ = admin
    secret, _ = enable_2fa(client, headers)
    r = client.post("/api/me/2fa/disable", headers=headers, json={"password": ADMIN_PASSWORD,
                                                                  "code": pyotp.TOTP(secret).at(time.time() + 30)})
    assert r.status_code == 403


def test_refresh_rotates_and_reuse_signs_the_device_out(client, admin):
    headers, tokens = admin
    r = client.post("/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]})
    assert r.status_code == 200
    new = r.json()
    assert new["refresh_token"] != tokens["refresh_token"]
    # Old refresh token presented again: someone copied it, so the device is ended
    r = client.post("/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]})
    assert r.status_code == 401
    assert client.get("/api/me", headers=bearer(new)).json()["error"] == "device_revoked"
    assert client.post("/api/auth/refresh", json={"refresh_token": new["refresh_token"]}).status_code == 401


def test_disabling_a_user_cuts_access_immediately(client, boss):
    headers = boss
    sam = make_user(client, headers, "sam")
    assert client.get("/api/me", headers=sam).status_code == 200
    uid = client.get("/api/me", headers=sam).json()["id"]
    client.patch(f"/api/users/{uid}", headers=headers, json={"disabled": True})
    r = client.get("/api/me", headers=sam)
    assert r.status_code == 401 and r.json()["error"] == "device_revoked"
    assert client.post("/api/auth/login", json={"username": "sam", "password": "Sparky-Wires-42"}).status_code == 401


def test_admin_revoke_with_wipe_reaches_the_app(client, boss):
    headers = boss
    sam = make_user(client, headers, "sam")
    me = client.get("/api/me", headers=sam).json()
    r = client.post(f"/api/users/{me['id']}/devices/{me['device_id']}/revoke", headers=headers, json={"wipe": True})
    assert r.status_code == 200
    r = client.get("/api/me", headers=sam)
    assert r.status_code == 401 and r.json() == {**r.json(), "error": "device_revoked", "wipe": True}


def test_password_change_signs_out_other_devices(client, boss):
    headers = boss
    phone = make_user(client, headers, "sam")
    tablet = bearer(login(client, "sam", "Sparky-Wires-42", device="Tablet"))
    r = client.post("/api/me/password", headers=phone, json={"current": "Sparky-Wires-42", "new": "Another-good-one-9"})
    assert r.status_code == 200
    assert client.get("/api/me", headers=phone).status_code == 200
    assert client.get("/api/me", headers=tablet).status_code == 401


def test_logout(client, admin):
    headers, tokens = admin
    assert client.post("/api/auth/logout", headers=headers).status_code == 200
    assert client.get("/api/me", headers=headers).status_code == 401
    assert client.post("/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}).status_code == 401


def test_failed_logins_are_audited(client, boss):
    headers = boss
    client.post("/api/auth/login", json={"username": "ghost", "password": "whatever-123"})
    rows = client.get("/api/audit", headers=headers, params={"action": "login", "success": False}).json()
    assert any(r["actor"] == "ghost" and r["details"]["reason"] == "unknown_user" for r in rows)


def test_home_page_says_whether_setup_is_done(client):
    r = client.get("/")
    assert r.status_code == 200 and "setup isn't finished" in r.text
    assert "default-src 'none'" in r.headers["content-security-policy"]
