"""time entries, site visits, personal preferences

Revision ID: 0005
Revises: 0004
"""
import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = '0005'
down_revision = '0004'
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column('users', sa.Column('prefs', postgresql.JSONB(astext_type=sa.Text()),
                                     server_default=sa.text("'{}'::jsonb"), nullable=False))
    op.create_table('site_visits',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('user_id', sa.UUID(), nullable=False),
    sa.Column('site_id', sa.UUID(), nullable=False),
    sa.Column('entered_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('left_at', sa.DateTime(timezone=True), nullable=True),
    sa.Column('source', sa.String(length=10), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=sa.text('now()'), nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=sa.text("nextval('sync_rev')"), nullable=False),
    sa.ForeignKeyConstraint(['site_id'], ['sites.id'], ondelete='CASCADE'),
    sa.ForeignKeyConstraint(['user_id'], ['users.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('id')
    )
    for col in ('user_id', 'site_id', 'entered_at', 'rev'):
        op.create_index(op.f(f'ix_site_visits_{col}'), 'site_visits', [col], unique=False)
    op.create_table('time_entries',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('user_id', sa.UUID(), nullable=False),
    sa.Column('ticket_id', sa.UUID(), nullable=True),
    sa.Column('site_id', sa.UUID(), nullable=True),
    sa.Column('started_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('ended_at', sa.DateTime(timezone=True), nullable=True),
    sa.Column('note', sa.Text(), nullable=False),
    sa.Column('source', sa.String(length=10), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=sa.text('now()'), nullable=False),
    sa.Column('updated_at', sa.DateTime(timezone=True), server_default=sa.text('now()'), nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=sa.text("nextval('sync_rev')"), nullable=False),
    sa.ForeignKeyConstraint(['site_id'], ['sites.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['ticket_id'], ['tickets.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['user_id'], ['users.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('id')
    )
    for col in ('user_id', 'ticket_id', 'site_id', 'started_at', 'rev'):
        op.create_index(op.f(f'ix_time_entries_{col}'), 'time_entries', [col], unique=False)
    for table in ("site_visits", "time_entries"):
        op.execute(f"CREATE TRIGGER {table}_rev BEFORE UPDATE ON {table} FOR EACH ROW EXECUTE FUNCTION bump_rev()")


def downgrade() -> None:
    for table in ("site_visits", "time_entries"):
        op.execute(f"DROP TRIGGER IF EXISTS {table}_rev ON {table}")
    for col in ('user_id', 'ticket_id', 'site_id', 'started_at', 'rev'):
        op.drop_index(op.f(f'ix_time_entries_{col}'), table_name='time_entries')
    op.drop_table('time_entries')
    for col in ('user_id', 'site_id', 'entered_at', 'rev'):
        op.drop_index(op.f(f'ix_site_visits_{col}'), table_name='site_visits')
    op.drop_table('site_visits')
    op.drop_column('users', 'prefs')
