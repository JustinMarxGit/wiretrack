"""Single sign-on with OpenID Connect (NetBird, Zitadel, Authentik, Keycloak, Entra, Google…).

The flow, for the app and the web UI alike:

  app ──(1) /api/auth/oidc/{id}/start?redirect_uri&code_challenge&state──▶ WireTrack
  WireTrack ──(2) redirect, its own PKCE + state + nonce──▶ identity provider
  identity provider ──(3) /api/auth/oidc/callback?code&state──▶ WireTrack
      WireTrack swaps the code, verifies the ID token (signature, issuer, audience,
      expiry, nonce) and decides whether this person may come in at all
  WireTrack ──(4) redirect_uri?code&state──▶ app
  app ──(5) /api/auth/oidc/exchange (code + its PKCE verifier)──▶ WireTrack tokens

So there is one confidential client at the identity provider with one redirect URI, and
the one-time code handed to the app is useless to anyone without the app's verifier.

Signing in at the identity provider is never enough on its own. Per provider the admin
picks who gets in: only accounts an admin created (default), members of mapped groups,
or anyone who asks, once an admin approves.
"""

import re
import secrets
import time
import uuid
from datetime import timedelta
from urllib.parse import urlencode, urlsplit

import httpx
import jwt
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from . import audit, config, security, vault
from .auth import now, revoke_device
from .errors import ApiError, bad_request
from .models import AccessRequest, Device, IdentityLink, OidcFlow, OidcProvider, Role, User

FLOW_TTL = timedelta(minutes=10)
CODE_TTL = timedelta(minutes=2)
CALLBACK_PATH = "/api/auth/oidc/callback"
APP_REDIRECT = "wiretrack://auth/callback"
ALGORITHMS = ["RS256", "RS384", "RS512", "PS256", "PS384", "PS512", "ES256", "ES384", "ES512", "EdDSA"]

# Claims that commonly carry groups or roles, checked when groups_claim is "auto"
AUTO_GROUP_CLAIMS = ["groups", "urn:zitadel:iam:org:project:roles", "roles"]

PRESETS = {
    "netbird": {
        "label": "NetBird",
        "scopes": "openid profile email offline_access",
        "groups_claim": "auto",
        "help": "Use the issuer NetBird itself signs in with: NETBIRD_AUTH_AUTHORITY in setup.env, or "
                "HttpConfig.AuthIssuer in management.json. In that identity provider (NetBird's Zitadel or its "
                "built-in one), add a web application for WireTrack with the redirect URI shown below (public "
                "client with PKCE, no secret needed). With the built-in one, add \"groups\" to the scopes to "
                "use groups, and tick \"Trust email addresses\" if it doesn't mark emails as verified. With "
                "Zitadel, turn on \"Assert roles on authentication\" to use roles as groups. Full guide: "
                "docs/sso-netbird.md.",
    },
    "zitadel": {"label": "Zitadel", "scopes": "openid profile email offline_access",
                "groups_claim": "urn:zitadel:iam:org:project:roles",
                "help": "Turn on \"Assert roles on authentication\" in the project to send roles."},
    "authentik": {"label": "Authentik", "scopes": "openid profile email offline_access", "groups_claim": "groups",
                  "help": "Issuer looks like https://auth.example.com/application/o/wiretrack/"},
    "keycloak": {"label": "Keycloak", "scopes": "openid profile email offline_access", "groups_claim": "groups",
                 "help": "Issuer looks like https://sso.example.com/realms/<realm>. Add a \"groups\" mapper "
                         "to send groups."},
    "authelia": {"label": "Authelia", "scopes": "openid profile email groups offline_access",
                 "groups_claim": "groups", "help": ""},
    "pocketid": {"label": "Pocket ID", "scopes": "openid profile email groups", "groups_claim": "groups", "help": ""},
    "entra": {"label": "Microsoft Entra ID", "scopes": "openid profile email offline_access", "groups_claim": "groups",
              "help": "Issuer: https://login.microsoftonline.com/<tenant-id>/v2.0"},
    "google": {"label": "Google", "scopes": "openid profile email", "groups_claim": "groups",
               "help": "Issuer: https://accounts.google.com. Google doesn't send groups, so use "
                       "\"accounts an admin created\" or access requests."},
    "generic": {"label": "Other (OpenID Connect)", "scopes": "openid profile email offline_access",
                "groups_claim": "groups", "help": ""},
}

