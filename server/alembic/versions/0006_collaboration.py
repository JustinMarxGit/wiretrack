"""working together on tickets: history, links, followers, inbox, templates, recurring tickets

Revision ID: 0006
Revises: 0005
"""
import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = '0006'
down_revision = '0005'
branch_labels = None
depends_on = None

REV = sa.text("nextval('sync_rev')")
NOW = sa.text('now()')
SYNCED = ("ticket_events", "ticket_links", "notifications", "ticket_templates", "recurring_tickets", "todos")


def upgrade() -> None:
    op.add_column('tickets', sa.Column('due_time', sa.Time(), nullable=True))
    op.add_column('notes', sa.Column('item_id', sa.UUID(), nullable=True))
    op.create_foreign_key('notes_item_id_fkey', 'notes', 'items', ['item_id'], ['id'], ondelete='SET NULL')
    op.create_index(op.f('ix_notes_item_id'), 'notes', ['item_id'], unique=False)
    op.add_column('tickets', sa.Column('absorbed_into_id', sa.UUID(), nullable=True))
    op.create_foreign_key('tickets_absorbed_into_id_fkey', 'tickets', 'tickets', ['absorbed_into_id'], ['id'],
                          ondelete='SET NULL')
    op.create_index(op.f('ix_tickets_absorbed_into_id'), 'tickets', ['absorbed_into_id'], unique=False)

    op.create_table('ticket_events',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('ticket_id', sa.UUID(), nullable=False),
    sa.Column('actor_id', sa.UUID(), nullable=True),
    sa.Column('actor_name', sa.String(length=100), nullable=False),
    sa.Column('action', sa.String(length=40), nullable=False),
    sa.Column('details', postgresql.JSONB(astext_type=sa.Text()), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=REV, nullable=False),
    sa.ForeignKeyConstraint(['actor_id'], ['users.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['ticket_id'], ['tickets.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('id')
    )
    op.create_index(op.f('ix_ticket_events_ticket_id'), 'ticket_events', ['ticket_id'], unique=False)
    op.create_index(op.f('ix_ticket_events_rev'), 'ticket_events', ['rev'], unique=False)

    op.create_table('ticket_links',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('from_id', sa.UUID(), nullable=False),
    sa.Column('to_id', sa.UUID(), nullable=False),
    sa.Column('kind', sa.String(length=20), nullable=False),
    sa.Column('created_by', sa.UUID(), nullable=True),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=REV, nullable=False),
    sa.ForeignKeyConstraint(['created_by'], ['users.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['from_id'], ['tickets.id'], ondelete='CASCADE'),
    sa.ForeignKeyConstraint(['to_id'], ['tickets.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('id'),
    sa.UniqueConstraint('from_id', 'to_id')
    )
    op.create_index(op.f('ix_ticket_links_from_id'), 'ticket_links', ['from_id'], unique=False)
    op.create_index(op.f('ix_ticket_links_to_id'), 'ticket_links', ['to_id'], unique=False)
    op.create_index(op.f('ix_ticket_links_rev'), 'ticket_links', ['rev'], unique=False)

    op.create_table('ticket_followers',
    sa.Column('ticket_id', sa.UUID(), nullable=False),
    sa.Column('user_id', sa.UUID(), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.ForeignKeyConstraint(['ticket_id'], ['tickets.id'], ondelete='CASCADE'),
    sa.ForeignKeyConstraint(['user_id'], ['users.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('ticket_id', 'user_id')
    )
    op.create_index(op.f('ix_ticket_followers_user_id'), 'ticket_followers', ['user_id'], unique=False)

    op.create_table('notifications',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('user_id', sa.UUID(), nullable=False),
    sa.Column('ticket_id', sa.UUID(), nullable=True),
    sa.Column('kind', sa.String(length=20), nullable=False),
    sa.Column('title', sa.String(length=300), nullable=False),
    sa.Column('body', sa.Text(), nullable=False),
    sa.Column('actor_name', sa.String(length=100), nullable=False),
    sa.Column('dedupe_key', sa.String(length=200), nullable=True),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('read_at', sa.DateTime(timezone=True), nullable=True),
    sa.Column('rev', sa.BigInteger(), server_default=REV, nullable=False),
    sa.ForeignKeyConstraint(['ticket_id'], ['tickets.id'], ondelete='CASCADE'),
    sa.ForeignKeyConstraint(['user_id'], ['users.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('id'),
    sa.UniqueConstraint('dedupe_key')
    )
    op.create_index(op.f('ix_notifications_user_id'), 'notifications', ['user_id'], unique=False)
    op.create_index(op.f('ix_notifications_ticket_id'), 'notifications', ['ticket_id'], unique=False)
    op.create_index(op.f('ix_notifications_rev'), 'notifications', ['rev'], unique=False)

    op.create_table('ticket_templates',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('name', sa.String(length=100), nullable=False),
    sa.Column('title', sa.String(length=200), nullable=False),
    sa.Column('description', sa.Text(), nullable=False),
    sa.Column('priority', sa.String(length=10), nullable=False),
    sa.Column('tags', postgresql.JSONB(astext_type=sa.Text()), nullable=False),
    sa.Column('created_by', sa.UUID(), nullable=True),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('updated_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=REV, nullable=False),
    sa.ForeignKeyConstraint(['created_by'], ['users.id'], ondelete='SET NULL'),
    sa.PrimaryKeyConstraint('id')
    )
    op.create_index(op.f('ix_ticket_templates_rev'), 'ticket_templates', ['rev'], unique=False)

    op.create_table('recurring_tickets',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('name', sa.String(length=100), nullable=False),
    sa.Column('title', sa.String(length=200), nullable=False),
    sa.Column('description', sa.Text(), nullable=False),
    sa.Column('priority', sa.String(length=10), nullable=False),
    sa.Column('tags', postgresql.JSONB(astext_type=sa.Text()), nullable=False),
    sa.Column('site_id', sa.UUID(), nullable=True),
    sa.Column('assignee_id', sa.UUID(), nullable=True),
    sa.Column('every', sa.Integer(), nullable=False),
    sa.Column('unit', sa.String(length=10), nullable=False),
    sa.Column('next_on', sa.Date(), nullable=False),
    sa.Column('active', sa.Boolean(), nullable=False),
    sa.Column('last_ticket_id', sa.UUID(), nullable=True),
    sa.Column('created_by', sa.UUID(), nullable=True),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=REV, nullable=False),
    sa.ForeignKeyConstraint(['assignee_id'], ['users.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['created_by'], ['users.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['last_ticket_id'], ['tickets.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['site_id'], ['sites.id'], ondelete='SET NULL'),
    sa.PrimaryKeyConstraint('id')
    )
    op.create_index(op.f('ix_recurring_tickets_next_on'), 'recurring_tickets', ['next_on'], unique=False)
    op.create_index(op.f('ix_recurring_tickets_rev'), 'recurring_tickets', ['rev'], unique=False)

    op.create_table('todos',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('user_id', sa.UUID(), nullable=False),
    sa.Column('title', sa.String(length=200), nullable=False),
    sa.Column('note', sa.Text(), nullable=False),
    sa.Column('day', sa.Date(), nullable=True),
    sa.Column('start_time', sa.Time(), nullable=True),
    sa.Column('duration_min', sa.Integer(), nullable=True),
    sa.Column('position', sa.Integer(), nullable=False),
    sa.Column('site_id', sa.UUID(), nullable=True),
    sa.Column('ticket_id', sa.UUID(), nullable=True),
    sa.Column('done_at', sa.DateTime(timezone=True), nullable=True),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('updated_at', sa.DateTime(timezone=True), server_default=NOW, nullable=False),
    sa.Column('rev', sa.BigInteger(), server_default=REV, nullable=False),
    sa.ForeignKeyConstraint(['site_id'], ['sites.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['ticket_id'], ['tickets.id'], ondelete='SET NULL'),
    sa.ForeignKeyConstraint(['user_id'], ['users.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('id')
    )
    for col in ('user_id', 'day', 'site_id', 'ticket_id', 'rev'):
        op.create_index(op.f(f'ix_todos_{col}'), 'todos', [col], unique=False)

    for table in SYNCED:
        op.execute(f"CREATE TRIGGER {table}_rev BEFORE UPDATE ON {table} FOR EACH ROW EXECUTE FUNCTION bump_rev()")


def downgrade() -> None:
    for table in SYNCED:
        op.execute(f"DROP TRIGGER IF EXISTS {table}_rev ON {table}")
    op.drop_table('todos')
    op.drop_table('recurring_tickets')
    op.drop_table('ticket_templates')
    op.drop_table('notifications')
    op.drop_table('ticket_followers')
    op.drop_table('ticket_links')
    op.drop_table('ticket_events')
    op.drop_index(op.f('ix_tickets_absorbed_into_id'), table_name='tickets')
    op.drop_constraint('tickets_absorbed_into_id_fkey', 'tickets', type_='foreignkey')
    op.drop_column('tickets', 'absorbed_into_id')
    op.drop_column('tickets', 'due_time')
    op.drop_index(op.f('ix_notes_item_id'), table_name='notes')
    op.drop_constraint('notes_item_id_fkey', 'notes', type_='foreignkey')
    op.drop_column('notes', 'item_id')
