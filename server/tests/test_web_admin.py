"""The web admin: the page and its files are served safely and work under the strict CSP."""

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


@pytest.mark.parametrize("path", ["/admin", "/admin/", "/auth/callback?code=x&state=y"])
def test_admin_page(client, path):
    r = client.get(path)
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("text/html")
    assert r.headers["cache-control"] == "no-store"
    assert r.headers["x-frame-options"] == "DENY"
    assert "WireTrack admin" in r.text
    csp = _csp(r)
    assert csp["default-src"] == "'none'"
    assert csp["script-src"] == "'self'"
    assert csp["style-src"] == "'self'"
    assert csp["connect-src"] == "'self'"
    assert csp["frame-ancestors"] == "'none'"


def test_page_has_nothing_inline_or_external(client):
    """The CSP only allows files from this server, so the page can't rely on anything else."""
    html = client.get("/admin").text
    assert not re.search(r"<script(?![^>]*\bsrc=)[^>]*>", html), "inline script"
    assert "<style" not in html
    assert not re.search(r"\sstyle=", html)
    assert not re.search(r"\son[a-z]+=", html), "inline event handler"
    assert not re.search(r"(src|href)=\"(https?:)?//", html), "external file"
    for ref in re.findall(r"(?:src|href)=\"([^\"]+)\"", html):
        assert client.get(ref).status_code == 200, ref


@pytest.mark.parametrize("name,ctype", [("admin.js", "text/javascript"), ("admin.css", "text/css"),
                                        ("icon.svg", "image/svg+xml")])
def test_assets(client, name, ctype):
    r = client.get(f"/admin/assets/{name}")
    assert r.status_code == 200
    assert r.headers["content-type"].split(";")[0] == ctype
    assert r.headers["x-content-type-options"] == "nosniff"
    assert "content-security-policy" in r.headers
    assert r.content == (web.WEB_DIR / name).read_bytes()


def test_script_and_styles_are_self_contained(client):
    js = client.get("/admin/assets/admin.js").text
    css = client.get("/admin/assets/admin.css").text
    for text in (js, css):
        # Only example addresses shown as hints, never anything fetched
        assert not re.search(r"https?://(?![a-z.]*example\.com)", text), "loads something from another site"
    assert "@import" not in css
    assert "url(" not in css
    # No markup built from strings, so nothing typed into a form can become HTML
    assert "innerHTML" not in js
    assert "eval(" not in js and "new Function" not in js
    # Tokens stay in the tab, not in storage that outlives it
    assert "localStorage" not in js


@pytest.mark.parametrize("path", [
    "/admin/assets/missing.js",
    "/admin/assets/admin.html",
    "/admin/assets/..%2Fweb.py",
    "/admin/assets/..%2F..%2Fconfig.py",
    "/admin/assets/%2e%2e%2fmain.py",
    "/admin/assets/..%5Cmain.py",
    "/admin/assets/../../wiretrack/main.py",
    "/admin/assets/%2Fetc%2Fpasswd",
    "/admin/assets/admin.js%00.css",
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
    assert shipped == set(web.ASSETS) | {"admin.html"}


def test_status_page_links_to_admin(client):
    assert 'href="/admin"' in client.get("/").text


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
    js = client.get("/admin/assets/admin.js").text
    assert '"/api/settings/tickets"' in js
    assert '"/api/settings/report"' in js
    # A removed status that tickets still use asks where they move, then saves again
    assert '"status_in_use"' in js and "status_key" in js
    assert 'type: "color"' in js
