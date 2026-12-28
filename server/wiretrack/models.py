"""Database tables. Every change here needs an Alembic migration (server/alembic/versions)."""

import uuid
from datetime import date, datetime, time

from sqlalchemy import (
    BigInteger,
    Boolean,
    Date,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    Sequence,
    String,
    Text,
    Time,
    UniqueConstraint,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB, UUID
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column, relationship


class Base(DeclarativeBase):
    type_annotation_map = {dict: JSONB, list: JSONB}


def _uuid() -> Mapped[uuid.UUID]:
    return mapped_column(UUID(as_uuid=True), primary_key=True, default=uuid.uuid4)


def _now() -> Mapped[datetime]:
    return mapped_column(DateTime(timezone=True), server_default=func.now(), nullable=False)


class Setting(Base):
    """Server-wide settings as JSON values (sign-in policy, defaults…)."""
    __tablename__ = "settings"
    key: Mapped[str] = mapped_column(String(64), primary_key=True)
    value: Mapped[dict] = mapped_column(nullable=False)


class Role(Base):
    __tablename__ = "roles"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(64), unique=True, nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    permissions: Mapped[list] = mapped_column(nullable=False, default=list)
    require_2fa: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    builtin: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    created_at: Mapped[datetime] = _now()


class User(Base):
    __tablename__ = "users"
    id: Mapped[uuid.UUID] = _uuid()
    username: Mapped[str] = mapped_column(String(32), unique=True, nullable=False)
    display_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    email: Mapped[str | None] = mapped_column(String(254), unique=True)
    # None for accounts that only sign in through SSO
    password_hash: Mapped[str | None] = mapped_column(String(255))
    role_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("roles.id"), nullable=False)
    # The one account wiretrack-setup creates: all permissions, can't be removed or demoted
    is_global_admin: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    disabled: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    must_change_password: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    totp_secret: Mapped[str | None] = mapped_column(Text)  # vault-encrypted
    totp_enabled: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    totp_last_step: Mapped[int] = mapped_column(Integer, default=0, nullable=False)  # stops code replay
    recovery_codes: Mapped[list] = mapped_column(nullable=False, default=list)  # sha256 hex of unused codes
    failed_logins: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    locked_until: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    # Set when the account came from an SSO group mapping, so losing the group removes access
    managed_by_provider_id: Mapped[uuid.UUID | None] = mapped_column(
        ForeignKey("oidc_providers.id", ondelete="SET NULL"))
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    last_login_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    password_changed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    # The person's own look (colours, fonts, layout), saved filters and app choices; follows them to every phone
    prefs: Mapped[dict] = mapped_column(nullable=False, default=dict, server_default=text("'{}'::jsonb"))
    # What they want to be told about (see notifyprefs.py); missing keys mean the defaults
    notify_prefs: Mapped[dict] = mapped_column(nullable=False, default=dict, server_default=text("'{}'::jsonb"))

    role: Mapped[Role] = relationship(lazy="selectin")


class Device(Base):
    """One signed-in app or browser. Revoking it ends its tokens; wipe also clears its offline data."""
    __tablename__ = "devices"
    id: Mapped[uuid.UUID] = _uuid()
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    platform: Mapped[str] = mapped_column(String(20), default="", nullable=False)  # android, web, cli
    method: Mapped[str] = mapped_column(String(20), default="password", nullable=False)  # password, sso
    provider_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("oidc_providers.id", ondelete="CASCADE"))
    # Encrypted refresh token from the identity provider, used to re-check the account at refresh
    idp_refresh_token: Mapped[str | None] = mapped_column(Text)
    idp_checked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    # Reasons the device may only do a limited set of things: password_change, mfa_setup
    restrictions: Mapped[list] = mapped_column(nullable=False, default=list)
    created_at: Mapped[datetime] = _now()
    last_seen_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    last_ip: Mapped[str] = mapped_column(String(64), default="", nullable=False)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    revoke_reason: Mapped[str] = mapped_column(String(64), default="", nullable=False)
    wipe: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)

    user: Mapped[User] = relationship(lazy="selectin")


