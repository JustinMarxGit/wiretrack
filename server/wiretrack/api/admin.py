"""User control: users, roles, single sign-on providers, access requests, audit log, sign-in rules.

Guard rails, on top of the permission checks:
- The global admin can't be deleted, disabled or demoted, and only the global admin edits it.
- Nobody hands out permissions they don't hold themselves, or edits someone who holds more.
- Nobody changes their own role or disables themselves.
"""

import secrets
import uuid
from datetime import datetime

from fastapi import APIRouter, Query, Request
from pydantic import BaseModel, Field
from sqlalchemy import delete, func, select

from .. import audit, oidc, permissions, security, settings, vault
from ..auth import Caller, client_ip, now, requires, revoke_all, revoke_device
from ..db import DB
from ..errors import bad_request, conflict, forbidden, not_found
from ..models import AccessRequest, AuditEntry, Device, IdentityLink, OidcProvider, Role, User
from .me import device_json

router = APIRouter(prefix="/api")

UsersAdmin = requires("users.manage")
RolesAdmin = requires("roles.manage")
SsoAdmin = requires("sso.manage")
AuditViewer = requires("audit.view")
SettingsAdmin = requires("settings.manage")


def _covers(c: Caller, perms) -> bool:
    return c.user.is_global_admin or set(permissions.clean(perms)) <= set(c.perms)


def _may_manage(c: Caller, target: User) -> None:
    if target.is_global_admin and not c.user.is_global_admin:
        raise forbidden("Only the global admin can change the global admin account.")
    # What their role gives, not what they can do now: a disabled Admin has no permissions, but switching the account
    # back on would hand all of them to whoever reset its password
    if not _covers(c, target.role.permissions):
        raise forbidden("That person can do things you can't, so you can't change their account.")


def _role(s, role_id) -> Role:
    role = s.get(Role, role_id)
    if role is None:
        raise not_found("That role")
    return role


def _grantable(c: Caller, role: Role) -> None:
    if not _covers(c, role.permissions):
        raise forbidden(f"The {role.name} role can do things you can't, so you can't give it to anyone.")


# Users ---------------------------------------------------------------------------------------

def user_json(u: User, links=()) -> dict:
    return {
        "id": str(u.id), "username": u.username, "display_name": u.display_name, "email": u.email,
        "role": {"id": str(u.role.id), "name": u.role.name}, "is_global_admin": u.is_global_admin,
        "disabled": u.disabled, "must_change_password": u.must_change_password, "totp_enabled": u.totp_enabled,
        "has_password": u.password_hash is not None, "locked": bool(u.locked_until and u.locked_until > now()),
        "managed_by_sso": u.managed_by_provider_id is not None,
        "created_at": u.created_at, "last_login_at": u.last_login_at,
        "sso": [{"id": str(link.id), "provider_id": str(link.provider_id), "subject": link.subject,
                 "email": link.email} for link in links],
    }


@router.get("/users")
def list_users(c: UsersAdmin, s: DB):
    users = s.scalars(select(User).order_by(User.username)).all()
    links: dict = {}
    for link in s.scalars(select(IdentityLink)).all():
        links.setdefault(link.user_id, []).append(link)
    return [user_json(u, links.get(u.id, [])) for u in users]


class NewUser(BaseModel):
    username: str = Field(max_length=32)
    display_name: str = Field(default="", max_length=100)
    email: str | None = Field(default=None, max_length=254)
    role_id: uuid.UUID
    # Blank: a temporary password is made up and shown once. SSO-only accounts set sso_only.
    password: str = Field(default="", max_length=256)
    sso_only: bool = False


def _clean_email(s, email: str | None, exclude: uuid.UUID | None = None) -> str | None:
    email = (email or "").strip().lower() or None
    if email is None:
        return None
    if "@" not in email or len(email) < 3:
        raise bad_request("That email address doesn't look right.")
    q = select(User.id).where(func.lower(User.email) == email)
    if exclude:
        q = q.where(User.id != exclude)
    if s.scalar(q):
        raise conflict("Another account already uses that email address.")
    return email


