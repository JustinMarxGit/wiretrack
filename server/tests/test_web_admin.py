"""The desktop app: its page and files are served safely and work under the strict CSP, and so does its sign-in."""

import re
import uuid

import pytest

from tests.conftest import ADMIN_PASSWORD, bearer
from wiretrack import db, web
from wiretrack.models import Device


def _csp(r) -> dict[str, str]:
    out = {}
    for part in r.headers["content-security-policy"].split(";"):
        name, _, value = part.strip().partition(" ")
        out[name] = value
    return out


@pytest.mark.parametrize("path", ["/", "/admin", "/admin/", "/auth/callback?code=x&state=y"])
def test_page(client, path):
    r = client.get(path)
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("text/html")
    assert r.headers["cache-control"] == "no-store"
    assert r.headers["x-frame-options"] == "DENY"
    assert "<title>WireTrack</title>" in r.text
    csp = _csp(r)
    assert csp["default-src"] == "'none'"
    assert csp["script-src"] == "'self'"
    assert csp["style-src"] == "'self'"
    assert csp["connect-src"] == "'self'"
    assert csp["frame-ancestors"] == "'none'"


def test_page_has_nothing_inline_or_external(client):
    """The CSP only allows files from this server, so the page can't rely on anything else."""
    html = client.get("/").text
    assert not re.search(r"<script(?![^>]*\bsrc=)[^>]*>", html), "inline script"
    assert "<style" not in html
    assert not re.search(r"\sstyle=", html)
    assert not re.search(r"\son[a-z]+=", html), "inline event handler"
    assert not re.search(r"(src|href)=\"(https?:)?//", html), "external file"
    for ref in re.findall(r"(?:src|href)=\"([^\"]+)\"", html):
        assert client.get(ref).status_code == 200, ref


@pytest.mark.parametrize("name,ctype", sorted(web.ASSETS.items()))
def test_assets(client, name, ctype):
    r = client.get(f"/assets/{name}")
    assert r.status_code == 200
    assert r.headers["content-type"].split(";")[0] == ctype
    assert r.headers["x-content-type-options"] == "nosniff"
    assert "content-security-policy" in r.headers
    assert r.content == (web.WEB_DIR / name).read_bytes()


@pytest.mark.parametrize("name", [n for n in web.ASSETS if n.endswith((".js", ".css", ".svg"))])
def test_scripts_and_styles_are_self_contained(client, name):
    text = client.get(f"/assets/{name}").text
    # Only example addresses shown as hints and the name of the SVG format, never anything fetched
    assert not re.search(r"https?://(?![a-z.]*example\.com|www\.w3\.org/2000/svg)", text), "loads from another site"
    assert "@import" not in text
    if name.endswith(".css"):
        assert all(u.startswith('"/assets/') for u in re.findall(r"url\(([^)]*)\)", text))
    # No markup built from strings, so nothing typed into a form can become HTML
    assert not re.search(r"innerHTML|outerHTML|insertAdjacentHTML|document\.write", text)
    assert "eval(" not in text and "new Function" not in text
    assert "localStorage" not in text


def test_modules_and_icons_exist(client):
    """Every script another one imports is served, and every picture named in the scripts is in the set."""
    icons = set(re.findall(r'<symbol id="([^"]+)"', client.get("/assets/icons.svg").text))
    for name in (n for n in web.ASSETS if n.endswith(".js")):
        js = client.get(f"/assets/{name}").text
        assert {m for m in re.findall(r'from "\./([^"]+)"', js)} <= set(web.ASSETS), name
        used = set(re.findall(r'\bicon\("([a-z_]+)"', js)) | set(re.findall(r'\bicon: "([a-z_]+)"', js))
        assert used <= icons, f"{name}: {used - icons}"


@pytest.mark.parametrize("path", [
    "/assets/missing.js",
    "/assets/app.html",
    "/assets/..%2Fweb.py",
    "/assets/..%2F..%2Fconfig.py",
    "/assets/%2e%2e%2fmain.py",
    "/assets/..%5Cmain.py",
    "/assets/../../wiretrack/main.py",
    "/assets/%2Fetc%2Fpasswd",
    "/assets/app.js%00.css",
])
def test_unknown_and_traversal_paths_404(client, path):
    r = client.get(path)
    assert r.status_code == 404
    assert "def " not in r.text and "root:" not in r.text


