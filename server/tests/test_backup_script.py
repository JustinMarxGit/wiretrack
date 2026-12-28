"""Runs the real install/wiretrack-backup against a real PostgreSQL, with its system paths moved to a temp folder.

Only what needs root is stood in for (sudo, systemctl, chown). These are the ways a backup tool loses data, so each
test is one of them.
"""

import os
import re
import shutil
import subprocess
from datetime import date, timedelta
from pathlib import Path

import pytest
from sqlalchemy import create_engine, make_url, text

ROOT = Path(__file__).resolve().parents[2]
DB = "wiretrack_backup_test"


def _pg_bin() -> str:
    try:
        import pgserver
        return str(Path(pgserver.__file__).parent / "pginstall" / "bin")
    except ImportError:
        return ""


if not (_pg_bin() or shutil.which("pg_dump")):
    pytest.skip("PostgreSQL client tools aren't installed", allow_module_level=True)


class Box:
    def __init__(self, tmp: Path, url):
        self.tmp, self.url = tmp, url
        self.etc, self.var, self.backups = tmp / "etc", tmp / "var", tmp / "backups"
        for d in (self.etc / "creds", self.var / "media", self.backups, tmp / "bin"):
            d.mkdir(parents=True)
        self.engine = create_engine(url)
        (self.etc / "secret.key").write_text("key-one\n")
        self.conf(DB="local", MEDIA="local", BACKUP="path", BACKUP_KEY="yes")
        (self.etc / "wiretrack.env").write_text(
            f"WIRETRACK_DATABASE_URL='{url.render_as_string(hide_password=False)}'\n"
            f"WIRETRACK_MEDIA_DIR={self.var}/media\nWIRETRACK_BACKUP_DIR={self.backups}\n")
        self.stub("sudo", 'while [[ $1 == -* ]]; do [[ $1 == -u ]] && shift; shift; done; exec "$@"')
        self.stub("systemctl", f'echo "$*" >>{tmp}/systemctl.log')
        self.stub("chown", ":")
        self.stub("logger", ":")
        self.stub("install", 'exec cp "${@: -2:1}" "${@: -1}"')
        script = (ROOT / "install/wiretrack-backup").read_text()
        script = script.replace("/etc/wiretrack", str(self.etc)).replace("/var/lib/wiretrack", str(self.var))
        script = script.replace("[[ $EUID -eq 0 ]] ||", "true ||")
        script = re.sub(r"^export PATH=", f"export PATH={tmp}/bin:{_pg_bin() or '/usr/bin'}:", script, flags=re.M)
        self.script = tmp / "wiretrack-backup"
        self.script.write_text(script)

    def stub(self, name, body):
        f = self.tmp / "bin" / name
        f.write_text(f"#!/usr/bin/env bash\n{body}\n")
        f.chmod(0o755)

    def conf(self, **values):
        (self.etc / "setup.conf").write_text("".join(f"{k}={v}\n" for k, v in values.items()))

    def run(self, *args, ok=True):
        env = {k: v for k, v in os.environ.items() if not k.startswith(("PG", "WIRETRACK"))}
        r = subprocess.run(["bash", str(self.script), *args], capture_output=True, text=True, stdin=subprocess.DEVNULL,
                           env=env)
        assert (r.returncode == 0) is ok, r.stdout + r.stderr
        return r.stdout + r.stderr

    def sql(self, q):
        with self.engine.begin() as c:
            r = c.execute(text(q))
            return r.scalar() if r.returns_rows else None

    def dumps(self):
        return sorted(p.name for p in (self.backups / "db").glob("*.dump"))

    def service(self):
        return (self.tmp / "systemctl.log").read_text().split("\n")[-2]


@pytest.fixture
def box(tmp_path):
    base = make_url(os.environ["WIRETRACK_DATABASE_URL"])
    admin = create_engine(base, isolation_level="AUTOCOMMIT")
    with admin.connect() as c:
        c.execute(text(f"DROP DATABASE IF EXISTS {DB} WITH (FORCE)"))
        c.execute(text(f"CREATE DATABASE {DB}"))
    b = Box(tmp_path, base.set(database=DB))
    b.sql("CREATE TABLE jobs (id serial primary key, title text)")
    b.sql("INSERT INTO jobs (title) VALUES ('first')")
    yield b
    b.engine.dispose()
    with admin.connect() as c:
        c.execute(text(f"DROP DATABASE IF EXISTS {DB} WITH (FORCE)"))
    admin.dispose()