class Token(Base):
    """Access and refresh tokens. Only the SHA-256 of a token is stored."""
    __tablename__ = "tokens"
    hash: Mapped[str] = mapped_column(String(64), primary_key=True)
    device_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"), nullable=False,
                                                 index=True)
    kind: Mapped[str] = mapped_column(String(10), nullable=False)  # access, refresh
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    used_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))  # refresh tokens work once
    created_at: Mapped[datetime] = _now()


class LoginChallenge(Base):
    """Short-lived ticket between "password OK" and "2FA code OK"."""
    __tablename__ = "login_challenges"
    hash: Mapped[str] = mapped_column(String(64), primary_key=True)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    device_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    platform: Mapped[str] = mapped_column(String(20), default="", nullable=False)
    attempts: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)


class OidcProvider(Base):
    __tablename__ = "oidc_providers"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(64), unique=True, nullable=False)  # button text
    preset: Mapped[str] = mapped_column(String(20), default="generic", nullable=False)
    issuer: Mapped[str] = mapped_column(String(500), nullable=False)
    client_id: Mapped[str] = mapped_column(String(255), nullable=False)
    client_secret: Mapped[str | None] = mapped_column(Text)  # vault-encrypted; None for public clients
    scopes: Mapped[str] = mapped_column(String(500), default="openid profile email", nullable=False)
    # precreated: only accounts an admin made; groups: by IdP group; request: unknown people ask for access
    admission: Mapped[str] = mapped_column(String(20), default="precreated", nullable=False)
    groups_claim: Mapped[str] = mapped_column(String(200), default="groups", nullable=False)
    group_roles: Mapped[dict] = mapped_column(nullable=False, default=dict)  # {"idp-group": "<role uuid>"}
    link_by_email: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)
    # Treat its email addresses as checked even without email_verified (some, like NetBird's built-in one, don't
    # send it). Only for a provider where people can't choose their own address.
    trust_email: Mapped[bool] = mapped_column(Boolean, default=False, server_default=text("false"), nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)
    created_at: Mapped[datetime] = _now()


class IdentityLink(Base):
    __tablename__ = "identity_links"
    __table_args__ = (UniqueConstraint("provider_id", "subject"), UniqueConstraint("provider_id", "user_id"))
    id: Mapped[uuid.UUID] = _uuid()
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    provider_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("oidc_providers.id", ondelete="CASCADE"), nullable=False)
    subject: Mapped[str] = mapped_column(String(255), nullable=False)
    email: Mapped[str] = mapped_column(String(254), default="", nullable=False)
    created_at: Mapped[datetime] = _now()
    last_login_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class OidcFlow(Base):
    """One SSO sign-in in progress: browser → identity provider → us → the app."""
    __tablename__ = "oidc_flows"
    state: Mapped[str] = mapped_column(String(64), primary_key=True)
    provider_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("oidc_providers.id", ondelete="CASCADE"), nullable=False)
    nonce: Mapped[str] = mapped_column(String(64), nullable=False)
    idp_verifier: Mapped[str] = mapped_column(String(128), nullable=False)
    app_redirect: Mapped[str] = mapped_column(String(500), nullable=False)
    app_challenge: Mapped[str] = mapped_column(String(128), nullable=False)
    app_state: Mapped[str] = mapped_column(String(200), default="", nullable=False)
    device_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    platform: Mapped[str] = mapped_column(String(20), default="", nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    # Filled in once the identity provider sent the person back
    code_hash: Mapped[str | None] = mapped_column(String(64), unique=True)
    user_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    idp_refresh_token: Mapped[str | None] = mapped_column(Text)


class AccessRequest(Base):
    __tablename__ = "access_requests"
    __table_args__ = (Index("one_open_request", "provider_id", "subject", unique=True,
                            postgresql_where=text("status = 'pending'")),)
    id: Mapped[uuid.UUID] = _uuid()
    provider_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("oidc_providers.id", ondelete="CASCADE"), nullable=False)
    subject: Mapped[str] = mapped_column(String(255), nullable=False)
    email: Mapped[str] = mapped_column(String(254), default="", nullable=False)
    email_verified: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    name: Mapped[str] = mapped_column(String(200), default="", nullable=False)
    preferred_username: Mapped[str] = mapped_column(String(200), default="", nullable=False)
    groups: Mapped[list] = mapped_column(nullable=False, default=list)
    status: Mapped[str] = mapped_column(String(10), default="pending", nullable=False)  # pending/approved/denied
    created_at: Mapped[datetime] = _now()
    last_attempt_at: Mapped[datetime] = _now()
    decided_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    decided_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    user_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))