def test_only_listed_files_exist():
    """Every listed asset is shipped, and nothing in the folder is served without being listed."""
    for name in web.ASSETS:
        assert (web.WEB_DIR / name).is_file(), name
    shipped = {p.name for p in web.WEB_DIR.iterdir()}
    assert shipped == set(web.ASSETS) | {"app.html"}


def test_web_sign_in_works_with_platform_web(client, admin):
    """The page signs in with platform "web"; the device shows up as such."""
    r = client.post("/api/auth/login", json={"username": "boss", "password": ADMIN_PASSWORD,
                                             "device_name": "Web admin: Firefox on Linux", "platform": "web"})
    assert r.status_code == 200
    me = client.get("/api/me", headers=bearer(r.json())).json()
    with db.session() as s:
        assert s.get(Device, uuid.UUID(me["device_id"])).platform == "web"


def test_server_page_edits_ticket_statuses_and_report_details(client):
    """The Server page edits the settings the app and job reports use, through their API."""
    js = client.get("/assets/admin.js").text
    assert '"/api/settings/tickets"' in js
    assert '"/api/settings/report"' in js
    # A removed status that tickets still use asks where they move, then saves again
    assert '"status_in_use"' in js and "status_key" in js
    assert 'type: "color"' in js


# Signing in from a browser ---------------------------------------------------------------------------

WEB = {"X-WireTrack-Web": "stay"}


def _web_login(client, mode="stay"):
    return client.post("/api/auth/login", headers={"X-WireTrack-Web": mode}, json={
        "username": "boss", "password": ADMIN_PASSWORD, "device_name": "Firefox on Linux", "platform": "web"})


def test_browser_never_sees_the_refresh_token(client, admin):
    r = _web_login(client)
    assert r.status_code == 200
    assert "refresh_token" not in r.json() or not r.json()["refresh_token"]
    cookie = r.headers["set-cookie"].lower()
    for part in ("httponly", "samesite=strict", "secure", "path=/api/auth", "max-age="):
        assert part in cookie, part
    assert "max-age" not in _web_login(client, "session").headers["set-cookie"].lower()  # gone with the browser


def test_browser_refresh_needs_the_header_and_keeps_working(client, admin):
    _web_login(client)
    # The cookie alone does nothing: another site can't send the header
    assert client.post("/api/auth/refresh", json={}).status_code == 401
    # Two tabs that refresh at the same moment, with the same cookie, both stay signed in
    kept = dict(client.cookies)
    for _ in range(3):
        client.cookies.clear()
        client.cookies.update(kept)
        r = client.post("/api/auth/refresh", json={}, headers=WEB)
        assert r.status_code == 200, r.text
        assert not r.json().get("refresh_token")
        assert client.get("/api/me", headers=bearer(r.json())).status_code == 200


def test_browser_sign_out_ends_the_cookie(client, admin):
    r = _web_login(client)
    kept = dict(client.cookies)
    out = client.post("/api/auth/logout", headers={**bearer(r.json()), **WEB})
    assert out.status_code == 200
    assert "wt_session" in out.headers["set-cookie"]
    client.cookies.update(kept)
    assert client.post("/api/auth/refresh", json={}, headers=WEB).status_code == 401


def test_phone_sign_in_is_unchanged(client, admin):
    _, tokens = admin
    r = client.post("/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]})
    assert r.status_code == 200
    assert r.json()["refresh_token"] != tokens["refresh_token"]
    assert "set-cookie" not in r.headers


def test_ohms_are_readable_on_the_job_report():
    """The PDF's font has no ohm sign; a "?" after an insulation reading would make it useless."""
    from wiretrack.report import clean
    assert clean("Insulation 0.5 MΩ, loop 0.3 Ω, 10 k\u2126, ≥ 1") == "Insulation 0.5 Mohm, loop 0.3 ohm, 10 kohm, >= 1"


def test_password_managers_can_tell_the_code_box(client):
    """Some go by autocomplete, some by the name or id. Every box for an authenticator code is made by codeInput."""
    js = client.get("/assets/core.js").text
    box = js[js.index("function codeInput()"):][:300]
    for part in ('id: "totpcode"', 'name: "totpcode"', 'autocomplete: "one-time-code"'):
        assert part in box, part
    assert js.count("= codeInput()") == 2  # signing in, and turning two-step sign-in on