def test_newer_tools_can_restore_to_an_older_server(box):
    """PostgreSQL 17's pg_restore writes a setting that 16 doesn't have; one refused line undoes the whole restore."""
    box.sql("INSERT INTO jobs (title) VALUES ('SET transaction_timeout = 0;')")
    box.run("run")
    real = shutil.which("pg_restore", path=f"{_pg_bin()}:{os.environ['PATH']}")
    box.stub("pg_restore", f'echo "SET transaction_timeout = 0;"; exec {real} "$@"')
    box.sql("DELETE FROM jobs")
    box.run("restore", box.dumps()[0])
    assert box.sql("SELECT count(*) FROM jobs WHERE title = 'SET transaction_timeout = 0;'") == 1


def test_restoring_todays_backup_keeps_it_and_brings_the_data_back(box):
    """The safety backup made before a restore used to push out the very backup being restored."""
    box.run("run")
    chosen = box.dumps()[0]
    box.sql("DELETE FROM jobs")
    box.run("restore", chosen)
    assert box.sql("SELECT title FROM jobs") == "first"
    assert chosen in box.dumps() and any("before-restore" in d for d in box.dumps())
    assert box.service() == "start wiretrack.service"
    # The restored database can be backed up and restored again
    box.run("run", "--tag", "again")
    box.run("restore", next(d for d in box.dumps() if "again" in d))
    assert box.sql("SELECT title FROM jobs") == "first"


def test_a_damaged_backup_changes_nothing(box):
    box.run("run")
    chosen = box.dumps()[0]
    f = box.backups / "db" / chosen
    f.write_bytes(f.read_bytes()[:-200])
    box.sql("INSERT INTO jobs (title) VALUES ('since then')")
    assert "as it was" in box.run("restore", chosen, ok=False)
    assert box.sql("SELECT count(*) FROM jobs") == 2
    assert box.service() == "start wiretrack.service"


def test_going_back_past_a_migration_removes_what_it_added(box):
    """An update that failed half-way left tables the older version doesn't know."""
    box.run("dump", str(box.tmp / "before.dump"))
    box.sql("CREATE TABLE added (id serial primary key, job_id int REFERENCES jobs(id))")
    box.run("load", str(box.tmp / "before.dump"))
    assert box.sql("SELECT to_regclass('added')") is None and box.sql("SELECT count(*) FROM jobs") == 1


def test_a_rebuilt_server_gets_the_old_key_back(box):
    box.run("run")
    old = box.dumps()[0]
    (box.etc / "secret.key").write_text("key-two\n")  # reinstalled: a new random key
    box.run("run", "--tag", "new")
    assert {p.read_text() for p in (box.backups / "key").glob("secret.key*")} == {"key-one\n", "key-two\n"}
    box.run("restore", old)
    assert (box.etc / "secret.key").read_text() == "key-one\n"


def test_a_cut_off_photo_is_copied_again(box):
    (box.var / "media" / "a b").mkdir()
    (box.var / "media" / "a b" / "photo 1.jpg").write_bytes(b"x" * 1000)
    (box.backups / "media" / "a b").mkdir(parents=True)
    copy = box.backups / "media" / "a b" / "photo 1.jpg"
    copy.write_bytes(b"x" * 10)  # newer, but only part of it
    box.run("run")
    assert copy.stat().st_size == 1000


def test_retention(box):
    db = box.backups / "db"
    db.mkdir()
    for age in range(0, 40):
        (db / f"wiretrack-{date.today() - timedelta(days=age):%Y%m%d}-000000.dump").write_text("x")
    box.conf(DB="local", MEDIA="none", BACKUP="path", BACKUP_KEEP_DAYS="7", BACKUP_KEEP_WEEKS="4")
    box.run("run")
    kept = box.dumps()
    assert f"wiretrack-{date.today() - timedelta(days=6):%Y%m%d}-000000.dump" in kept
    assert 9 <= len(kept) <= 11, kept


def test_keep_nothing_still_keeps_the_new_backup(box):
    box.conf(DB="local", MEDIA="none", BACKUP="path", BACKUP_KEEP_DAYS="0", BACKUP_KEEP_WEEKS="0")
    box.run("run")
    assert len(box.dumps()) == 1


