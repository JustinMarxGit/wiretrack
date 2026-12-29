"""Devices, tokens and the request dependencies that decide who is asking and what they may do.

Access tokens live 15 minutes, refresh tokens 30 days. A refresh token works once and is
replaced on every refresh; presenting one that was already used means it was copied, so
the whole device is signed out. Permissions are read from the database on every request,
so disabling a user or changing a role takes effect immediately.
"""

import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Annotated

from fastapi import Depends, Request
from sqlalchemy import delete, select, update
from sqlalchemy.orm import Session

from . import audit, permissions, security
from .db import DB
from .errors import ApiError, forbidden
from .models import Device, Token, User

ACCESS_TTL = timedelta(minutes=15)
REFRESH_TTL = timedelta(days=30)
WEB_TTL = timedelta(hours=24)  # a browser that wasn't asked to stay signed in, counted from its last use


def now() -> datetime:
    return datetime.now(UTC)


def client_ip(request: Request) -> str:
    # uvicorn's --proxy-headers/--forwarded-allow-ips already resolved trusted proxies
    return request.client.host if request.client else ""


def user_permissions(user: User) -> frozenset[str]:
    if user.disabled:
        return frozenset()
    if user.is_global_admin:
        return permissions.ALL
    return frozenset(permissions.clean(user.role.permissions))


def restrictions_for(s: Session, user: User) -> list[str]:
    """What someone signed in with a password has to do before they can go on."""
    from . import settings
    out = []
    if user.must_change_password:
        out.append("password_change")
    rule = settings.get(s, "sign_in")
    needs_2fa = user.role.require_2fa or (user.is_global_admin and rule["local_login"] == "admin_only")
    if needs_2fa and not user.totp_enabled:
        out.append("mfa_setup")
    return out


# Devices and tokens -------------------------------------------------------------------

def _mint(s: Session, device: Device, keep_refresh: str | None = None) -> dict:
    access, refresh = security.new_token(), keep_refresh or security.new_token()
    t = now()
    s.add(Token(hash=security.token_hash(access), device_id=device.id, kind="access", expires_at=t + ACCESS_TTL))
    if keep_refresh is None:
        s.add(Token(hash=security.token_hash(refresh), device_id=device.id, kind="refresh", expires_at=t + REFRESH_TTL))
    return {
        "access_token": access,
        "refresh_token": refresh,
        "token_type": "Bearer",
        "expires_in": int(ACCESS_TTL.total_seconds()),
        "device_id": str(device.id),
        "user_id": str(device.user_id),
        "restrictions": list(device.restrictions),
    }


def sign_in(s: Session, user: User, *, name: str, platform: str, method: str, ip: str,
            provider_id: uuid.UUID | None = None, idp_refresh_token: str | None = None,
            restrictions: list[str] | None = None) -> dict:
    from . import vault
    device = Device(user_id=user.id, name=(name or "Unnamed device")[:100], platform=(platform or "")[:20],
                    method=method, provider_id=provider_id, last_ip=ip, last_seen_at=now(),
                    idp_refresh_token=vault.encrypt(idp_refresh_token), idp_checked_at=now() if provider_id else None,
                    restrictions=restrictions or [])
    s.add(device)
    user.last_login_at = now()
    user.failed_logins = 0
    user.locked_until = None
    s.flush()
    audit.record(s, "login", actor=user, ip=ip, device=device.name, method=method,
                 provider=str(provider_id) if provider_id else None)
    return _mint(s, device)


def revoke_device(s: Session, device: Device, reason: str, wipe: bool = False) -> None:
    if device.revoked_at is None:
        device.revoked_at = now()
        device.revoke_reason = reason
    device.wipe = device.wipe or wipe
    # Tokens stay until they expire, so the app still learns it was revoked (and whether to wipe)


def revoke_all(s: Session, user: User, reason: str, keep: Device | None = None, wipe: bool = False) -> int:
    devices = s.scalars(select(Device).where(Device.user_id == user.id, Device.revoked_at.is_(None))).all()
    n = 0
    for d in devices:
        if keep is None or d.id != keep.id:
            revoke_device(s, d, reason, wipe)
            n += 1
    return n