@router.post("/users", status_code=201)
def create_user(body: NewUser, c: UsersAdmin, request: Request, s: DB):
    username = body.username.strip().lower()
    if not security.USERNAME.fullmatch(username):
        raise bad_request("Usernames are 3-32 lowercase letters, digits, dots, dashes or underscores.")
    if s.scalar(select(User.id).where(User.username == username)):
        raise conflict("That username is taken.")
    role = _role(s, body.role_id)
    _grantable(c, role)
    temp = None
    if body.sso_only:
        password_hash = None
    else:
        password = body.password
        if not password:
            password = temp = "-".join(secrets.token_hex(3) for _ in range(3))
        problem = security.password_problem(password, username)
        if problem:
            raise bad_request(problem, "weak_password")
        password_hash = security.hash_password(password)
    u = User(username=username, display_name=body.display_name.strip(), email=_clean_email(s, body.email),
             role_id=role.id, password_hash=password_hash, must_change_password=not body.sso_only,
             created_by=c.user.id)
    s.add(u)
    s.flush()
    s.refresh(u)
    audit.record(s, "user_created", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 username=username, role=role.name, sso_only=body.sso_only)
    return {**user_json(u), "temporary_password": temp}


def _user(s, user_id) -> User:
    u = s.get(User, user_id)
    if u is None:
        raise not_found("That user")
    return u


@router.get("/users/{user_id}")
def get_user(user_id: uuid.UUID, c: UsersAdmin, s: DB):
    u = _user(s, user_id)
    return user_json(u, s.scalars(select(IdentityLink).where(IdentityLink.user_id == u.id)).all())


class UserChange(BaseModel):
    display_name: str | None = Field(default=None, max_length=100)
    email: str | None = Field(default=None, max_length=254)
    role_id: uuid.UUID | None = None
    disabled: bool | None = None
    unlock: bool = False


@router.patch("/users/{user_id}")
def update_user(user_id: uuid.UUID, body: UserChange, c: UsersAdmin, request: Request, s: DB):
    u = _user(s, user_id)
    _may_manage(c, u)
    changes = {}
    if body.display_name is not None:
        u.display_name = body.display_name.strip()
    if body.email is not None:
        new = _clean_email(s, body.email, exclude=u.id)
        if new != u.email:
            changes["email"] = new
            u.email = new
    if body.role_id is not None and body.role_id != u.role_id:
        if u.id == c.user.id:
            raise forbidden("You can't change your own role.")
        if u.is_global_admin:
            raise forbidden("The global admin always has every permission.")
        role = _role(s, body.role_id)
        _grantable(c, role)
        u.role_id = role.id
        u.managed_by_provider_id = None  # an admin chose this role, so SSO groups no longer override it
        changes["role"] = role.name
    if body.disabled is not None and body.disabled != u.disabled:
        if u.is_global_admin:
            raise forbidden("The global admin can't be disabled.")
        if u.id == c.user.id:
            raise forbidden("You can't disable your own account.")
        u.disabled = body.disabled
        changes["disabled"] = body.disabled
        if body.disabled:
            changes["devices_signed_out"] = revoke_all(s, u, "user_disabled")
    if body.unlock:
        u.failed_logins, u.locked_until = 0, None
        changes["unlocked"] = True
    s.flush()
    s.refresh(u)
    audit.record(s, "user_changed", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 username=u.username, **changes)
    return user_json(u, s.scalars(select(IdentityLink).where(IdentityLink.user_id == u.id)).all())


@router.post("/users/{user_id}/reset-password")
def reset_password(user_id: uuid.UUID, c: UsersAdmin, request: Request, s: DB):
    u = _user(s, user_id)
    _may_manage(c, u)
    if u.id == c.user.id:
        raise forbidden("Change your own password under your account instead.")
    temp = "-".join(secrets.token_hex(3) for _ in range(3))
    u.password_hash = security.hash_password(temp)
    u.must_change_password = True
    u.failed_logins, u.locked_until = 0, None
    n = revoke_all(s, u, "password_reset")
    audit.record(s, "password_reset", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 username=u.username, devices_signed_out=n)
    return {"temporary_password": temp}


@router.post("/users/{user_id}/reset-2fa")
def reset_2fa(user_id: uuid.UUID, c: UsersAdmin, request: Request, s: DB):
    u = _user(s, user_id)
    _may_manage(c, u)
    if u.id == c.user.id:
        raise forbidden("Manage your own two-step sign-in under your account.")
    u.totp_enabled, u.totp_secret, u.recovery_codes, u.totp_last_step = False, None, [], 0
    n = revoke_all(s, u, "2fa_reset")
    audit.record(s, "2fa_reset", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 username=u.username, devices_signed_out=n)
    return {"ok": True}