class AuditEntry(Base):
    __tablename__ = "audit_log"
    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    at: Mapped[datetime] = _now()
    actor_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"), index=True)
    actor_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)  # kept if the user is deleted
    action: Mapped[str] = mapped_column(String(64), nullable=False, index=True)
    success: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)
    target_type: Mapped[str] = mapped_column(String(32), default="", nullable=False)
    target_id: Mapped[str] = mapped_column(String(64), default="", nullable=False)
    ip: Mapped[str] = mapped_column(String(64), default="", nullable=False)
    device: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    details: Mapped[dict] = mapped_column(nullable=False, default=dict)


# Work: sites, tickets, notes, media ------------------------------------------------------------
#
# Every row the phone keeps a copy of carries `rev`, a number from one shared sequence that a
# trigger bumps on every insert and update. The app asks for "everything changed since rev N".
# A new table with a rev needs that trigger in its migration (BEFORE INSERT OR UPDATE ... bump_rev(), as in 0011).

SYNC_REV = Sequence("sync_rev", metadata=Base.metadata)


def _rev() -> Mapped[int]:
    return mapped_column(BigInteger, SYNC_REV, server_default=SYNC_REV.next_value(), nullable=False, index=True)


class Site(Base):
    """A work location. Tickets and installed items belong to one."""
    __tablename__ = "sites"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(200), nullable=False)
    address: Mapped[str] = mapped_column(Text, default="", nullable=False)
    customer_name: Mapped[str] = mapped_column(String(200), default="", nullable=False)
    customer_phone: Mapped[str] = mapped_column(String(50), default="", nullable=False)
    notes: Mapped[str] = mapped_column(Text, default="", nullable=False)
    latitude: Mapped[float | None] = mapped_column(Float)
    longitude: Mapped[float | None] = mapped_column(Float)
    radius_m: Mapped[int] = mapped_column(Integer, default=100, nullable=False)  # "on site" within this distance
    archived: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class TicketCounter(Base):
    """Last ticket number used per day: 20261129-1, 20261129-2, …"""
    __tablename__ = "ticket_counters"
    day: Mapped[date] = mapped_column(Date, primary_key=True)
    last: Mapped[int] = mapped_column(Integer, nullable=False)


class Ticket(Base):
    __tablename__ = "tickets"
    __table_args__ = (UniqueConstraint("day", "seq"),)
    id: Mapped[uuid.UUID] = _uuid()
    number: Mapped[str] = mapped_column(String(20), unique=True, nullable=False)
    day: Mapped[date] = mapped_column(Date, nullable=False)
    seq: Mapped[int] = mapped_column(Integer, nullable=False)
    title: Mapped[str] = mapped_column(String(200), nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    status: Mapped[str] = mapped_column(String(40), default="open", nullable=False, index=True)
    priority: Mapped[str] = mapped_column(String(10), default="normal", nullable=False)  # low/normal/high/urgent
    site_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("sites.id", ondelete="SET NULL"), index=True)
    assignee_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"), index=True)
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    due_date: Mapped[date | None] = mapped_column(Date)
    due_time: Mapped[time | None] = mapped_column(Time)
    tags: Mapped[list] = mapped_column(nullable=False, default=list)
    # Closed by being absorbed into another ticket at the same site; it otherwise stays as it was
    absorbed_into_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="SET NULL"),
                                                               index=True)
    # The team queue it's waiting in (e.g. Accounts, to invoice); its members see it and can take it
    queue_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("queues.id", ondelete="SET NULL"), index=True)
    # The job report as edited for the customer (texts, which notes, photos and parts); None = as the ticket is
    jobcard: Mapped[dict | None] = mapped_column()
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    closed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    rev: Mapped[int] = _rev()


