"""changes that commit late still reach the phones; recurring tickets remember their day of the month

Revision ID: 0011
Revises: 0010
"""
import sqlalchemy as sa
from alembic import op

revision = '0011'
down_revision = '0010'
branch_labels = None
depends_on = None


def _tables() -> list[str]:
    return [r[0] for r in op.get_bind().execute(sa.text(
        "SELECT table_name FROM information_schema.columns WHERE table_schema = current_schema() "
        "AND column_name = 'rev' ORDER BY 1"))]


def _triggers(when: str) -> None:
    for table in _tables():
        op.execute(f"DROP TRIGGER IF EXISTS {table}_rev ON {table}")
        op.execute(f"CREATE TRIGGER {table}_rev BEFORE {when} ON {table} FOR EACH ROW EXECUTE FUNCTION bump_rev()")


def upgrade() -> None:
    # Before its first new rev, a transaction locks a key holding the sequence's value at that moment (every rev it
    # gets is higher). The sync reads those locks to see from which rev on something may still be on its way: see
    # ceiling() in api/sync.py. The lock is shared, so nobody waits for anybody. 1465143894 is REV_LOCK there.
    op.execute("""
        CREATE OR REPLACE FUNCTION bump_rev() RETURNS trigger AS $$
        DECLARE
            started bigint;
        BEGIN
            IF coalesce(current_setting('wiretrack.rev_locked', true), '') = '' THEN
                SELECT last_value INTO started FROM sync_rev;
                PERFORM pg_advisory_xact_lock_shared((1465143894::bigint << 32) | (started & 4294967295));
                PERFORM set_config('wiretrack.rev_locked', '1', true);
            END IF;
            NEW.rev := nextval('sync_rev');
            RETURN NEW;
        END $$ LANGUAGE plpgsql
    """)
    _triggers("INSERT OR UPDATE")
    op.add_column('recurring_tickets', sa.Column('anchor_day', sa.Integer(), nullable=True))
    op.execute("UPDATE recurring_tickets SET anchor_day = extract(day FROM next_on)")


def downgrade() -> None:
    op.drop_column('recurring_tickets', 'anchor_day')
    op.execute("""
        CREATE OR REPLACE FUNCTION bump_rev() RETURNS trigger AS $$
        BEGIN
            NEW.rev := nextval('sync_rev');
            RETURN NEW;
        END $$ LANGUAGE plpgsql
    """)
    # New rows get their rev from the column's default again
    for table in _tables():
        op.execute(f"DROP TRIGGER IF EXISTS {table}_rev ON {table}")
        if table != 'tombstones':
            op.execute(f"CREATE TRIGGER {table}_rev BEFORE UPDATE ON {table} FOR EACH ROW EXECUTE FUNCTION bump_rev()")