@router.delete("/users/{user_id}")
def delete_user(user_id: uuid.UUID, c: UsersAdmin, request: Request, s: DB):
    u = _user(s, user_id)
    if u.is_global_admin:
        raise forbidden("The global admin can't be deleted.")
    if u.id == c.user.id:
        raise forbidden("You can't delete your own account.")
    _may_manage(c, u)
    audit.record(s, "user_deleted", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 username=u.username)
    s.delete(u)
    return {"ok": True}


@router.get("/users/{user_id}/devices")
def user_devices(user_id: uuid.UUID, c: UsersAdmin, s: DB):
    u = _user(s, user_id)
    rows = s.scalars(select(Device).where(Device.user_id == u.id).order_by(Device.created_at.desc()).limit(50)).all()
    return [device_json(d) for d in rows]


class Revoke(BaseModel):
    wipe: bool = False


@router.post("/users/{user_id}/devices/{device_id}/revoke")
def revoke_user_device(user_id: uuid.UUID, device_id: uuid.UUID, body: Revoke, c: UsersAdmin, request: Request,
                       s: DB):
    u = _user(s, user_id)
    _may_manage(c, u)
    d = s.get(Device, device_id)
    if d is None or d.user_id != u.id:
        raise not_found("That device")
    revoke_device(s, d, "revoked_by_admin", wipe=body.wipe)
    audit.record(s, "device_revoked", actor=c.user, ip=client_ip(request), target_type="device", target_id=d.id,
                 username=u.username, wipe=body.wipe)
    return {"ok": True}


class NewLink(BaseModel):
    provider_id: uuid.UUID
    subject: str = Field(min_length=1, max_length=255)


@router.post("/users/{user_id}/sso-links", status_code=201)
def add_link(user_id: uuid.UUID, body: NewLink, c: UsersAdmin, request: Request, s: DB):
    """Links an account to a person at an identity provider by their subject ("sub") id."""
    u = _user(s, user_id)
    _may_manage(c, u)
    if s.get(OidcProvider, body.provider_id) is None:
        raise not_found("That sign-in provider")
    if s.scalar(select(IdentityLink.id).where(IdentityLink.provider_id == body.provider_id,
                                              (IdentityLink.subject == body.subject) |
                                              (IdentityLink.user_id == u.id))):
        raise conflict("That account or that person is already linked for this provider.")
    link = IdentityLink(user_id=u.id, provider_id=body.provider_id, subject=body.subject.strip())
    s.add(link)
    audit.record(s, "sso_linked", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 provider=str(body.provider_id))
    return {"ok": True}


@router.delete("/users/{user_id}/sso-links/{link_id}")
def remove_link(user_id: uuid.UUID, link_id: uuid.UUID, c: UsersAdmin, request: Request, s: DB):
    u = _user(s, user_id)
    _may_manage(c, u)
    link = s.get(IdentityLink, link_id)
    if link is None or link.user_id != u.id:
        raise not_found("That link")
    for d in s.scalars(select(Device).where(Device.user_id == u.id, Device.provider_id == link.provider_id,
                                            Device.revoked_at.is_(None))):
        revoke_device(s, d, "sso_unlinked")
    s.delete(link)
    audit.record(s, "sso_unlinked", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id)
    return {"ok": True}


# Roles ----------------------------------------------------------------------------------------

def role_json(r: Role, users: int = 0) -> dict:
    return {"id": str(r.id), "name": r.name, "description": r.description,
            "permissions": permissions.clean(r.permissions), "require_2fa": r.require_2fa, "builtin": r.builtin,
            "users": users}


@router.get("/permissions")
def list_permissions(c: requires("users.manage")):
    return [{"group": g, "permissions": [{"name": k, "label": v} for k, v in items.items()]}
            for g, items in permissions.PERMISSIONS.items()]


@router.get("/roles")
def list_roles(c: UsersAdmin, s: DB):
    counts = dict(s.execute(select(User.role_id, func.count()).group_by(User.role_id)).all())
    return [role_json(r, counts.get(r.id, 0)) for r in s.scalars(select(Role).order_by(Role.name)).all()]


