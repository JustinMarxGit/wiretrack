"""Signing in and out: passwords + 2FA, single sign-on, token refresh."""

from datetime import timedelta

from fastapi import APIRouter, Request
from fastapi.responses import RedirectResponse
from pydantic import BaseModel, Field
from sqlalchemy import func, select

from .. import audit, config, oidc, security, settings
from ..auth import AnyCaller, client_ip, now, revoke_device, sign_in
from ..auth import refresh as do_refresh
from ..db import DB
from ..errors import ApiError
from ..models import LoginChallenge, OidcProvider, User

router = APIRouter(prefix="/api")

login_limiter = security.RateLimiter(limit=20, window=300)
CHALLENGE_TTL = timedelta(minutes=5)
BAD_LOGIN = "Wrong username or password."


def _limit(request: Request) -> str:
    ip = client_ip(request)
    if not login_limiter.hit(ip):
        raise ApiError(429, "rate_limited", "Too many sign-in attempts. Wait a few minutes and try again.")
    return ip


@router.get("/status")
def status(s: DB):
    has_admin = bool(s.scalar(select(func.count()).select_from(User).where(User.is_global_admin)))
    return {"app": "wiretrack", "version": config.VERSION, "api_version": config.API_VERSION,
            "setup_complete": has_admin}


@router.get("/auth/options")
def options(s: DB):
    """What the sign-in screen shows."""
    rule = settings.get(s, "sign_in")
    providers = s.scalars(select(OidcProvider).where(OidcProvider.enabled).order_by(OidcProvider.name)).all()
    return {
        "password": rule["local_login"] == "enabled",
        # Only the break-glass admin can still use a password; the app hides it behind a small link
        "password_admin_only": rule["local_login"] == "admin_only",
        "providers": [{"id": str(p.id), "name": p.name, "preset": p.preset} for p in providers],
    }


class Login(BaseModel):
    username: str = Field(max_length=254)
    password: str = Field(max_length=256)
    device_name: str = Field(default="", max_length=100)
    platform: str = Field(default="", max_length=20)


def _restrictions(s, user: User) -> list[str]:
    out = []
    if user.must_change_password:
        out.append("password_change")
    rule = settings.get(s, "sign_in")
    needs_2fa = user.role.require_2fa or (user.is_global_admin and rule["local_login"] == "admin_only")
    if needs_2fa and not user.totp_enabled:
        out.append("mfa_setup")
    return out


@router.post("/auth/login")
def login(body: Login, request: Request, s: DB):
    ip = _limit(request)
    name = body.username.strip().lower()
    user = s.scalar(select(User).where((func.lower(User.username) == name) | (func.lower(User.email) == name))
                    .with_for_update())
    t = now()
    if user is not None and user.locked_until and user.locked_until > t:
        security.verify_password(body.password, None)  # same timing as a real attempt
        audit.record_now("login", actor_name=user.username, success=False, ip=ip, device=body.device_name,
                         reason="locked")
        raise ApiError(429, "locked", "Too many wrong passwords. This account is locked for a few minutes.")
    if user is None or not security.verify_password(body.password, user.password_hash):
        if user is not None:
            user.failed_logins += 1
            wait = security.lock_seconds(user.failed_logins)
            user.locked_until = t + timedelta(seconds=wait) if wait else None
            audit.record(s, "login", actor=user, success=False, ip=ip, device=body.device_name,
                         reason="bad_password", failures=user.failed_logins)
            s.commit()
        else:
            audit.record_now("login", actor_name=name[:100], success=False, ip=ip, device=body.device_name,
                             reason="unknown_user")
        raise ApiError(401, "bad_credentials", BAD_LOGIN)
    if user.disabled:
        audit.record_now("login", actor_name=user.username, success=False, ip=ip, reason="disabled")
        raise ApiError(401, "bad_credentials", BAD_LOGIN)

    rule = settings.get(s, "sign_in")
    if rule["local_login"] == "admin_only":
        if not user.is_global_admin:
            audit.record_now("login", actor_name=user.username, success=False, ip=ip, reason="password_login_off")
            raise ApiError(403, "password_login_off", "Sign in with single sign-on instead.")
        if rule["admin_networks"] and not security.ip_in(ip, rule["admin_networks"]):
            audit.record_now("login", actor_name=user.username, success=False, ip=ip, reason="admin_network")
            raise ApiError(403, "password_login_off", "The admin password can't be used from this network.")

    if security.needs_rehash(user.password_hash):
        user.password_hash = security.hash_password(body.password)
    if user.totp_enabled:
        challenge = security.new_token()
        s.add(LoginChallenge(hash=security.token_hash(challenge), user_id=user.id, device_name=body.device_name,
                             platform=body.platform, expires_at=t + CHALLENGE_TTL))
        return {"mfa_required": True, "challenge": challenge}
    return sign_in(s, user, name=body.device_name, platform=body.platform, method="password", ip=ip,
                   restrictions=_restrictions(s, user))


