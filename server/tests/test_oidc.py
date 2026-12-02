import secrets
from urllib.parse import parse_qs, urlsplit

import httpx
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

from tests.conftest import bearer, make_user, role_id
from tests.fake_idp import FakeIdP
from wiretrack import oidc, security

ALICE = {"sub": "alice-123", "email": "alice@example.com", "email_verified": True, "name": "Alice Volt",
         "preferred_username": "alice"}


@pytest.fixture
def idp():
    fake = FakeIdP()
    oidc.transport = httpx.MockTransport(fake.handler)
    return fake


def add_provider(client, headers, **kw) -> str:
    body = {"name": "NetBird", "preset": "netbird", "issuer": "https://idp.example.com", "client_id": "wiretrack",
            "client_secret": "s3cret", **kw}
    r = client.post("/api/sso/providers", headers=headers, json=body)
    assert r.status_code == 201, r.text
    return r.json()["id"]


def sso(client, idp, provider_id, claims, *, redirect_uri=oidc.APP_REDIRECT, verifier=None, exchange=True):
    """Runs the whole sign-in like the app would. Returns (query of the redirect back to the app, tokens)."""
    verifier = verifier or secrets.token_urlsafe(48)
    r = client.get(f"/api/auth/oidc/{provider_id}/start", follow_redirects=False, params={
        "redirect_uri": redirect_uri, "code_challenge": security.pkce_challenge(verifier), "state": "app-state",
        "device_name": "Pixel 9", "platform": "android"})
    assert r.status_code == 302, r.text
    code, state = idp.authorize(r.headers["location"], claims)
    r = client.get("/api/auth/oidc/callback", params={"code": code, "state": state}, follow_redirects=False)
    assert r.status_code == 302, r.text
    location = r.headers["location"]
    assert location.startswith(redirect_uri + "?")
    q = {k: v[0] for k, v in parse_qs(urlsplit(location).query).items()}
    assert q["state"] == "app-state"
    if "code" not in q or not exchange:
        return q, None
    r = client.post("/api/auth/oidc/exchange", json={"code": q["code"], "code_verifier": verifier})
    assert r.status_code == 200, r.text
    return q, r.json()


def test_unknown_person_is_refused_by_default(client, boss, idp):
    pid = add_provider(client, boss)
    q, tokens = sso(client, idp, pid, ALICE)
    assert tokens is None and q["wt_error"] == "no_account"
    rows = client.get("/api/audit", headers=boss, params={"action": "login", "success": False}).json()
    assert rows[0]["details"]["reason"] == "no_account"


def test_precreated_account_links_by_verified_email(client, boss, idp):
    pid = add_provider(client, boss)
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    q, tokens = sso(client, idp, pid, ALICE)
    me = client.get("/api/me", headers=bearer(tokens)).json()
    assert me["username"] == "alice" and me["sso"] == [{"provider": "NetBird", "email": "alice@example.com"}]
    assert tokens["restrictions"] == []
    # Linked by subject from now on, even if the email changes at the IdP
    q, tokens = sso(client, idp, pid, {**ALICE, "email": "new@example.com"})
    assert client.get("/api/me", headers=bearer(tokens)).json()["username"] == "alice"


def test_unverified_email_is_never_linked(client, boss, idp):
    pid = add_provider(client, boss)
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    q, tokens = sso(client, idp, pid, {**ALICE, "email_verified": False})
    assert q["wt_error"] == "no_account"


def test_global_admin_is_not_linked_by_email(client, boss, idp):
    pid = add_provider(client, boss)
    q, _ = sso(client, idp, pid, {**ALICE, "email": "boss@example.com"})
    assert q["wt_error"] == "no_account"


def test_admin_links_by_subject(client, boss, idp):
    pid = add_provider(client, boss, link_by_email=False)
    r = client.post("/api/users", headers=boss, json={"username": "alice", "sso_only": True,
                                                      "role_id": role_id(client, boss, "Technician")})
    uid = r.json()["id"]
    assert client.post(f"/api/users/{uid}/sso-links", headers=boss,
                       json={"provider_id": pid, "subject": "alice-123"}).status_code == 201
    _, tokens = sso(client, idp, pid, {**ALICE, "email": ""})
    assert client.get("/api/me", headers=bearer(tokens)).json()["username"] == "alice"


def test_group_mapping(client, boss, idp):
    tech = role_id(client, boss, "Technician")
    pid = add_provider(client, boss, admission="groups", group_roles={"wiretrack-techs": tech})
    q, _ = sso(client, idp, pid, {**ALICE, "groups": ["other"]})
    assert q["wt_error"] == "group_missing"
    _, tokens = sso(client, idp, pid, {**ALICE, "groups": ["wiretrack-techs"]})
    me = client.get("/api/me", headers=bearer(tokens)).json()
    assert me["username"] == "alice" and me["role"]["name"] == "Technician"