class RoleBody(BaseModel):
    name: str = Field(min_length=1, max_length=64)
    description: str = Field(default="", max_length=500)
    permissions: list[str] = []
    require_2fa: bool = False


def _check_role_body(s, c: Caller, body: RoleBody, exclude: uuid.UUID | None = None) -> list[str]:
    unknown = set(body.permissions) - permissions.ALL
    if unknown:
        raise bad_request(f"Unknown permissions: {', '.join(sorted(unknown))}")
    if not _covers(c, body.permissions):
        raise forbidden("You can't give a role permissions you don't have yourself.")
    q = select(Role.id).where(func.lower(Role.name) == body.name.strip().lower())
    if exclude:
        q = q.where(Role.id != exclude)
    if s.scalar(q):
        raise conflict("A role with that name already exists.")
    return permissions.clean(body.permissions)


@router.post("/roles", status_code=201)
def create_role(body: RoleBody, c: RolesAdmin, request: Request, s: DB):
    perms = _check_role_body(s, c, body)
    r = Role(name=body.name.strip(), description=body.description.strip(), permissions=perms,
             require_2fa=body.require_2fa)
    s.add(r)
    s.flush()
    audit.record(s, "role_created", actor=c.user, ip=client_ip(request), target_type="role", target_id=r.id,
                 name=r.name, permissions=perms)
    return role_json(r)


@router.put("/roles/{role_id}")
def update_role(role_id: uuid.UUID, body: RoleBody, c: RolesAdmin, request: Request, s: DB):
    r = _role(s, role_id)
    if not _covers(c, r.permissions):
        raise forbidden("That role can do things you can't, so you can't change it.")
    if r.builtin and r.name == "Admin" and set(body.permissions) != permissions.ALL:
        raise bad_request("The built-in Admin role always has every permission. Make a new role instead.")
    if r.id == c.user.role_id and not c.user.is_global_admin and not set(body.permissions) >= set(r.permissions):
        raise forbidden("You can't take permissions away from your own role.")
    perms = _check_role_body(s, c, body, exclude=r.id)
    before = permissions.clean(r.permissions)
    r.name, r.description, r.permissions, r.require_2fa = body.name.strip(), body.description.strip(), perms, \
        body.require_2fa
    audit.record(s, "role_changed", actor=c.user, ip=client_ip(request), target_type="role", target_id=r.id,
                 name=r.name, added=sorted(set(perms) - set(before)), removed=sorted(set(before) - set(perms)),
                 require_2fa=r.require_2fa)
    return role_json(r)


@router.delete("/roles/{role_id}")
def delete_role(role_id: uuid.UUID, c: RolesAdmin, request: Request, s: DB):
    r = _role(s, role_id)
    if r.builtin:
        raise forbidden("Built-in roles can't be deleted.")
    if not _covers(c, r.permissions):
        raise forbidden("That role can do things you can't, so you can't delete it.")
    if s.scalar(select(func.count()).select_from(User).where(User.role_id == r.id)):
        raise conflict("People still have this role. Give them another role first.")
    audit.record(s, "role_deleted", actor=c.user, ip=client_ip(request), target_type="role", target_id=r.id,
                 name=r.name)
    s.delete(r)
    return {"ok": True}


# Single sign-on providers -------------------------------------------------------------------------

def provider_json(p: OidcProvider) -> dict:
    return {
        "id": str(p.id), "name": p.name, "preset": p.preset, "issuer": p.issuer, "client_id": p.client_id,
        "has_client_secret": bool(p.client_secret), "scopes": p.scopes, "admission": p.admission,
        "groups_claim": p.groups_claim, "group_roles": p.group_roles, "link_by_email": p.link_by_email,
        "trust_email": p.trust_email,
        "enabled": p.enabled, "redirect_uri": oidc.config.BASE_URL + oidc.CALLBACK_PATH,
    }


@router.get("/sso/presets")
def presets(c: SsoAdmin):
    return {"presets": oidc.PRESETS, "redirect_uri": oidc.config.BASE_URL + oidc.CALLBACK_PATH,
            "app_redirect_uri": oidc.APP_REDIRECT}


class IssuerTest(BaseModel):
    issuer: str = Field(max_length=500)