DENIALS = {
    "no_account": "There's no WireTrack account for this sign-in. Ask your admin to create one.",
    "pending": "Your request was sent. An admin needs to approve it before you can sign in.",
    "denied": "An admin turned down access for this account.",
    "disabled": "This WireTrack account is disabled.",
    "group_missing": "Your account isn't in a group that's allowed to use WireTrack.",
    "idp_error": "Single sign-on failed. Please try again.",
    "expired": "That sign-in took too long. Please try again.",
}


class Denied(Exception):
    def __init__(self, code: str, detail: str = ""):
        super().__init__(code)
        self.code, self.detail = code, detail


# HTTP and provider metadata -----------------------------------------------------------

# Tests swap in an httpx.MockTransport
transport: httpx.BaseTransport | None = None
_discovery: dict[str, tuple[float, dict]] = {}
_jwks: dict[str, tuple[float, dict]] = {}
CACHE_SECONDS = 3600


def _client() -> httpx.Client:
    return httpx.Client(timeout=10, transport=transport, follow_redirects=False,
                        headers={"User-Agent": f"WireTrack/{config.VERSION}"})


def normalise_issuer(issuer: str) -> str:
    return (issuer or "").strip().rstrip("/")


def check_issuer_url(issuer: str) -> str:
    issuer = normalise_issuer(issuer)
    parts = urlsplit(issuer)
    if parts.scheme != "https" and parts.hostname not in ("localhost", "127.0.0.1"):
        raise bad_request("The issuer must be an https:// address.")
    if not parts.hostname:
        raise bad_request("That isn't a valid issuer address.")
    return issuer


def discover(issuer: str, refresh: bool = False) -> dict:
    issuer = normalise_issuer(issuer)
    hit = _discovery.get(issuer)
    if hit and not refresh and hit[0] > time.monotonic():
        return hit[1]
    with _client() as c:
        r = c.get(issuer + "/.well-known/openid-configuration")
    r.raise_for_status()
    meta = r.json()
    if normalise_issuer(meta.get("issuer", "")) != issuer:
        raise ValueError(f"The provider calls itself {meta.get('issuer')!r}, not {issuer!r}. Use exactly that issuer.")
    for key in ("authorization_endpoint", "token_endpoint", "jwks_uri"):
        if not meta.get(key):
            raise ValueError(f"The provider's configuration has no {key}.")
    _discovery[issuer] = (time.monotonic() + CACHE_SECONDS, meta)
    return meta


def _signing_key(meta: dict, token: str) -> tuple[jwt.PyJWK, str]:
    header = jwt.get_unverified_header(token)
    alg, kid = header.get("alg"), header.get("kid")
    if alg not in ALGORITHMS:  # never "none" or a shared-secret HS* algorithm
        raise jwt.InvalidAlgorithmError(f"Algorithm {alg!r} isn't allowed")
    uri = meta["jwks_uri"]
    for attempt in (0, 1):
        hit = _jwks.get(uri)
        if attempt or not hit or hit[0] <= time.monotonic():
            with _client() as c:
                r = c.get(uri)
            r.raise_for_status()
            hit = (time.monotonic() + CACHE_SECONDS, r.json())
            _jwks[uri] = hit
        keys = [k for k in hit[1].get("keys", []) if k.get("use", "sig") == "sig" and k.get("alg", alg) == alg]
        match = [k for k in keys if kid is None or k.get("kid") == kid]
        if match:
            return jwt.PyJWK(match[0], algorithm=alg), alg
        # Unknown key id: the provider may have rotated its keys, so fetch once more
    raise jwt.InvalidTokenError("No matching signing key")