class Queue(Base):
    """A team's queue (Accounts, Office, Stores): tickets wait here for whoever in it picks them up."""
    __tablename__ = "queues"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(60), unique=True, nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", server_default="", nullable=False)
    color: Mapped[str] = mapped_column(String(7), default="#1565C0", server_default="#1565C0", nullable=False)
    created_at: Mapped[datetime] = _now()


class QueueMember(Base):
    __tablename__ = "queue_members"
    queue_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("queues.id", ondelete="CASCADE"), primary_key=True)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)


class Note(Base):
    __tablename__ = "notes"
    id: Mapped[uuid.UUID] = _uuid()
    ticket_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), nullable=False,
                                                 index=True)
    author_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    body: Mapped[str] = mapped_column(Text, nullable=False)
    # internal: only WireTrack users see it; external: meant for the customer (not used yet)
    visibility: Mapped[str] = mapped_column(String(10), default="internal", nullable=False)
    # Written when a part was added to or installed on the ticket: the note says which part
    item_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("items.id", ondelete="SET NULL"), index=True)
    created_at: Mapped[datetime] = _now()
    edited_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    rev: Mapped[int] = _rev()


class Media(Base):
    """A photo or video. Files live in WIRETRACK_MEDIA_DIR (often the NAS); only the path is stored."""
    __tablename__ = "media"
    id: Mapped[uuid.UUID] = _uuid()
    ticket_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), index=True)
    site_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("sites.id", ondelete="CASCADE"), index=True)
    item_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("items.id", ondelete="CASCADE"), index=True)
    kind: Mapped[str] = mapped_column(String(10), nullable=False)  # photo, video
    content_type: Mapped[str] = mapped_column(String(100), nullable=False)
    size: Mapped[int] = mapped_column(BigInteger, nullable=False)
    path: Mapped[str] = mapped_column(String(300), nullable=False)
    thumb_path: Mapped[str | None] = mapped_column(String(300))
    width: Mapped[int | None] = mapped_column(Integer)
    height: Mapped[int | None] = mapped_column(Integer)
    duration_ms: Mapped[int | None] = mapped_column(Integer)
    caption: Mapped[str] = mapped_column(Text, default="", nullable=False)
    taken_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    latitude: Mapped[float | None] = mapped_column(Float)
    longitude: Mapped[float | None] = mapped_column(Float)
    uploaded_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class Tombstone(Base):
    """A deleted row, so phones learn about the deletion at their next sync."""
    __tablename__ = "tombstones"
    rev: Mapped[int] = _rev()
    table: Mapped[str] = mapped_column(String(40), primary_key=True)
    row_id: Mapped[uuid.UUID] = mapped_column(UUID(as_uuid=True), primary_key=True)
    deleted_at: Mapped[datetime] = _now()


# Inventory ---------------------------------------------------------------------------------------

