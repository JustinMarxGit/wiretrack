from pathlib import Path

from wiretrack import config
from wiretrack.changelog import CHANGELOG

ROOT = Path(__file__).resolve().parents[2]


def test_every_release_has_a_changelog_entry():
    assert CHANGELOG[0]["version"] == config.VERSION, "Add a changelog entry for this version"
    versions = [tuple(map(int, e["version"].split("."))) for e in CHANGELOG]
    assert versions == sorted(versions, reverse=True)


def test_migrations_match_the_models():
    """A model change without a migration fails here."""
    from alembic.autogenerate import compare_metadata
    from alembic.migration import MigrationContext

    from wiretrack import db
    from wiretrack.models import Base
    with db.engine().connect() as conn:
        diff = compare_metadata(MigrationContext.configure(conn, opts={"compare_type": True}), Base.metadata)
    assert diff == [], f"Write a migration: {diff}"


def test_scripts_are_executable():
    for f in ["ct/wiretrack.sh", "install/install.sh", "install/deploy.sh", "install/wiretrack-setup",
              "install/wiretrack-update", "install/wiretrack-backup"]:
        assert (ROOT / f).stat().st_mode & 0o111, f


def test_deploy_installs_every_unit_it_enables():
    """v0.2.0 enabled wiretrack-update.path without copying *.path files; the update rolled back."""
    import re
    deploy = (ROOT / "install/deploy.sh").read_text()
    units = {p.name for p in (ROOT / "install/systemd").iterdir()}
    copied_exts = set(re.findall(r'install/systemd/\*\.(\w+)', deploy))
    assert {u.rsplit(".", 1)[1] for u in units} <= copied_exts, f"deploy.sh doesn't copy: {units}"
    for enabled in re.findall(r'systemctl enable [^\n]*', deploy):
        for name in re.findall(r'(wiretrack[\w-]*\.(?:service|timer|path))', enabled):
            assert name in units, f"{name} is enabled but doesn't exist"