class MfaLogin(BaseModel):
    challenge: str = Field(max_length=100)
    code: str = Field(default="", max_length=20)
    recovery_code: str = Field(default="", max_length=40)


@router.post("/auth/login/mfa")
def login_mfa(body: MfaLogin, request: Request, s: DB):
    from .. import vault
    ip = _limit(request)
    ch = s.get(LoginChallenge, security.token_hash(body.challenge), with_for_update=True)
    if ch is None or ch.expires_at <= now():
        raise ApiError(401, "challenge_expired", "That took too long. Sign in again.")
    user = s.get(User, ch.user_id, with_for_update=True)
    ok = False
    if body.recovery_code:
        h = security.token_hash(security.normalise_recovery_code(body.recovery_code))
        if h in user.recovery_codes:
            user.recovery_codes = [c for c in user.recovery_codes if c != h]
            ok = True
            audit.record(s, "recovery_code_used", actor=user, ip=ip, left=len(user.recovery_codes))
    else:
        step = security.check_totp(vault.decrypt(user.totp_secret), body.code, user.totp_last_step)
        if step is not None:
            user.totp_last_step = step
            ok = True
    if not ok:
        ch.attempts += 1
        if ch.attempts >= 5:
            s.delete(ch)
        audit.record(s, "login", actor=user, success=False, ip=ip, device=ch.device_name, reason="bad_2fa_code")
        s.commit()
        raise ApiError(401, "bad_code", "That code isn't right.")
    s.delete(ch)
    if user.disabled:
        raise ApiError(401, "bad_credentials", BAD_LOGIN)
    return sign_in(s, user, name=ch.device_name, platform=ch.platform, method="password", ip=ip,
                   restrictions=_restrictions(s, user))


class Refresh(BaseModel):
    refresh_token: str = Field(max_length=100)


@router.post("/auth/refresh")
def refresh(body: Refresh, request: Request, s: DB):
    return do_refresh(s, body.refresh_token, client_ip(request))


@router.post("/auth/logout")
def logout(c: AnyCaller, request: Request, s: DB):
    revoke_device(s, c.device, "signed_out")
    audit.record(s, "logout", actor=c.user, ip=client_ip(request), device=c.device.name)
    return {"ok": True}


# Single sign-on --------------------------------------------------------------------------

@router.get("/auth/oidc/{provider_id}/start")
def oidc_start(provider_id: str, s: DB, redirect_uri: str = oidc.APP_REDIRECT, code_challenge: str = "",
               code_challenge_method: str = "S256", state: str = "", device_name: str = "", platform: str = ""):
    if code_challenge_method != "S256":
        raise ApiError(400, "invalid", "Only S256 PKCE is supported.")
    try:
        provider = s.get(OidcProvider, provider_id)
    except ValueError:
        provider = None
    if provider is None:
        raise ApiError(404, "not_found", "That sign-in option doesn't exist.")
    url = oidc.start(s, provider, redirect_uri=redirect_uri, code_challenge=code_challenge, state=state,
                     device_name=device_name, platform=platform)
    return RedirectResponse(url, status_code=302)


@router.get("/auth/oidc/callback")
def oidc_callback(request: Request, s: DB, state: str = "", code: str | None = None, error: str | None = None):
    url = oidc.callback(s, state=state, code=code, error=error, ip=client_ip(request))
    return RedirectResponse(url, status_code=302)


class Exchange(BaseModel):
    code: str = Field(max_length=100)
    code_verifier: str = Field(max_length=128)


@router.post("/auth/oidc/exchange")
def oidc_exchange(body: Exchange, request: Request, s: DB):
    ip = _limit(request)
    return oidc.exchange(s, code=body.code, code_verifier=body.code_verifier, ip=ip)