class Category(Base):
    """A kind of item (Solar › Inverters). Its fields are extra details every item in it gets."""
    __tablename__ = "categories"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    parent_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("categories.id", ondelete="SET NULL"), index=True)
    # [{"key": "kw", "label": "Power (kW)", "type": "number|text|choice|yes_no|date", "options": [...]}]
    fields: Mapped[list] = mapped_column(nullable=False, default=list)
    # Checklist templates every new item in this category starts with
    checklists: Mapped[list] = mapped_column(nullable=False, default=list)
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class StockPlace(Base):
    """Where stock waits to be used: a warehouse, a van, a shelf."""
    __tablename__ = "stock_places"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    kind: Mapped[str] = mapped_column(String(20), default="store", nullable=False)  # store, vehicle, other
    archived: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class Item(Base):
    """One inventory entry: a single device (often with a serial) or a quantity of stock (100 m of cable).

    Where it is: in stock at a stock place, allocated to a ticket, or installed at a site.
    Using part of a quantity splits it: the used part becomes its own entry (parent_id points back).
    """
    __tablename__ = "items"
    __table_args__ = (Index("items_serial_unique", "serial", unique=True, postgresql_where=text("serial IS NOT NULL")),)
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(200), nullable=False)
    category_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("categories.id", ondelete="SET NULL"), index=True)
    manufacturer: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    model: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    part_number: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    serial: Mapped[str | None] = mapped_column(String(100))
    quantity: Mapped[float] = mapped_column(Float, default=1, nullable=False)
    unit: Mapped[str] = mapped_column(String(20), default="pcs", nullable=False)
    # in_stock, allocated, installed, removed, faulty, returned
    status: Mapped[str] = mapped_column(String(20), default="in_stock", nullable=False, index=True)
    stock_place_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("stock_places.id", ondelete="SET NULL"),
                                                             index=True)
    site_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("sites.id", ondelete="SET NULL"), index=True)
    ticket_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="SET NULL"), index=True)
    install_location: Mapped[str] = mapped_column(String(200), default="", nullable=False)  # "DB2, circuit 14"
    installed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    low_stock: Mapped[float | None] = mapped_column(Float)  # warn when in stock at or below this
    notes: Mapped[str] = mapped_column(Text, default="", nullable=False)
    fields: Mapped[dict] = mapped_column(nullable=False, default=dict)  # values for the category's fields
    tags: Mapped[list] = mapped_column(nullable=False, default=list)
    parent_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("items.id", ondelete="SET NULL"))
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class ItemEvent(Base):
    """An item's history: what happened to it, by whom, when."""
    __tablename__ = "item_events"
    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    item_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("items.id", ondelete="CASCADE"), nullable=False, index=True)
    at: Mapped[datetime] = _now()
    actor_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    actor_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    action: Mapped[str] = mapped_column(String(30), nullable=False)
    details: Mapped[dict] = mapped_column(nullable=False, default=dict)


