"""Ways around the permission checks that used to work."""

import uuid
from urllib.parse import parse_qs, urlsplit

import httpx
import pyotp
from conftest import bearer, enable_2fa, login, make_user, role_id
from fake_idp import FakeIdP


def _role(client, boss, name, *perms, **extra):
    r = client.post("/api/roles", headers=boss, json={"name": name, "permissions": list(perms), **extra})
    assert r.status_code == 201, r.text
    return name


def _user_id(client, boss, username):
    return next(u["id"] for u in client.get("/api/users", headers=boss).json() if u["username"] == username)


def test_a_disabled_admin_cant_be_taken_over(client, boss):
    make_user(client, boss, "alice", "Admin")
    helper = make_user(client, boss, "helper", _role(client, boss, "helpdesk", "users.manage"))
    alice = _user_id(client, boss, "alice")
    client.patch(f"/api/users/{alice}", headers=boss, json={"disabled": True})
    assert client.post(f"/api/users/{alice}/reset-password", headers=helper).status_code == 403
    assert client.patch(f"/api/users/{alice}", headers=helper, json={"disabled": False}).status_code == 403


def _sso(client, idp, provider, claims):
    from wiretrack import security
    verifier = "v" * 50
    r = client.get(f"/api/auth/oidc/{provider}/start", follow_redirects=False,
                   params={"code_challenge": security.pkce_challenge(verifier)})
    code, state = idp.authorize(r.headers["location"], claims)
    r = client.get("/api/auth/oidc/callback", params={"code": code, "state": state}, follow_redirects=False)
    q = parse_qs(urlsplit(r.headers["location"]).query)
    if "code" not in q:
        return q
    return client.post("/api/auth/oidc/exchange", json={"code": q["code"][0], "code_verifier": verifier}).json()


def _two_idps():
    from wiretrack import oidc
    good, evil = FakeIdP(), FakeIdP("https://evil.example.com")
    oidc.transport = httpx.MockTransport(
        lambda r: (evil if r.url.host == "evil.example.com" else good).handler(r))
    return good, evil


def test_managing_sso_alone_doesnt_let_you_pick_who_is_believed(client, boss):
    good, evil = _two_idps()
    body = {"name": "corp", "issuer": good.issuer, "client_id": "wiretrack", "client_secret": "s3cret"}
    pid = client.post("/api/sso/providers", headers=boss, json={**body, "link_by_email": False}).json()["id"]
    sso = make_user(client, boss, "sman", _role(client, boss, "ssoman", "sso.manage"))
    assert client.post("/api/sso/providers", headers=sso, json={**body, "name": "mine"}).status_code == 403
    url = f"/api/sso/providers/{pid}"
    same = {**body, "client_secret": None, "link_by_email": False}
    assert client.put(url, headers=sso, json={**same, "issuer": evil.issuer}).status_code == 403
    assert client.put(url, headers=sso, json={**same, "link_by_email": True}).status_code == 403
    assert client.put(url, headers=sso, json={**same, "trust_email": True}).status_code == 403
    assert client.put(url, headers=sso, json={**same, "name": "Corp login"}).status_code == 200


def test_pointing_a_provider_elsewhere_forgets_who_was_linked(client, boss):
    good, evil = _two_idps()
    body = {"name": "corp", "issuer": good.issuer, "client_id": "wiretrack", "client_secret": "s3cret"}
    pid = client.post("/api/sso/providers", headers=boss, json=body).json()["id"]
    me = client.get("/api/me", headers=boss).json()["id"]
    client.post(f"/api/users/{me}/sso-links", headers=boss, json={"provider_id": pid, "subject": "boss-sub"})
    assert "access_token" in _sso(client, good, pid, {"sub": "boss-sub"})
    r = client.put(f"/api/sso/providers/{pid}", headers=boss,
                   json={**body, "issuer": evil.issuer, "client_secret": None})
    assert r.status_code == 400 and r.json()["error"] == "secret_needed"
    assert client.put(f"/api/sso/providers/{pid}", headers=boss,
                      json={**body, "issuer": evil.issuer}).status_code == 200
    assert _sso(client, evil, pid, {"sub": "boss-sub"})["wt_error"] == ["no_account"]