@router.post("/sso/test")
def test_provider(body: IssuerTest, c: SsoAdmin):
    return oidc.test_issuer(body.issuer)


class ProviderBody(BaseModel):
    name: str = Field(min_length=1, max_length=64)
    preset: str = "generic"
    issuer: str = Field(max_length=500)
    client_id: str = Field(min_length=1, max_length=255)
    # None keeps the stored secret; "" removes it (public client)
    client_secret: str | None = Field(default=None, max_length=1000)
    scopes: str | None = Field(default=None, max_length=500)
    admission: str = "precreated"
    groups_claim: str | None = Field(default=None, max_length=200)
    group_roles: dict[str, uuid.UUID] = {}
    link_by_email: bool = True
    trust_email: bool = False
    enabled: bool = True


def _guard_provider(c: Caller, p: OidcProvider, body: ProviderBody) -> None:
    """Whoever decides which identity provider is believed can sign in as anyone, so that takes every permission."""
    issuer, client_id = oidc.normalise_issuer(body.issuer), body.client_id.strip()
    moved = p.issuer is not None and p.issuer != issuer
    trusts_more = (p.issuer is None or moved or p.client_id != client_id
                   or (body.link_by_email and not p.link_by_email) or (body.trust_email and not p.trust_email))
    if trusts_more and not _covers(c, permissions.ALL):
        raise forbidden("A sign-in provider can vouch for anyone, admins too. Only someone with every permission can "
                        "add one, point it somewhere else, or let it match people by email.")
    if moved and p.client_secret and body.client_secret is None:
        raise bad_request("The issuer changed, so enter the client secret again. The saved one belongs to the old "
                          "provider.", "secret_needed")


def _apply_provider(s, c: Caller, p: OidcProvider, body: ProviderBody) -> None:
    if body.preset not in oidc.PRESETS:
        raise bad_request("Unknown preset.")
    if body.admission not in ("precreated", "groups", "request"):
        raise bad_request("admission must be precreated, groups or request.")
    preset = oidc.PRESETS[body.preset]
    scopes = (body.scopes or preset["scopes"]).split()
    if "openid" not in scopes:
        raise bad_request("The scopes must include openid.")
    for group, role_id in body.group_roles.items():
        _grantable(c, _role(s, role_id))
        if not group.strip():
            raise bad_request("Group names can't be empty.")
    if body.admission == "groups" and not body.group_roles:
        raise bad_request("Map at least one group to a role, or pick another way to let people in.")
    p.name, p.preset = body.name.strip(), body.preset
    p.issuer = oidc.check_issuer_url(body.issuer)
    p.client_id = body.client_id.strip()
    if body.client_secret is not None:
        p.client_secret = vault.encrypt(body.client_secret.strip()) if body.client_secret.strip() else None
    p.scopes = " ".join(dict.fromkeys(scopes))
    p.admission = body.admission
    p.groups_claim = (body.groups_claim or preset["groups_claim"]).strip()
    p.group_roles = {g.strip(): str(r) for g, r in body.group_roles.items()}
    p.link_by_email, p.trust_email, p.enabled = body.link_by_email, body.trust_email, body.enabled


@router.get("/sso/providers")
def list_providers(c: SsoAdmin, s: DB):
    return [provider_json(p) for p in s.scalars(select(OidcProvider).order_by(OidcProvider.name)).all()]


@router.post("/sso/providers", status_code=201)
def create_provider(body: ProviderBody, c: SsoAdmin, request: Request, s: DB):
    if s.scalar(select(OidcProvider.id).where(func.lower(OidcProvider.name) == body.name.strip().lower())):
        raise conflict("A sign-in provider with that name already exists.")
    p = OidcProvider()
    _guard_provider(c, p, body)
    _apply_provider(s, c, p, body)
    s.add(p)
    s.flush()
    audit.record(s, "sso_provider_created", actor=c.user, ip=client_ip(request), target_type="provider",
                 target_id=p.id, name=p.name, issuer=p.issuer, admission=p.admission)
    return provider_json(p)


def _provider(s, provider_id) -> OidcProvider:
    p = s.get(OidcProvider, provider_id)
    if p is None:
        raise not_found("That sign-in provider")
    return p


