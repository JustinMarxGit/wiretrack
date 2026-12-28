"""The signed-in person's own account: profile, password, two-step sign-in, devices."""

import uuid

from fastapi import APIRouter, Request
from pydantic import BaseModel, Field
from sqlalchemy import select

from .. import audit, security, vault
from ..auth import AnyCaller, CurrentCaller, client_ip, revoke_all, revoke_device
from ..db import DB
from ..errors import ApiError, bad_request, not_found
from ..models import Device, IdentityLink, OidcProvider

router = APIRouter(prefix="/api/me")


def device_json(d: Device, current: Device | None = None) -> dict:
    return {
        "id": str(d.id), "name": d.name, "platform": d.platform, "method": d.method,
        "created_at": d.created_at, "last_seen_at": d.last_seen_at, "last_ip": d.last_ip,
        "revoked_at": d.revoked_at, "revoke_reason": d.revoke_reason,
        "current": current is not None and d.id == current.id,
    }


@router.get("")
def me(c: AnyCaller, s: DB):
    u = c.user
    links = s.execute(select(IdentityLink, OidcProvider.name).join(OidcProvider)
                      .where(IdentityLink.user_id == u.id)).all()
    return {
        "id": str(u.id), "username": u.username, "display_name": u.display_name, "email": u.email,
        "role": {"id": str(u.role.id), "name": u.role.name}, "is_global_admin": u.is_global_admin,
        "permissions": sorted(c.perms) if not c.device.restrictions else [],
        "restrictions": list(c.device.restrictions),
        "has_password": u.password_hash is not None,
        "totp_enabled": u.totp_enabled, "recovery_codes_left": len(u.recovery_codes),
        "sso": [{"provider": name, "email": link.email} for link, name in links],
        "device_id": str(c.device.id),
    }


class Profile(BaseModel):
    display_name: str = Field(max_length=100)


@router.patch("")
def update_profile(body: Profile, c: CurrentCaller):
    c.user.display_name = body.display_name.strip()
    return {"ok": True}


# Tries per person at the checks below: a borrowed phone mustn't be a way to guess the password or the codes
check_limiter = security.RateLimiter(limit=10, window=300)


def _throttle(u) -> None:
    if not check_limiter.hit(str(u.id)):
        raise ApiError(429, "rate_limited", "Too many tries. Wait a few minutes and try again.")


class PasswordChange(BaseModel):
    current: str = Field(default="", max_length=256)
    new: str = Field(max_length=256)


@router.post("/password")
def change_password(body: PasswordChange, c: AnyCaller, request: Request, s: DB):
    u = c.user
    if u.password_hash is None:
        # A password would keep working after the identity provider lets them go
        raise ApiError(403, "sso_only", "You sign in with single sign-on, so there's no password to change. An admin "
                                        "can give you one.")
    _throttle(u)
    if not security.verify_password(body.current, u.password_hash):
        raise ApiError(400, "bad_password", "Your current password isn't right.")
    problem = security.password_problem(body.new, u.username)
    if problem:
        raise bad_request(problem, "weak_password")
    if security.verify_password(body.new, u.password_hash):
        raise bad_request("Pick a password you haven't used here before.", "weak_password")
    from ..auth import now
    u.password_hash = security.hash_password(body.new)
    u.must_change_password = False
    u.password_changed_at = now()
    # Everywhere else is signed out; this device carries on
    n = revoke_all(s, u, "password_changed", keep=c.device)
    c.device.restrictions = [r for r in c.device.restrictions if r != "password_change"]
    audit.record(s, "password_changed", actor=u, ip=client_ip(request), device=c.device.name, others_signed_out=n)
    return {"ok": True, "restrictions": list(c.device.restrictions)}


# Two-step sign-in -----------------------------------------------------------------------

@router.post("/2fa/setup")
def totp_setup(c: AnyCaller):
    u = c.user
    if u.totp_enabled:
        raise ApiError(409, "already_enabled", "Two-step sign-in is already on. Turn it off first to change it.")
    secret = security.new_totp_secret()
    u.totp_secret = vault.encrypt(secret)
    return {"secret": secret, "uri": security.totp_uri(secret, u.email or u.username)}


class Code(BaseModel):
    code: str = Field(max_length=20)


@router.post("/2fa/enable")
def totp_enable(body: Code, c: AnyCaller, request: Request, s: DB):
    u = c.user
    if u.totp_enabled or not u.totp_secret:
        raise ApiError(409, "not_started", "Start the setup first.")
    _throttle(u)
    step = security.check_totp(vault.decrypt(u.totp_secret), body.code, 0)
    if step is None:
        raise ApiError(400, "bad_code", "That code isn't right. Check the time on your phone and try again.")
    codes, hashes = security.new_recovery_codes()
    u.totp_enabled, u.totp_last_step, u.recovery_codes = True, step, hashes
    c.device.restrictions = [r for r in c.device.restrictions if r != "mfa_setup"]
    audit.record(s, "2fa_enabled", actor=u, ip=client_ip(request), device=c.device.name)
    return {"recovery_codes": codes, "restrictions": list(c.device.restrictions)}


class Disable2fa(BaseModel):
    password: str = Field(default="", max_length=256)
    code: str = Field(max_length=20)


@router.post("/2fa/disable")
def totp_disable(body: Disable2fa, c: CurrentCaller, request: Request, s: DB):
    from .. import settings
    u = c.user
    if not u.totp_enabled:
        return {"ok": True}
    if u.role.require_2fa or (u.is_global_admin and settings.get(s, "sign_in")["local_login"] == "admin_only"):
        raise ApiError(403, "2fa_required", "Your role requires two-step sign-in, so it can't be turned off.")
    _throttle(u)
    if u.password_hash and not security.verify_password(body.password, u.password_hash):
        raise ApiError(400, "bad_password", "Your password isn't right.")
    if security.check_totp(vault.decrypt(u.totp_secret), body.code, u.totp_last_step) is None:
        raise ApiError(400, "bad_code", "That code isn't right.")
    u.totp_enabled, u.totp_secret, u.recovery_codes, u.totp_last_step = False, None, [], 0
    audit.record(s, "2fa_disabled", actor=u, ip=client_ip(request), device=c.device.name)
    return {"ok": True}


@router.post("/2fa/recovery-codes")
def new_recovery_codes(body: Code, c: CurrentCaller, request: Request, s: DB):
    u = c.user
    _throttle(u)
    step = security.check_totp(vault.decrypt(u.totp_secret), body.code, u.totp_last_step) if u.totp_enabled else None
    if step is None:
        raise ApiError(400, "bad_code", "That code isn't right.")
    u.totp_last_step = step
    codes, u.recovery_codes = security.new_recovery_codes()
    audit.record(s, "recovery_codes_renewed", actor=u, ip=client_ip(request))
    return {"recovery_codes": codes}


# Devices ----------------------------------------------------------------------------------

@router.get("/devices")
def my_devices(c: CurrentCaller, s: DB):
    rows = s.scalars(select(Device).where(Device.user_id == c.user.id, Device.revoked_at.is_(None))
                     .order_by(Device.last_seen_at.desc().nullslast())).all()
    return [device_json(d, c.device) for d in rows]


@router.delete("/devices/{device_id}")
def sign_out_device(device_id: uuid.UUID, c: CurrentCaller, request: Request, s: DB):
    d = s.get(Device, device_id)
    if d is None or d.user_id != c.user.id:
        raise not_found("That device")
    revoke_device(s, d, "signed_out_by_user")
    audit.record(s, "device_revoked", actor=c.user, ip=client_ip(request), target_type="device", target_id=d.id)
    return {"ok": True}