def test_an_sso_only_person_cant_give_themselves_a_password(client, boss):
    good, _ = _two_idps()
    pid = client.post("/api/sso/providers", headers=boss, json={
        "name": "corp", "issuer": good.issuer, "client_id": "wiretrack", "client_secret": "s3cret"}).json()["id"]
    client.post("/api/users", headers=boss, json={"username": "ssoer", "role_id": role_id(client, boss, "Technician"),
                                                  "sso_only": True, "email": "s@example.com"})
    t = _sso(client, good, pid, {"sub": "1", "email": "s@example.com", "email_verified": True})
    r = client.post("/api/me/password", headers=bearer(t), json={"new": "Kept-After-Offboard-7"})
    assert r.status_code == 403 and r.json()["error"] == "sso_only"


def test_wrong_codes_lock_the_account(client, boss):
    from wiretrack.api import auth_routes
    enable_2fa(client, make_user(client, boss, "tech"))
    challenge = login(client, "tech", "Sparky-Wires-42")["challenge"]
    for _ in range(5):
        auth_routes.login_limiter.reset()  # as if from other addresses
        client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": "000000"})
    login(client, "tech", "Sparky-Wires-42", expect=429)


def test_a_signed_in_phone_cant_guess_codes_or_the_password(client, boss):
    tech = make_user(client, boss, "tech")
    for _ in range(9):  # the tenth try was changing the first password
        r = client.post("/api/me/password", headers=tech, json={"current": "nope", "new": "Another-Pass-11"})
        assert r.status_code == 400
    r = client.post("/api/me/password", headers=tech, json={"current": "Sparky-Wires-42", "new": "Another-Pass-11"})
    assert r.status_code == 429


def test_a_role_that_starts_to_need_2fa_applies_at_the_next_refresh(client, boss):
    name = _role(client, boss, "field", "tickets.view")
    make_user(client, boss, "tech", name)
    t = login(client, "tech", "Sparky-Wires-42")
    client.put(f"/api/roles/{role_id(client, boss, name)}", headers=boss,
               json={"name": name, "permissions": ["tickets.view"], "require_2fa": True})
    # An app from before 0.14 would drop its unsent work when refused, so it carries on until the next sign-in
    t = client.post("/api/auth/refresh", json={"refresh_token": t["refresh_token"]}).json()
    assert t["restrictions"] == []
    t = client.post("/api/auth/refresh", json={"refresh_token": t["refresh_token"], "keeps_unsent": True}).json()
    assert t["restrictions"] == ["mfa_setup"]
    assert client.get("/api/tickets", headers=bearer(t)).status_code == 403
    enable_2fa(client, bearer(t))
    assert client.get("/api/tickets", headers=bearer(t)).status_code == 200


def test_ids_and_time_dont_show_tickets_you_cant_see(client, boss):
    perms = ["tickets.view", "tickets.create", "tickets.edit", "time.track", "sites.view"]
    low = make_user(client, boss, "low", _role(client, boss, "own", *perms))
    tech = make_user(client, boss, "tech")
    site = client.post("/api/sites", headers=boss, json={"name": "S1"}).json()["id"]
    t = client.post("/api/tickets", headers=boss, json={"title": "SECRET", "site_id": site,
                                                        "assignee_id": _user_id(client, boss, "tech")}).json()
    note = client.post(f"/api/tickets/{t['id']}/notes", headers=tech, json={"body": "SECRET"}).json()
    photo = client.post(f"/api/tickets/{t['id']}/media", headers=tech,
                        files={"file": ("a.jpg", b"\xff\xd8\xff" + b"0" * 50)}).json()
    span = {"started_at": "2026-01-01T12:00:00Z", "ended_at": "2026-01-01T12:05:00Z"}
    entry = client.post("/api/time", headers=tech, json={"note": "SECRET", **span}).json()
    mine = client.post("/api/tickets", headers=low, json={"title": "mine"}).json()["id"]

    tries = [client.post("/api/tickets", headers=low, json={"id": t["id"], "title": "x"}),
             client.post(f"/api/tickets/{mine}/notes", headers=low, json={"id": note["id"], "body": "x"}),
             client.post(f"/api/tickets/{mine}/media", headers=low, data={"id": photo["id"]},
                         files={"file": ("a.jpg", b"\xff\xd8\xff" + b"0" * 50)}),
             client.post("/api/time", headers=low, json={"id": entry["id"], **span}),
             client.post("/api/time", headers=low, json={"ticket_id": t["id"], **span}),
             client.get(f"/api/time/suggestions?ticket_id={t['id']}", headers=low)]
    assert [r.status_code for r in tries] == [409, 409, 409, 409, 404, 404]
    client.post("/api/visits", headers=low, json={"visits": [
        {"id": str(uuid.uuid4()), "site_id": site, "entered_at": "2026-01-02T08:00:00Z",
         "left_at": "2026-01-02T09:00:00Z"}]})
    assert client.get("/api/time/suggestions?day=2026-01-02", headers=low).json()[0]["tickets"] == []