def verify_id_token(provider: OidcProvider, meta: dict, id_token: str, nonce: str | None) -> dict:
    key, alg = _signing_key(meta, id_token)
    claims = jwt.decode(
        id_token, key, algorithms=[alg],
        audience=provider.client_id, issuer=meta["issuer"], leeway=60,
        options={"require": ["exp", "iat", "sub", "iss", "aud"]},
    )
    aud = claims.get("aud")
    if isinstance(aud, list) and len(aud) > 1 and claims.get("azp") != provider.client_id:
        raise jwt.InvalidTokenError("Token was issued to another client")
    if nonce is not None and not security.same(str(claims.get("nonce", "")), nonce):
        raise jwt.InvalidTokenError("Nonce mismatch")
    return claims


def _token_request(provider: OidcProvider, meta: dict, data: dict) -> dict:
    data = {**data, "client_id": provider.client_id}
    secret = vault.decrypt(provider.client_secret)
    auth = None
    if secret:
        methods = meta.get("token_endpoint_auth_methods_supported") or ["client_secret_basic"]
        if "client_secret_basic" in methods:
            auth = (provider.client_id, secret)
        else:
            data["client_secret"] = secret
    with _client() as c:
        r = c.post(meta["token_endpoint"], data=data, auth=auth, headers={"Accept": "application/json"})
    if r.status_code >= 400:
        try:
            err = r.json().get("error", "")
        except ValueError:
            err = ""
        raise TokenError(err or f"http_{r.status_code}")
    return r.json()


class TokenError(Exception):
    pass


def _userinfo(meta: dict, access_token: str | None) -> dict:
    if not access_token or not meta.get("userinfo_endpoint"):
        return {}
    try:
        with _client() as c:
            r = c.get(meta["userinfo_endpoint"], headers={"Authorization": f"Bearer {access_token}"})
        return r.json() if r.status_code == 200 else {}
    except (httpx.HTTPError, ValueError):
        return {}


def _claims(provider: OidcProvider, meta: dict, tokens: dict, nonce: str | None) -> dict:
    if not tokens.get("id_token"):
        raise jwt.InvalidTokenError("No ID token in the provider's answer")
    claims = verify_id_token(provider, meta, tokens["id_token"], nonce)
    info = _userinfo(meta, tokens.get("access_token"))
    if info.get("sub") == claims["sub"]:
        # The ID token wins; userinfo only fills in what it left out (often groups)
        claims = {**info, **claims}
    return claims


def extract_groups(claims: dict, claim: str) -> list[str]:
    names = AUTO_GROUP_CLAIMS if claim == "auto" else [claim]
    found: list[str] = []
    for name in names:
        value = claims.get(name)
        if isinstance(value, dict):  # Zitadel: {"role": {"orgId": "domain"}}
            found += [str(k) for k in value]
        elif isinstance(value, list):
            found += [str(v) for v in value]
        elif isinstance(value, str) and value:
            found += [v.strip() for v in value.split(",") if v.strip()]
    # Keycloak can send full paths ("/wiretrack/admins"); accept the plain name too
    return sorted({g for v in found for g in (v, v.strip("/").split("/")[-1])})


def _email(claims: dict) -> tuple[str, bool]:
    email = str(claims.get("email") or "").strip().lower()
    verified = claims.get("email_verified")
    return email, verified is True or str(verified).lower() == "true"


# Who gets in -------------------------------------------------------------------------------

def _roles_for(s: Session, provider: OidcProvider, groups: list[str]) -> list[Role]:
    ids = set()
    for g in groups:
        rid = provider.group_roles.get(g)
        if rid:
            try:
                ids.add(uuid.UUID(rid))
            except ValueError:
                pass
    roles = s.scalars(select(Role).where(Role.id.in_(ids))).all() if ids else []
    # Most permissions first, so someone in two groups gets the stronger role
    return sorted(roles, key=lambda r: (-len(r.permissions), r.name))


def _new_username(s: Session, claims: dict) -> str:
    raw = str(claims.get("preferred_username") or claims.get("email", "").split("@")[0] or claims.get("name") or "user")
    base = re.sub(r"[^a-z0-9._-]+", "-", raw.lower()).strip("._-")[:28] or "user"
    if len(base) < 3:
        base = (base + "-user")[:28]
    name, n = base, 1
    while s.scalar(select(func.count()).select_from(User).where(User.username == name)):
        n += 1
        name = f"{base}-{n}"
    return name