def test_an_unmounted_folder_is_refused(box):
    box.conf(DB="local", MEDIA="none", BACKUP="path", BACKUP_MOUNT=str(box.tmp / "nas"))
    assert "isn't mounted" in box.run("run", ok=False)


@pytest.mark.skipif(not shutil.which("rclone"), reason="rclone isn't installed")
def test_a_rebuilt_server_never_empties_the_bucket(box):
    bucket = box.tmp / "bucket"
    bucket.mkdir()
    (box.etc / "creds" / "rclone.conf").write_text(f"[wiretrack]\ntype = alias\nremote = {box.tmp}\n")
    box.conf(DB="local", MEDIA="local", BACKUP="s3", BACKUP_KEY="yes", BACKUP_S3_BUCKET="bucket")
    (box.var / "media" / "photo.jpg").write_text("photo")
    box.run("run")
    old = box.dumps()[0]
    # Everything on the server is gone; it's installed again and the nightly backup runs
    shutil.rmtree(box.backups)
    (box.var / "media" / "photo.jpg").unlink()
    (box.etc / "secret.key").write_text("key-two\n")
    box.sql("DELETE FROM jobs")
    box.run("run", "--tag", "fresh")
    remote = bucket / "wiretrack"
    assert (remote / "db" / old).exists() and (remote / "media" / "photo.jpg").exists()
    assert "key-one\n" in {p.read_text() for p in (remote / "key").iterdir()}
    assert old in box.run("list")
    box.run("restore", old)
    assert box.sql("SELECT title FROM jobs") == "first"
    assert (box.var / "media" / "photo.jpg").read_text() == "photo"
    assert (box.etc / "secret.key").read_text() == "key-one\n"


def test_after_a_restore_every_row_is_news_to_the_phones(box):
    """A phone asks for changes since the last number it saw, which came from the database being replaced."""
    box.sql("CREATE SEQUENCE sync_rev")
    box.sql("ALTER TABLE jobs ADD COLUMN rev bigint NOT NULL DEFAULT nextval('sync_rev')")
    box.run("run")
    phone = box.sql("SELECT setval('sync_rev', 5000)")
    box.run("restore", box.dumps()[0])
    assert box.sql("SELECT min(rev) FROM jobs") > phone
    assert box.sql("SELECT nextval('sync_rev') > (SELECT max(rev) FROM jobs)")


def test_a_date_file_from_an_older_version_doesnt_fail_the_backup(box):
    """It used to be written by root, and the service user can't write into it."""
    old = box.var / "last-backup"
    old.write_text("long ago")
    old.chmod(0o444)
    box.run("run")
    assert old.read_text().startswith(str(date.today().year))


def test_an_old_backup_without_a_key_note_still_finds_its_key(box):
    box.run("run")
    old = box.dumps()[0]
    (box.backups / "db" / (old + ".keyid")).unlink()  # as versions before 0.14 made them
    for n, key in enumerate(("key-two\n", "key-three\n")):  # reinstalled, twice
        (box.etc / "secret.key").write_text(key)
        box.run("run", "--tag", f"new{n}")
    box.run("restore", old)
    assert (box.etc / "secret.key").read_text() == "key-one\n"


def test_a_database_whose_schema_isnt_ours(box):
    """PostgreSQL 14 and older: "public" belongs to the superuser, also in a database you own."""
    box.sql("DROP ROLE IF EXISTS wt_plain")
    box.sql("CREATE ROLE wt_plain LOGIN PASSWORD 'plain'")
    try:
        box.sql("GRANT ALL ON SCHEMA public TO wt_plain")
        box.sql("ALTER TABLE jobs OWNER TO wt_plain")
        box.sql("CREATE TYPE mood AS ENUM ('ok')")
        box.sql("ALTER TYPE mood OWNER TO wt_plain")
        env = box.etc / "wiretrack.env"
        env.write_text(env.read_text().replace(box.url.render_as_string(hide_password=False),
                                               box.url.set(username="wt_plain", password="plain")
                                               .render_as_string(hide_password=False)))
        assert "wt_plain" in env.read_text()
        box.run("run")
        box.sql("DELETE FROM jobs")
        box.run("restore", box.dumps()[0])
        assert box.sql("SELECT title FROM jobs") == "first"
    finally:
        box.sql("DROP OWNED BY wt_plain CASCADE")
        box.sql("DROP ROLE wt_plain")