def test_sending_your_own_again_still_works(client, boss):
    """The phone sends again when the answer got lost."""
    tid, nid = str(uuid.uuid4()), str(uuid.uuid4())
    for _ in range(2):
        assert client.post("/api/tickets", headers=boss, json={"id": tid, "title": "x"}).status_code == 201
        assert client.post(f"/api/tickets/{tid}/notes", headers=boss,
                           json={"id": nid, "body": "once"}).status_code == 201
    assert len(client.get(f"/api/tickets/{tid}", headers=boss).json()["notes_list"]) == 1


def test_a_recurring_ticket_cant_assign_someone_you_couldnt(client, boss):
    creator = make_user(client, boss, "creat", _role(client, boss, "creator", "tickets.view", "tickets.create"))
    make_user(client, boss, "tech")
    r = client.post("/api/recurring", headers=creator, json={
        "name": "n", "title": "t", "assignee_id": _user_id(client, boss, "tech"), "next_on": "2030-01-01"})
    assert r.status_code == 403


def test_uploads_from_strangers_never_reach_the_disk(client, boss, monkeypatch):
    import starlette.formparsers as fp
    parsed = []
    parse = fp.MultiPartParser.parse
    monkeypatch.setattr(fp.MultiPartParser, "parse", lambda self: parsed.append(1) or parse(self))
    url, photo = f"/api/tickets/{uuid.uuid4()}/media", {"file": ("a", b"\0" * 3_000_000)}
    # A phone whose token ran out has to be told so, or it won't get itself a new one
    for headers, error in (({}, "not_signed_in"), ({"Authorization": "Bearer made-up"}, "token_expired")):
        r = client.post(url, headers=headers, files=photo)
        assert r.status_code == 401 and r.json()["error"] == error
    assert parsed == []
    assert client.post(url, headers=boss, files=photo).status_code == 404 and parsed == [1]


def test_oversized_requests_are_refused(client, boss):
    big = b'{"title": "' + b"x" * 9_000_000 + b'"}'
    headers = {**boss, "Content-Type": "application/json"}
    assert client.post("/api/tickets", headers=headers, content=big).status_code == 413
    r = client.post("/api/tickets", headers=headers, content=(big[i:i + 65536] for i in range(0, len(big), 65536)))
    assert r.status_code == 413  # sent in pieces, without saying how much


def test_2fa_still_works_after_a_wrong_code(client, boss):
    secret, _ = enable_2fa(client, make_user(client, boss, "tech"))
    from wiretrack import db
    from wiretrack.models import User
    challenge = login(client, "tech", "Sparky-Wires-42")["challenge"]
    assert client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": "000000"}).status_code == 401
    with db.session() as s:
        for u in s.query(User).filter_by(username="tech"):
            u.totp_last_step = 0  # the setup used this half-minute's code
    r = client.post("/api/auth/login/mfa", json={"challenge": challenge, "code": pyotp.TOTP(secret).now()})
    assert r.status_code == 200


def test_api_docs_are_off_unless_asked_for(client):
    assert client.get("/api/docs").status_code == 404
    assert client.get("/api/openapi.json").status_code == 404
    assert "/api/docs" not in client.get("/").text


def test_starting_single_sign_on_is_limited(client):
    from wiretrack.api import auth_routes
    url = "/api/auth/oidc/00000000-0000-0000-0000-000000000000/start"
    for _ in range(auth_routes.sso_limiter.limit):
        assert client.get(url).status_code == 404
    assert client.get(url).status_code == 429


def test_ipv6_addresses_of_one_connection_count_as_one():
    from wiretrack import security
    limiter = security.RateLimiter(limit=2, window=60)
    assert limiter.hit("2001:db8:1:2::1") and limiter.hit("2001:db8:1:2:ffff::9")
    assert not limiter.hit("2001:db8:1:2:abcd::1")
    assert limiter.hit("2001:db8:1:3::1") and limiter.hit("192.0.2.1") and limiter.hit("192.0.2.2")
    assert security.network_of("::ffff:192.0.2.1") == "192.0.2.1"