def admit(s: Session, provider: OidcProvider, claims: dict) -> User:
    """Finds or creates the WireTrack account for this sign-in, or raises Denied."""
    sub = str(claims["sub"])
    email, verified = _email(claims)
    verified = verified or bool(email and provider.trust_email)
    groups = extract_groups(claims, provider.groups_claim)
    link = s.scalar(select(IdentityLink).where(IdentityLink.provider_id == provider.id, IdentityLink.subject == sub))
    user = s.get(User, link.user_id) if link else None

    if user is None and provider.link_by_email and email and verified:
        candidate = s.scalar(select(User).where(func.lower(User.email) == email))
        # Never link the global admin automatically; the global admin links their own account
        already = candidate and s.scalar(select(IdentityLink).where(IdentityLink.provider_id == provider.id,
                                                                    IdentityLink.user_id == candidate.id))
        if candidate and not candidate.is_global_admin and not already:
            user = candidate

    if provider.admission == "groups":
        roles = _roles_for(s, provider, groups)
        managed = user is not None and user.managed_by_provider_id == provider.id
        if user is None:
            if not roles:
                raise Denied("group_missing", ", ".join(groups))
            user = User(username=_new_username(s, claims), display_name=str(claims.get("name") or "")[:100],
                        email=email if verified and email and not s.scalar(
                            select(User.id).where(func.lower(User.email) == email)) else None,
                        role_id=roles[0].id, managed_by_provider_id=provider.id)
            s.add(user)
            s.flush()
            audit.record(s, "user_created_by_sso", actor_name=f"sso:{provider.name}", target_type="user",
                         target_id=user.id, username=user.username, groups=groups, role=roles[0].name)
        elif managed:
            # Accounts the group mapping made follow the groups; ones an admin made keep their role
            if not roles:
                raise Denied("group_missing", ", ".join(groups))
            if user.role_id != roles[0].id:
                audit.record(s, "role_changed_by_sso", actor_name=f"sso:{provider.name}", target_type="user",
                             target_id=user.id, role=roles[0].name, groups=groups)
                user.role_id = roles[0].id
    elif user is None and provider.admission == "request":
        req = s.scalar(select(AccessRequest).where(AccessRequest.provider_id == provider.id,
                                                   AccessRequest.subject == sub)
                       .order_by(AccessRequest.created_at.desc()))
        if req and req.status == "denied":
            raise Denied("denied")
        if req is None or req.status != "pending":
            req = AccessRequest(provider_id=provider.id, subject=sub)
            s.add(req)
            audit.record(s, "access_requested", actor_name=f"sso:{provider.name}", target_type="provider",
                         target_id=provider.id, email=email, name=claims.get("name"))
        req.email, req.email_verified = email, verified
        req.name = str(claims.get("name") or "")[:200]
        req.preferred_username = str(claims.get("preferred_username") or "")[:200]
        req.groups = groups
        req.last_attempt_at = now()
        s.commit()  # the request must be kept although the sign-in is refused
        raise Denied("pending")

    if user is None:
        raise Denied("no_account", email)
    if user.disabled:
        raise Denied("disabled")
    if link is None:
        link = IdentityLink(user_id=user.id, provider_id=provider.id, subject=sub, email=email)
        s.add(link)
        audit.record(s, "sso_linked", actor_name=f"sso:{provider.name}", target_type="user", target_id=user.id,
                     email=email)
    link.email = email or link.email
    link.last_login_at = now()
    return user


# The flow ------------------------------------------------------------------------------------

def allowed_redirect(uri: str) -> bool:
    """The app, or the web admin at the server's address (or another address the admin listed, like a NetBird one)."""
    return uri in (APP_REDIRECT, config.BASE_URL + "/auth/callback",
                   *(origin + "/auth/callback" for origin in config.EXTRA_ORIGINS))


