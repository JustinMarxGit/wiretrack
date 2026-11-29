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