class ItemConfig(Base):
    """A device configuration: typed text or an uploaded file. Each save is a new version."""
    __tablename__ = "item_configs"
    id: Mapped[uuid.UUID] = _uuid()
    item_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("items.id", ondelete="CASCADE"), nullable=False, index=True)
    name: Mapped[str] = mapped_column(String(100), nullable=False)  # "Inverter settings", "Router backup"
    version: Mapped[int] = mapped_column(Integer, nullable=False)
    kind: Mapped[str] = mapped_column(String(10), nullable=False)  # text, file
    body: Mapped[str] = mapped_column(Text, default="", nullable=False)
    filename: Mapped[str] = mapped_column(String(200), default="", nullable=False)
    path: Mapped[str | None] = mapped_column(String(300))
    content_type: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    size: Mapped[int] = mapped_column(BigInteger, default=0, nullable=False)
    note: Mapped[str] = mapped_column(String(300), default="", nullable=False)  # what changed
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class ItemCredential(Base):
    """A login for a device (admin web page, PIN, Wi-Fi key). The secret is vault-encrypted."""
    __tablename__ = "item_credentials"
    id: Mapped[uuid.UUID] = _uuid()
    item_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("items.id", ondelete="CASCADE"), nullable=False, index=True)
    label: Mapped[str] = mapped_column(String(100), nullable=False)
    username: Mapped[str] = mapped_column(String(200), default="", nullable=False)
    secret: Mapped[str | None] = mapped_column(Text)  # vault-encrypted
    address: Mapped[str] = mapped_column(String(300), default="", nullable=False)  # URL or IP
    note: Mapped[str] = mapped_column(String(500), default="", nullable=False)
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class ChecklistTemplate(Base):
    """A reusable checklist with logic (format: shared/checklist-vectors/README.md)."""
    __tablename__ = "checklist_templates"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    blocks: Mapped[list] = mapped_column(nullable=False, default=list)
    version: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
    archived: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class ChecklistRun(Base):
    """A checklist being filled in for one item. It keeps a copy of the template as it was,
    so changing the template later doesn't change checklists already started."""
    __tablename__ = "checklist_runs"
    id: Mapped[uuid.UUID] = _uuid()
    item_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("items.id", ondelete="CASCADE"), nullable=False, index=True)
    template_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("checklist_templates.id", ondelete="SET NULL"))
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    template_version: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
    blocks: Mapped[list] = mapped_column(nullable=False, default=list)
    # {"step key": {"value": ..., "by": "name", "at": "iso time"}}
    answers: Mapped[dict] = mapped_column(nullable=False, default=dict)
    status: Mapped[str] = mapped_column(String(10), default="open", nullable=False, index=True)  # open, done
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class ItemDocument(Base):
    """A file on an item: a manual, datasheet or certificate. Shared ones show on every item
    with the same manufacturer and model, so a manual is uploaded once."""
    __tablename__ = "item_documents"
    id: Mapped[uuid.UUID] = _uuid()
    item_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("items.id", ondelete="CASCADE"), nullable=False, index=True)
    title: Mapped[str] = mapped_column(String(200), nullable=False)
    filename: Mapped[str] = mapped_column(String(200), nullable=False)
    content_type: Mapped[str] = mapped_column(String(100), nullable=False)
    size: Mapped[int] = mapped_column(BigInteger, nullable=False)
    path: Mapped[str] = mapped_column(String(300), nullable=False)
    # Shared with every item of this manufacturer + model (lower-cased, "" when not shared)
    model_key: Mapped[str] = mapped_column(String(210), default="", nullable=False, index=True)
    uploaded_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


# Time ----------------------------------------------------------------------------------------------

class SiteVisit(Base):
    """Someone was at a site, noticed by the phone (geofence) or entered by hand. Open while still there."""
    __tablename__ = "site_visits"
    id: Mapped[uuid.UUID] = _uuid()
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    site_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("sites.id", ondelete="CASCADE"), nullable=False, index=True)
    entered_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, index=True)
    left_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    source: Mapped[str] = mapped_column(String(10), default="auto", nullable=False)  # auto, manual
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class TimeEntry(Base):
    """Time someone worked. A running timer is an entry without an end."""
    __tablename__ = "time_entries"
    id: Mapped[uuid.UUID] = _uuid()
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    ticket_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="SET NULL"), index=True)
    site_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("sites.id", ondelete="SET NULL"), index=True)
    started_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, index=True)
    ended_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    note: Mapped[str] = mapped_column(Text, default="", nullable=False)
    source: Mapped[str] = mapped_column(String(10), default="manual", nullable=False)  # manual, timer, suggested
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


# Working together on tickets -----------------------------------------------------------------------