@router.put("/sso/providers/{provider_id}")
def update_provider(provider_id: uuid.UUID, body: ProviderBody, c: SsoAdmin, request: Request, s: DB):
    p = _provider(s, provider_id)
    before = (p.issuer, p.client_id, p.enabled)
    _guard_provider(c, p, body)
    _apply_provider(s, c, p, body)
    ended = 0
    if p.issuer != before[0]:
        # The links and requests name people at the old provider; the new one could use the same ids for others
        s.execute(delete(IdentityLink).where(IdentityLink.provider_id == p.id))
        s.execute(delete(AccessRequest).where(AccessRequest.provider_id == p.id, AccessRequest.status == "pending"))
    # A different identity provider or a switched-off one: nobody stays signed in through the old one
    if (p.issuer, p.client_id) != before[:2] or (before[2] and not p.enabled):
        ended = oidc.end_provider_sessions(s, p, "sso_provider_changed")
    audit.record(s, "sso_provider_changed", actor=c.user, ip=client_ip(request), target_type="provider",
                 target_id=p.id, name=p.name, issuer=p.issuer, admission=p.admission, enabled=p.enabled,
                 devices_signed_out=ended or None)
    return provider_json(p)


@router.delete("/sso/providers/{provider_id}")
def delete_provider(provider_id: uuid.UUID, c: SsoAdmin, request: Request, s: DB):
    p = _provider(s, provider_id)
    ended = oidc.end_provider_sessions(s, p, "sso_provider_removed")
    audit.record(s, "sso_provider_deleted", actor=c.user, ip=client_ip(request), target_type="provider",
                 target_id=p.id, name=p.name, devices_signed_out=ended)
    s.delete(p)
    return {"ok": True}


# Access requests ------------------------------------------------------------------------------

def request_json(r: AccessRequest, provider_name: str) -> dict:
    return {"id": str(r.id), "provider": provider_name, "provider_id": str(r.provider_id), "email": r.email,
            "email_verified": r.email_verified, "name": r.name, "preferred_username": r.preferred_username,
            "groups": r.groups, "status": r.status, "created_at": r.created_at,
            "last_attempt_at": r.last_attempt_at, "decided_at": r.decided_at}


@router.get("/sso/requests")
def list_requests(c: SsoAdmin, s: DB, status: str = "pending"):
    q = select(AccessRequest, OidcProvider.name).join(OidcProvider).order_by(AccessRequest.created_at.desc())
    if status != "all":
        q = q.where(AccessRequest.status == status)
    return [request_json(r, name) for r, name in s.execute(q.limit(200)).all()]


class Approve(BaseModel):
    role_id: uuid.UUID
    username: str | None = Field(default=None, max_length=32)


def _pending(s, request_id) -> AccessRequest:
    r = s.get(AccessRequest, request_id, with_for_update=True)
    if r is None:
        raise not_found("That request")
    if r.status != "pending":
        raise conflict("That request was already answered.")
    return r


@router.post("/sso/requests/{request_id}/approve")
def approve_request(request_id: uuid.UUID, body: Approve, c: SsoAdmin, request: Request, s: DB):
    c.need("users.manage")
    r = _pending(s, request_id)
    role = _role(s, body.role_id)
    _grantable(c, role)
    if s.scalar(select(IdentityLink.id).where(IdentityLink.provider_id == r.provider_id,
                                              IdentityLink.subject == r.subject)):
        raise conflict("This person already has an account.")
    username = (body.username or "").strip().lower() or oidc._new_username(
        s, {"preferred_username": r.preferred_username, "email": r.email, "name": r.name})
    if not security.USERNAME.fullmatch(username):
        raise bad_request("Usernames are 3-32 lowercase letters, digits, dots, dashes or underscores.")
    if s.scalar(select(User.id).where(User.username == username)):
        raise conflict("That username is taken.")
    email = r.email if r.email and r.email_verified and not s.scalar(
        select(User.id).where(func.lower(User.email) == r.email)) else None
    u = User(username=username, display_name=r.name[:100], email=email, role_id=role.id, created_by=c.user.id)
    s.add(u)
    s.flush()
    s.add(IdentityLink(user_id=u.id, provider_id=r.provider_id, subject=r.subject, email=r.email))
    r.status, r.decided_by, r.decided_at, r.user_id = "approved", c.user.id, now(), u.id
    audit.record(s, "access_approved", actor=c.user, ip=client_ip(request), target_type="user", target_id=u.id,
                 username=username, role=role.name, email=r.email)
    return {"ok": True, "user_id": str(u.id), "username": username}