def start(s: Session, provider: OidcProvider, *, redirect_uri: str, code_challenge: str, state: str,
          device_name: str, platform: str) -> str:
    if not provider.enabled:
        raise ApiError(404, "not_found", "That sign-in option is turned off.")
    if not allowed_redirect(redirect_uri):
        raise bad_request(f"Single sign-on only works from {config.BASE_URL} (open the admin page there), unless "
                          "this address is added to WIRETRACK_EXTRA_ORIGINS.", "unknown_redirect")
    if not re.fullmatch(r"[A-Za-z0-9_-]{43,128}", code_challenge or ""):
        raise bad_request("A PKCE code_challenge (S256) is required.")
    try:
        meta = discover(provider.issuer)
    except (httpx.HTTPError, ValueError) as e:
        raise ApiError(502, "idp_unreachable", f"Can't reach {provider.name}: {e}")
    flow = OidcFlow(state=secrets.token_urlsafe(32), provider_id=provider.id, nonce=secrets.token_urlsafe(32),
                    idp_verifier=secrets.token_urlsafe(48), app_redirect=redirect_uri, app_challenge=code_challenge,
                    app_state=(state or "")[:200], device_name=(device_name or "")[:100],
                    platform=(platform or "")[:20], expires_at=now() + FLOW_TTL)
    s.add(flow)
    params = {
        "response_type": "code", "client_id": provider.client_id, "redirect_uri": config.BASE_URL + CALLBACK_PATH,
        "scope": provider.scopes, "state": flow.state, "nonce": flow.nonce,
        "code_challenge": security.pkce_challenge(flow.idp_verifier), "code_challenge_method": "S256",
    }
    return meta["authorization_endpoint"] + ("&" if "?" in meta["authorization_endpoint"] else "?") + \
        urlencode({k: v for k, v in params.items() if v})


def _back_to_app(flow: OidcFlow, **params) -> str:
    if flow.app_state:
        params["state"] = flow.app_state
    return flow.app_redirect + "?" + urlencode(params)


def callback(s: Session, *, state: str, code: str | None, error: str | None, ip: str) -> str:
    """Handles the identity provider's redirect; returns where to send the browser next."""
    flow = s.get(OidcFlow, state or "", with_for_update=True)
    if flow is None or flow.code_hash is not None:
        raise ApiError(400, "invalid_state", "This sign-in link is no longer valid. Start again from the app.")
    provider = s.get(OidcProvider, flow.provider_id)
    if flow.expires_at <= now():
        s.delete(flow)
        return _back_to_app(flow, error="access_denied", wt_error="expired", error_description=DENIALS["expired"])
    if error or not code:
        s.delete(flow)
        audit.record(s, "login", success=False, actor_name=f"sso:{provider.name}", ip=ip, method="sso",
                     reason=f"idp:{error}")
        return _back_to_app(flow, error="access_denied", wt_error="idp_error", error_description=DENIALS["idp_error"])
    try:
        meta = discover(provider.issuer)
        tokens = _token_request(provider, meta, {
            "grant_type": "authorization_code", "code": code, "redirect_uri": config.BASE_URL + CALLBACK_PATH,
            "code_verifier": flow.idp_verifier})
        claims = _claims(provider, meta, tokens, flow.nonce)
        user = admit(s, provider, claims)
    except Denied as d:
        s.delete(flow)
        audit.record(s, "login", success=False, actor_name=f"sso:{provider.name}", ip=ip, method="sso",
                     reason=d.code, detail=d.detail or None)
        return _back_to_app(flow, error="access_denied", wt_error=d.code, error_description=DENIALS[d.code])
    except (httpx.HTTPError, ValueError, TokenError, jwt.PyJWTError, KeyError) as e:
        s.delete(flow)
        audit.record(s, "login", success=False, actor_name=f"sso:{provider.name}", ip=ip, method="sso",
                     reason="idp_error", detail=f"{type(e).__name__}: {e}"[:300])
        return _back_to_app(flow, error="access_denied", wt_error="idp_error", error_description=DENIALS["idp_error"])
    one_time = security.new_token()
    flow.code_hash = security.token_hash(one_time)
    flow.user_id = user.id
    flow.idp_refresh_token = vault.encrypt(tokens.get("refresh_token"))
    flow.expires_at = now() + CODE_TTL
    return _back_to_app(flow, code=one_time)