class TicketEvent(Base):
    """One line of a ticket's history: status changed, sent to someone, absorbed, part added…"""
    __tablename__ = "ticket_events"
    id: Mapped[uuid.UUID] = _uuid()
    ticket_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), nullable=False,
                                                 index=True)
    actor_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    actor_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    action: Mapped[str] = mapped_column(String(40), nullable=False)
    details: Mapped[dict] = mapped_column(nullable=False, default=dict)
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class TicketLink(Base):
    """Two tickets that belong together: related, or one is a follow-up of the other."""
    __tablename__ = "ticket_links"
    __table_args__ = (UniqueConstraint("from_id", "to_id"),)
    id: Mapped[uuid.UUID] = _uuid()
    from_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), nullable=False, index=True)
    to_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), nullable=False, index=True)
    kind: Mapped[str] = mapped_column(String(20), default="related", nullable=False)  # related, follow_up
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class TicketFollower(Base):
    """Someone who gets told about changes to a ticket."""
    __tablename__ = "ticket_followers"
    ticket_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), primary_key=True)
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True,
                                               index=True)
    created_at: Mapped[datetime] = _now()


class Notification(Base):
    """A line in someone's inbox (and a phone notification)."""
    __tablename__ = "notifications"
    id: Mapped[uuid.UUID] = _uuid()
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    ticket_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="CASCADE"), index=True)
    kind: Mapped[str] = mapped_column(String(20), nullable=False)
    title: Mapped[str] = mapped_column(String(300), nullable=False)
    body: Mapped[str] = mapped_column(Text, default="", nullable=False)
    actor_name: Mapped[str] = mapped_column(String(100), default="", nullable=False)
    # Reminders use it so the same one isn't sent twice ("due_today:<ticket>:<day>:<user>")
    dedupe_key: Mapped[str | None] = mapped_column(String(200), unique=True)
    created_at: Mapped[datetime] = _now()
    read_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    # False: the person wants this kind in the inbox only, not as a phone notification
    push: Mapped[bool] = mapped_column(Boolean, default=True, server_default=text("true"), nullable=False)
    rev: Mapped[int] = _rev()


class TicketTemplate(Base):
    """A common job to start new tickets from."""
    __tablename__ = "ticket_templates"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    title: Mapped[str] = mapped_column(String(200), nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    priority: Mapped[str] = mapped_column(String(10), default="normal", nullable=False)
    tags: Mapped[list] = mapped_column(nullable=False, default=list)
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class RecurringTicket(Base):
    """Makes a ticket every so often, e.g. a yearly inspection at a site."""
    __tablename__ = "recurring_tickets"
    id: Mapped[uuid.UUID] = _uuid()
    name: Mapped[str] = mapped_column(String(100), nullable=False)
    title: Mapped[str] = mapped_column(String(200), nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    priority: Mapped[str] = mapped_column(String(10), default="normal", nullable=False)
    tags: Mapped[list] = mapped_column(nullable=False, default=list)
    site_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("sites.id", ondelete="SET NULL"))
    assignee_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    every: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
    unit: Mapped[str] = mapped_column(String(10), default="month", nullable=False)  # day, week, month, year
    next_on: Mapped[date] = mapped_column(Date, nullable=False, index=True)
    # The day of the month it's for; next_on can be an earlier one in a short month
    anchor_day: Mapped[int | None] = mapped_column(Integer)
    active: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)
    last_ticket_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="SET NULL"))
    created_by: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"))
    created_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()


class Todo(Base):
    """One thing on someone's own plan: do this (at this site, for that ticket), on this day, maybe at this time."""
    __tablename__ = "todos"
    id: Mapped[uuid.UUID] = _uuid()
    user_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    title: Mapped[str] = mapped_column(String(200), nullable=False)
    note: Mapped[str] = mapped_column(Text, default="", nullable=False)
    day: Mapped[date | None] = mapped_column(Date, index=True)
    start_time: Mapped[time | None] = mapped_column(Time)
    duration_min: Mapped[int | None] = mapped_column(Integer)
    # Order of operations within a day (lower first)
    position: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    site_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("sites.id", ondelete="SET NULL"), index=True)
    ticket_id: Mapped[uuid.UUID | None] = mapped_column(ForeignKey("tickets.id", ondelete="SET NULL"), index=True)
    done_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = _now()
    updated_at: Mapped[datetime] = _now()
    rev: Mapped[int] = _rev()
