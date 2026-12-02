"""a sign-in provider whose email addresses are trusted even without email_verified (NetBird's built-in one)

Revision ID: 0010
Revises: 0009
"""
import sqlalchemy as sa
from alembic import op

revision = '0010'
down_revision = '0009'
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column('oidc_providers', sa.Column('trust_email', sa.Boolean(), nullable=False, server_default=sa.false()))


def downgrade() -> None:
    op.drop_column('oidc_providers', 'trust_email')