def test_zitadel_roles_claim_and_keycloak_paths():
    assert oidc.extract_groups({"urn:zitadel:iam:org:project:roles": {"wt-admin": {"1": "x"}}}, "auto") == ["wt-admin"]
    assert "admins" in oidc.extract_groups({"groups": ["/wiretrack/admins"]}, "groups")
    assert oidc.extract_groups({"groups": "a, b"}, "groups") == ["a", "b"]


def test_losing_the_group_ends_access_at_refresh(client, boss, idp):
    tech = role_id(client, boss, "Technician")
    pid = add_provider(client, boss, admission="groups", group_roles={"wiretrack-techs": tech})
    _, tokens = sso(client, idp, pid, {**ALICE, "groups": ["wiretrack-techs"]})
    client.patch("/api/settings/sign-in", headers=boss, json={"sso_recheck_minutes": 1})
    from wiretrack import db
    from wiretrack.models import Device
    with db.session() as s:  # pretend the last check was a while ago
        d = s.get(Device, tokens["device_id"])
        d.idp_checked_at = d.idp_checked_at.replace(year=2020)
    idp.set_claims_for_refresh({**ALICE, "groups": []})
    r = client.post("/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]})
    assert r.status_code == 401 and r.json()["error"] == "device_revoked"


def test_identity_provider_revoking_the_session_ends_access(client, boss, idp):
    pid = add_provider(client, boss)
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    _, tokens = sso(client, idp, pid, ALICE)
    from wiretrack import db
    from wiretrack.models import Device
    with db.session() as s:
        d = s.get(Device, tokens["device_id"])
        d.idp_checked_at = d.idp_checked_at.replace(year=2020)
    idp.revoke_all()
    assert client.post("/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}).status_code == 401


def test_access_requests(client, boss, idp):
    pid = add_provider(client, boss, admission="request")
    q, _ = sso(client, idp, pid, ALICE)
    assert q["wt_error"] == "pending"
    q, _ = sso(client, idp, pid, ALICE)  # asking again doesn't make a second request
    reqs = client.get("/api/sso/requests", headers=boss).json()
    assert len(reqs) == 1 and reqs[0]["email"] == "alice@example.com"
    r = client.post(f"/api/sso/requests/{reqs[0]['id']}/approve", headers=boss,
                    json={"role_id": role_id(client, boss, "Viewer")})
    assert r.status_code == 200 and r.json()["username"] == "alice"
    _, tokens = sso(client, idp, pid, ALICE)
    assert client.get("/api/me", headers=bearer(tokens)).json()["role"]["name"] == "Viewer"


def test_denied_request_stays_denied(client, boss, idp):
    pid = add_provider(client, boss, admission="request")
    sso(client, idp, pid, ALICE)
    rid = client.get("/api/sso/requests", headers=boss).json()[0]["id"]
    client.post(f"/api/sso/requests/{rid}/deny", headers=boss)
    q, _ = sso(client, idp, pid, ALICE)
    assert q["wt_error"] == "denied"


@pytest.mark.parametrize("tamper", [
    {"claims": {"aud": "someone-else"}},
    {"claims": {"iss": "https://evil.example.com"}},
    {"claims": {"exp": 1000}},
    {"claims": {"nonce": "wrong"}},
    {"key": rsa.generate_private_key(public_exponent=65537, key_size=2048)},
])
def test_bad_id_tokens_are_rejected(client, boss, idp, tamper):
    pid = add_provider(client, boss)
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    idp.tamper = tamper
    q, tokens = sso(client, idp, pid, ALICE)
    assert tokens is None and q["wt_error"] == "idp_error"


def test_unsigned_token_is_rejected(idp):
    import jwt as pyjwt
    token = pyjwt.encode({"sub": "x", "iss": idp.issuer, "aud": "wiretrack"}, None, algorithm="none")
    meta = {"issuer": idp.issuer, "jwks_uri": idp.issuer + "/jwks"}
    provider = type("P", (), {"client_id": "wiretrack"})()
    with pytest.raises(pyjwt.PyJWTError):
        oidc.verify_id_token(provider, meta, token, None)


def test_code_needs_the_apps_verifier_and_works_once(client, boss, idp):
    pid = add_provider(client, boss)
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    q, _ = sso(client, idp, pid, ALICE, exchange=False)
    r = client.post("/api/auth/oidc/exchange", json={"code": q["code"], "code_verifier": "x" * 50})
    assert r.status_code == 400
    # Spent even though the verifier was wrong
    r = client.post("/api/auth/oidc/exchange", json={"code": q["code"], "code_verifier": "x" * 50})
    assert r.status_code == 400


def test_only_known_redirects(client, boss, idp):
    pid = add_provider(client, boss)
    r = client.get(f"/api/auth/oidc/{pid}/start", follow_redirects=False, params={
        "redirect_uri": "https://evil.example.com/cb", "code_challenge": security.pkce_challenge("v" * 50)})
    assert r.status_code == 400
    r = client.get(f"/api/auth/oidc/{pid}/start", follow_redirects=False,
                   params={"redirect_uri": oidc.APP_REDIRECT})
    assert r.status_code == 400  # PKCE is required


def test_replayed_callback_state_is_refused(client, boss, idp):
    pid = add_provider(client, boss)
    r = client.get(f"/api/auth/oidc/{pid}/start", follow_redirects=False,
                   params={"code_challenge": security.pkce_challenge("v" * 50)})
    code, state = idp.authorize(r.headers["location"], ALICE)
    client.get("/api/auth/oidc/callback", params={"code": code, "state": state}, follow_redirects=False)
    r = client.get("/api/auth/oidc/callback", params={"code": code, "state": state}, follow_redirects=False)
    assert r.status_code == 400


def test_disabling_the_provider_signs_everyone_out(client, boss, idp):
    pid = add_provider(client, boss)
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    _, tokens = sso(client, idp, pid, ALICE)
    p = next(p for p in client.get("/api/sso/providers", headers=boss).json() if p["id"] == pid)
    client.put(f"/api/sso/providers/{pid}", headers=boss, json={**p, "enabled": False, "client_secret": None})
    assert client.get("/api/me", headers=bearer(tokens)).status_code == 401
    assert client.get("/api/auth/options").json()["providers"] == []


def test_client_secret_is_encrypted_and_never_returned(client, boss, idp):
    add_provider(client, boss)
    p = client.get("/api/sso/providers", headers=boss).json()[0]
    assert "client_secret" not in p and p["has_client_secret"] is True
    from wiretrack import db
    from wiretrack.models import OidcProvider
    with db.session() as s:
        assert s.query(OidcProvider).one().client_secret.startswith("enc:v1:")


def test_test_connection(client, boss, idp):
    r = client.post("/api/sso/test", headers=boss, json={"issuer": "https://idp.example.com/"})
    assert r.status_code == 200 and r.json()["supports_refresh"] is True
    assert r.json()["redirect_uri"] == "https://wt.example.com/api/auth/oidc/callback"
    assert client.post("/api/sso/test", headers=boss, json={"issuer": "http://idp.example.com"}).status_code == 400


def test_technician_cannot_manage_sso(client, boss, idp):
    tech = make_user(client, boss, "sam")
    assert client.post("/api/sso/providers", headers=tech, json={
        "name": "X", "issuer": "https://idp.example.com", "client_id": "x"}).status_code == 403


def test_netbird_builtin_idp_without_email_verified(client, boss, idp):
    """NetBird's built-in sign-in (Dex) sends no email_verified and a plain groups claim."""
    client.post("/api/users", headers=boss, json={"username": "alice", "email": "alice@example.com", "sso_only": True,
                                                  "role_id": role_id(client, boss, "Technician")})
    dex = {k: v for k, v in ALICE.items() if k != "email_verified"} | {"groups": ["netbird-users"]}
    pid = add_provider(client, boss)
    q, _ = sso(client, idp, pid, dex)
    assert q["wt_error"] == "no_account"  # not trusted by default
    r = client.put(f"/api/sso/providers/{pid}", headers=boss, json={
        "name": "NetBird", "preset": "netbird", "issuer": "https://idp.example.com", "client_id": "wiretrack",
        "trust_email": True})
    assert r.status_code == 200 and r.json()["trust_email"] is True
    _, tokens = sso(client, idp, pid, dex)
    assert client.get("/api/me", headers=bearer(tokens)).json()["username"] == "alice"
    presets = client.get("/api/sso/presets", headers=boss).json()["presets"]
    assert "Trust email addresses" in presets["netbird"]["help"]


def test_netbird_zitadel_roles_and_audiences(client, boss, idp):
    """NetBird's Zitadel: roles as groups, and the project id in aud alongside the client id (azp says which)."""
    tech = role_id(client, boss, "Technician")
    pid = add_provider(client, boss, admission="groups", group_roles={"wiretrack": tech})
    claims = {**ALICE, "aud": ["wiretrack", "289123456789"], "azp": "wiretrack",
              "urn:zitadel:iam:org:project:roles": {"wiretrack": {"289": "netbird.example.com"}}}
    _, tokens = sso(client, idp, pid, claims)
    assert client.get("/api/me", headers=bearer(tokens)).json()["role"]["name"] == "Technician"
    q, _ = sso(client, idp, pid, {**claims, "azp": "someone-else"})
    assert q["wt_error"] == "idp_error"


def test_extra_web_addresses(monkeypatch):
    from wiretrack import config
    assert not oidc.allowed_redirect("https://wiretrack.netbird.cloud/auth/callback")
    monkeypatch.setattr(config, "EXTRA_ORIGINS", ["https://wiretrack.netbird.cloud"])
    assert oidc.allowed_redirect("https://wiretrack.netbird.cloud/auth/callback")
    assert not oidc.allowed_redirect("https://wiretrack.netbird.cloud/elsewhere")
