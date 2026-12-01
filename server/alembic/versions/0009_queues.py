"""team queues: a ticket can sit in one queue, whose members see it and can take it

Revision ID: 0009
Revises: 0008
"""
import sqlalchemy as sa
from alembic import op

revision = '0009'
down_revision = '0008'
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table('queues',
    sa.Column('id', sa.UUID(), nullable=False),
    sa.Column('name', sa.String(length=60), nullable=False),
    sa.Column('description', sa.Text(), server_default='', nullable=False),
    sa.Column('color', sa.String(length=7), server_default='#1565C0', nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), server_default=sa.text('now()'), nullable=False),
    sa.PrimaryKeyConstraint('id'),
    sa.UniqueConstraint('name')
    )
    op.create_table('queue_members',
    sa.Column('queue_id', sa.UUID(), nullable=False),
    sa.Column('user_id', sa.UUID(), nullable=False),
    sa.ForeignKeyConstraint(['queue_id'], ['queues.id'], ondelete='CASCADE'),
    sa.ForeignKeyConstraint(['user_id'], ['users.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('queue_id', 'user_id')
    )
    op.add_column('tickets', sa.Column('queue_id', sa.UUID(), nullable=True))
    op.create_foreign_key('tickets_queue_id_fkey', 'tickets', 'queues', ['queue_id'], ['id'], ondelete='SET NULL')
    op.create_index(op.f('ix_tickets_queue_id'), 'tickets', ['queue_id'], unique=False)


def downgrade() -> None:
    op.drop_index(op.f('ix_tickets_queue_id'), table_name='tickets')
    op.drop_constraint('tickets_queue_id_fkey', 'tickets', type_='foreignkey')
    op.drop_column('tickets', 'queue_id')
    op.drop_table('queue_members')
    op.drop_table('queues')