def exchange(s: Session, *, code: str, code_verifier: str, ip: str) -> dict:
    from .auth import sign_in
    flow = s.scalar(select(OidcFlow).where(OidcFlow.code_hash == security.token_hash(code or "")).with_for_update())
    if flow is None or flow.expires_at <= now() or flow.user_id is None:
        raise ApiError(400, "invalid_grant", "This sign-in expired. Please try again.")
    s.delete(flow)
    if not security.same(security.pkce_challenge(code_verifier or ""), flow.app_challenge):
        s.commit()  # the code is spent either way
        raise ApiError(400, "invalid_grant", "This sign-in couldn't be verified. Please try again.")
    user = s.get(User, flow.user_id)
    if user.disabled:
        raise ApiError(403, "disabled", DENIALS["disabled"])
    return sign_in(s, user, name=flow.device_name, platform=flow.platform, method="sso", ip=ip,
                   provider_id=flow.provider_id, idp_refresh_token=vault.decrypt(flow.idp_refresh_token) or None)


def recheck_device(s: Session, device: Device) -> str | None:
    """At token refresh: is this SSO device's person still allowed in? Returns a reason if not."""
    from . import settings
    provider = s.get(OidcProvider, device.provider_id) if device.provider_id else None
    if provider is None or not provider.enabled:
        return "sso_provider_removed"
    if not s.scalar(select(IdentityLink).where(IdentityLink.provider_id == provider.id,
                                               IdentityLink.user_id == device.user_id)):
        return "sso_unlinked"
    minutes = settings.get(s, "sign_in")["sso_recheck_minutes"]
    if device.idp_checked_at and now() - device.idp_checked_at < timedelta(minutes=minutes):
        return None
    stored = vault.decrypt(device.idp_refresh_token)
    if not stored:
        return None  # the provider gave no refresh token; local checks (disabled, unlinked) still apply
    try:
        meta = discover(provider.issuer)
        tokens = _token_request(provider, meta, {"grant_type": "refresh_token", "refresh_token": stored})
    except TokenError as e:
        return "sso_access_ended" if str(e) in ("invalid_grant", "unauthorized_client", "invalid_client") else None
    except (httpx.HTTPError, ValueError):
        return None  # provider unreachable: try again at the next refresh
    if tokens.get("refresh_token"):
        device.idp_refresh_token = vault.encrypt(tokens["refresh_token"])
    if provider.admission == "groups" and device.user.managed_by_provider_id == provider.id:
        try:
            claims = _claims(provider, meta, tokens, None) if tokens.get("id_token") else \
                {**_userinfo(meta, tokens.get("access_token")), "sub": None}
        except (jwt.PyJWTError, httpx.HTTPError, ValueError):
            return None
        roles = _roles_for(s, provider, extract_groups(claims, provider.groups_claim))
        if not roles:
            return "sso_group_removed"
        device.user.role_id = roles[0].id
    device.idp_checked_at = now()
    return None


def end_provider_sessions(s: Session, provider: OidcProvider, reason: str) -> int:
    devices = s.scalars(select(Device).where(Device.provider_id == provider.id, Device.revoked_at.is_(None))).all()
    for d in devices:
        revoke_device(s, d, reason)
    return len(devices)


def test_issuer(issuer: str) -> dict:
    issuer = check_issuer_url(issuer)
    try:
        meta = discover(issuer, refresh=True)
    except httpx.HTTPError as e:
        raise ApiError(502, "idp_unreachable", f"Couldn't read {issuer}/.well-known/openid-configuration: {e}")
    except ValueError as e:
        raise ApiError(502, "idp_invalid", str(e))
    scopes = meta.get("scopes_supported") or []
    return {
        "issuer": meta["issuer"],
        "authorization_endpoint": meta["authorization_endpoint"],
        "supports_pkce": "S256" in (meta.get("code_challenge_methods_supported") or ["S256"]),
        "supports_refresh": not scopes or "offline_access" in scopes,
        "scopes_supported": scopes,
        "claims_supported": meta.get("claims_supported") or [],
        "redirect_uri": config.BASE_URL + CALLBACK_PATH,
    }