def refresh(s: Session, refresh_token: str, ip: str, keeps_unsent: bool = False,
            web_ttl: timedelta | None = None) -> dict:
    """web_ttl: the token came from a browser's cookie, which page scripts can't read. It stays the same and its time
    starts again: with a new one each time, two tabs (or a page reloaded at the wrong moment) would look like a copied
    token and sign the person out."""
    from . import oidc
    h = security.token_hash(refresh_token or "")
    tok = s.get(Token, h, with_for_update=True)
    if tok is None or tok.kind != "refresh":
        raise ApiError(401, "invalid_token", "Please sign in again.")
    device = s.get(Device, tok.device_id)
    if device.revoked_at is not None:
        raise _revoked(device)
    if tok.used_at is not None:
        # A refresh token came back after it was swapped: someone has a copy. End the device.
        revoke_device(s, device, "refresh_token_reused")
        audit.record(s, "refresh_reuse", actor=device.user, success=False, ip=ip, device=device.name,
                     target_type="device", target_id=device.id)
        s.commit()  # keep the sign-out although the request fails
        raise ApiError(401, "invalid_token", "This device was signed out for safety. Please sign in again.")
    if tok.expires_at <= now():
        raise ApiError(401, "invalid_token", "You've been away a while. Please sign in again.")
    user = device.user
    if user.disabled:
        revoke_device(s, device, "user_disabled")
        s.commit()
        raise _revoked(device)
    if device.method == "sso":
        problem = oidc.recheck_device(s, device)
        if problem:
            revoke_device(s, device, problem)
            audit.record(s, "sso_recheck_failed", actor=user, success=False, ip=ip, device=device.name, reason=problem)
            s.commit()
            raise _revoked(device)
    elif keeps_unsent or device.platform == "web":
        # A role that has started to require two-step sign-in applies to phones already signed in, too. Not to apps
        # before 0.14: they throw away work that waited for signal when it's refused, so for them it's the next sign-in
        device.restrictions = restrictions_for(s, user)
    same = web_ttl is not None and device.platform == "web"
    if same:
        tok.expires_at = now() + web_ttl
    else:
        tok.used_at = now()
    device.last_seen_at = now()
    device.last_ip = ip
    # Expired tokens of this device are no use to anyone; keep the used refresh token for reuse detection
    s.execute(delete(Token).where(Token.device_id == device.id, Token.kind == "access", Token.expires_at < now()))
    return _mint(s, device, keep_refresh=refresh_token if same else None)


def _revoked(device: Device | None) -> ApiError:
    return ApiError(401, "device_revoked", "This device was signed out. Please sign in again.",
                    wipe=bool(device and device.wipe))


# Request dependencies ----------------------------------------------------------------------

@dataclass
class Caller:
    user: User
    device: Device
    perms: frozenset[str] = field(default_factory=frozenset)

    def has(self, perm: str) -> bool:
        return perm in self.perms

    def need(self, perm: str) -> None:
        if perm not in self.perms:
            raise forbidden()


def _authenticate(request: Request, s: Session) -> tuple[User, Device]:
    header = request.headers.get("authorization", "")
    if not header.lower().startswith("bearer "):
        raise ApiError(401, "not_signed_in", "Please sign in.")
    tok = s.get(Token, security.token_hash(header[7:].strip()))
    if tok is None or tok.kind != "access" or tok.expires_at <= now():
        raise ApiError(401, "token_expired", "Your session expired. Refresh or sign in again.")
    device = s.get(Device, tok.device_id)
    if device is None or device.revoked_at is not None:
        raise _revoked(device)
    user = device.user
    if user.disabled:
        revoke_device(s, device, "user_disabled")
        s.commit()
        raise _revoked(device)
    t = now()
    ip = client_ip(request)
    if device.last_seen_at is None or t - device.last_seen_at > timedelta(minutes=1) or device.last_ip != ip:
        s.execute(update(Device).where(Device.id == device.id).values(last_seen_at=t, last_ip=ip))
    return user, device


def caller_any(request: Request, s: DB) -> Caller:
    """Signed in, even if the device still has to change its password or set up 2FA."""
    user, device = _authenticate(request, s)
    return Caller(user, device, user_permissions(user) if not device.restrictions else frozenset())


def caller(c: Annotated[Caller, Depends(caller_any)]) -> Caller:
    if c.device.restrictions:
        what = " and ".join({"password_change": "change your password",
                             "mfa_setup": "set up two-step sign-in"}.get(r, r) for r in c.device.restrictions)
        raise ApiError(403, "restricted", f"First {what}.", restrictions=list(c.device.restrictions))
    return c


AnyCaller = Annotated[Caller, Depends(caller_any)]
CurrentCaller = Annotated[Caller, Depends(caller)]


def requires(perm: str):
    def check(c: CurrentCaller) -> Caller:
        c.need(perm)
        return c
    return Annotated[Caller, Depends(check)]
