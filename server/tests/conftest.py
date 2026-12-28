"""Tests run against a real PostgreSQL (pgserver's embedded binaries locally, a service container in CI)."""

import os
import tempfile
import time

# The server under test runs on UTC, so "today" in the tests must too, or they fail between midnight here and there
os.environ["TZ"] = os.environ["WIRETRACK_TZ"] = "UTC"
time.tzset()
os.environ.setdefault("LC_ALL", "C.UTF-8")
os.environ.setdefault("LANG", "C.UTF-8")
_tmp = tempfile.mkdtemp(prefix="wiretrack-test-")
os.environ["WIRETRACK_DATA_DIR"] = _tmp
os.environ["WIRETRACK_SECRET_KEY_FILE"] = os.path.join(_tmp, "missing.key")
os.environ["WIRETRACK_BASE_URL"] = "https://wt.example.com"
os.environ["WIRETRACK_MEDIA_DIR"] = os.path.join(_tmp, "media")

import pytest  # noqa: E402
from sqlalchemy import text  # noqa: E402

TEST_DB = "wiretrack_test"


def _database_url() -> str:
    if os.environ.get("WIRETRACK_TEST_DATABASE_URL"):
        return os.environ["WIRETRACK_TEST_DATABASE_URL"]
    import pgserver
    server = pgserver.get_server(os.path.join(tempfile.gettempdir(), "wiretrack-pgserver"), cleanup_mode=None)
    server.psql(f"DROP DATABASE IF EXISTS {TEST_DB} WITH (FORCE);")
    server.psql(f"CREATE DATABASE {TEST_DB};")
    return server.get_uri(TEST_DB).replace("postgresql://", "postgresql+psycopg://")


@pytest.fixture(scope="session", autouse=True)
def database():
    os.environ["WIRETRACK_DATABASE_URL"] = _database_url()
    from wiretrack import cli, db
    db.reset()
    with db.engine().begin() as conn:
        conn.execute(text("DROP SCHEMA public CASCADE; CREATE SCHEMA public;"))
    cli.migrate()  # the migrations themselves are under test too
    yield
    db.reset()


@pytest.fixture(autouse=True)
def clean(database):
    from wiretrack import bootstrap, db, oidc
    from wiretrack.api import auth_routes
    from wiretrack.models import Base
    tables = ", ".join(t.name for t in Base.metadata.sorted_tables)
    with db.engine().begin() as conn:
        conn.execute(text(f"TRUNCATE {tables} RESTART IDENTITY CASCADE"))
    with db.session() as s:
        bootstrap.seed_roles(s)
    import shutil

    from wiretrack import config
    shutil.rmtree(config.MEDIA_DIR, ignore_errors=True)
    auth_routes.login_limiter.reset()
    auth_routes.sso_limiter.reset()
    oidc._discovery.clear()
    oidc._jwks.clear()
    oidc.transport = None
    yield


@pytest.fixture
def client():
    from fastapi.testclient import TestClient

    from wiretrack.main import app
    with TestClient(app, base_url="https://wt.example.com") as c:
        yield c


ADMIN_PASSWORD = "correct-horse-battery"


@pytest.fixture
def admin(client):
    """The global admin, signed in. Returns (headers, tokens)."""
    from wiretrack import bootstrap, db
    with db.session() as s:
        bootstrap.create_global_admin(s, "boss", ADMIN_PASSWORD, "boss@example.com")
    tokens = login(client, "boss", ADMIN_PASSWORD)
    return bearer(tokens), tokens


def login(client, username, password, device="Pixel 9", expect=200):
    r = client.post("/api/auth/login", json={"username": username, "password": password, "device_name": device,
                                             "platform": "android"})
    assert r.status_code == expect, r.text
    return r.json()


def bearer(tokens) -> dict:
    return {"Authorization": f"Bearer {tokens['access_token']}"}


def role_id(client, headers, name) -> str:
    return next(r["id"] for r in client.get("/api/roles", headers=headers).json() if r["name"] == name)


def make_user(client, headers, username, role="Technician", password="Sparky-Wires-42", **extra) -> dict:
    """Creates a user and signs them in past the forced password change. Returns their headers."""
    r = client.post("/api/users", headers=headers, json={"username": username, "role_id": role_id(client, headers, role),
                                                         "password": "Temp-pass-123!", **extra})
    assert r.status_code == 201, r.text
    t = login(client, username, "Temp-pass-123!")
    r = client.post("/api/me/password", headers=bearer(t), json={"current": "Temp-pass-123!", "new": password})
    assert r.status_code == 200, r.text
    return bearer(t)


def enable_2fa(client, headers):
    import pyotp
    secret = client.post("/api/me/2fa/setup", headers=headers).json()["secret"]
    r = client.post("/api/me/2fa/enable", headers=headers, json={"code": pyotp.TOTP(secret).now()})
    assert r.status_code == 200, r.text
    return secret, r.json()["recovery_codes"]


@pytest.fixture
def boss(client, admin):
    """The global admin with 2FA set up, so nothing is restricted. Returns headers."""
    headers, _ = admin
    enable_2fa(client, headers)
    return headers