@router.post("/sso/requests/{request_id}/deny")
def deny_request(request_id: uuid.UUID, c: SsoAdmin, request: Request, s: DB):
    r = _pending(s, request_id)
    r.status, r.decided_by, r.decided_at = "denied", c.user.id, now()
    audit.record(s, "access_denied", actor=c.user, ip=client_ip(request), target_type="access_request",
                 target_id=r.id, email=r.email)
    return {"ok": True}


@router.delete("/sso/requests/{request_id}")
def forget_request(request_id: uuid.UUID, c: SsoAdmin, request: Request, s: DB):
    """Removes an answered request, so a turned-down person can ask again."""
    r = s.get(AccessRequest, request_id)
    if r is None:
        raise not_found("That request")
    s.delete(r)
    audit.record(s, "access_request_removed", actor=c.user, ip=client_ip(request), target_type="access_request",
                 target_id=r.id, email=r.email)
    return {"ok": True}


# Audit log -------------------------------------------------------------------------------------

@router.get("/audit")
def audit_log(c: AuditViewer, s: DB, action: str | None = None, actor: str | None = None,
              success: bool | None = None, before: int | None = None, since: datetime | None = None,
              limit: int = Query(default=100, ge=1, le=500)):
    q = select(AuditEntry).order_by(AuditEntry.id.desc()).limit(limit)
    if action:
        q = q.where(AuditEntry.action == action)
    if actor:
        q = q.where(func.lower(AuditEntry.actor_name) == actor.lower())
    if success is not None:
        q = q.where(AuditEntry.success == success)
    if before:
        q = q.where(AuditEntry.id < before)
    if since:
        q = q.where(AuditEntry.at >= since)
    return [{"id": e.id, "at": e.at, "actor": e.actor_name, "action": e.action, "success": e.success,
             "target_type": e.target_type, "target_id": e.target_id, "ip": e.ip, "device": e.device,
             "details": e.details} for e in s.scalars(q).all()]


# Sign-in rules -------------------------------------------------------------------------------------

@router.get("/settings/sign-in")
def get_sign_in(c: SettingsAdmin, s: DB):
    return settings.get(s, "sign_in")


class SignInRules(BaseModel):
    local_login: str | None = None
    admin_networks: list[str] | None = None
    sso_recheck_minutes: int | None = Field(default=None, ge=1, le=1440)


@router.patch("/settings/sign-in")
def update_sign_in(body: SignInRules, c: SettingsAdmin, request: Request, s: DB):
    import ipaddress
    change = body.model_dump(exclude_none=True)
    if "local_login" in change:
        if change["local_login"] not in ("enabled", "admin_only"):
            raise bad_request("local_login must be enabled or admin_only.")
        if change["local_login"] == "admin_only":
            if not c.user.is_global_admin:
                raise forbidden("Only the global admin can turn off password sign-in.")
            if not c.user.totp_enabled:
                raise bad_request("Turn on two-step sign-in for your account first: it protects the "
                                  "break-glass password login.")
            if not s.scalar(select(func.count()).select_from(OidcProvider).where(OidcProvider.enabled)):
                raise bad_request("Set up a single sign-on provider first, or nobody else could sign in.")
    for net in change.get("admin_networks", []):
        try:
            ipaddress.ip_network(net, strict=False)
        except ValueError:
            raise bad_request(f"{net!r} isn't a network like 192.168.1.0/24.")
    before = settings.get(s, "sign_in")["local_login"]
    new = settings.put(s, "sign_in", change)
    ended = 0
    if before == "enabled" and new["local_login"] == "admin_only":
        # Password sessions of everyone but the global admin end; they come back through SSO
        for d in s.scalars(select(Device).join(User).where(Device.method == "password", Device.revoked_at.is_(None),
                                                         User.is_global_admin.is_(False))):
            revoke_device(s, d, "password_login_off")
            ended += 1
    audit.record(s, "sign_in_rules_changed", actor=c.user, ip=client_ip(request), devices_signed_out=ended or None,
                 **change)
    return new

