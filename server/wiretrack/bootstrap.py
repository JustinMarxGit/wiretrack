"""First-run data (built-in roles, the global admin) and housekeeping, used by the CLI and the app."""

from datetime import timedelta

from sqlalchemy import delete, select, text
from sqlalchemy.orm import Session

from . import audit, permissions, security
from .auth import now, revoke_all
from .models import Device, LoginChallenge, OidcFlow, Role, Token, User


class SetupError(Exception):
    pass


def seed_roles(s: Session) -> None:
    # Several server workers start at once; only one seeds at a time
    s.execute(text("SELECT pg_advisory_xact_lock(7301)"))
    for spec in permissions.BUILTIN_ROLES:
        role = s.scalar(select(Role).where(Role.name == spec["name"], Role.builtin))
        if role is None:
            s.add(Role(builtin=True, **spec))
        elif spec["name"] == "Admin":
            # New permissions in a release go to the built-in Admin role automatically
            role.permissions = sorted(permissions.ALL)
    s.flush()


def admin_role(s: Session) -> Role:
    return s.scalar(select(Role).where(Role.name == "Admin", Role.builtin))


def global_admin(s: Session) -> User | None:
    return s.scalar(select(User).where(User.is_global_admin))


def create_global_admin(s: Session, username: str, password: str, email: str | None = None) -> User:
    seed_roles(s)
    if global_admin(s):
        raise SetupError("A global admin already exists. Use reset-admin to change its password.")
    username = username.strip().lower()
    if not security.USERNAME.fullmatch(username):
        raise SetupError("Usernames are 3-32 lowercase letters, digits, dots, dashes or underscores.")
    problem = security.password_problem(password, username)
    if problem:
        raise SetupError(problem)
    if s.scalar(select(User).where(User.username == username)):
        raise SetupError("That username is taken.")
    u = User(username=username, display_name=username, email=(email or "").strip().lower() or None,
             password_hash=security.hash_password(password), role_id=admin_role(s).id, is_global_admin=True,
             password_changed_at=now())
    s.add(u)
    s.flush()
    audit.record(s, "global_admin_created", actor_name="console", target_type="user", target_id=u.id,
                 username=username)
    return u


def reset_admin(s: Session, password: str, clear_2fa: bool = False) -> User:
    """Break-glass from the server console: new password, unlocked, every device signed out."""
    u = global_admin(s)
    if u is None:
        raise SetupError("There is no global admin yet. Run create-admin.")
    problem = security.password_problem(password, u.username)
    if problem:
        raise SetupError(problem)
    u.password_hash = security.hash_password(password)
    u.failed_logins, u.locked_until, u.disabled = 0, None, False
    u.password_changed_at = now()
    if clear_2fa:
        u.totp_enabled, u.totp_secret, u.recovery_codes, u.totp_last_step = False, None, [], 0
    n = revoke_all(s, u, "admin_reset_from_console")
    audit.record(s, "global_admin_reset", actor_name="console", target_type="user", target_id=u.id,
                 cleared_2fa=clear_2fa, devices_signed_out=n)
    return u


def cleanup(s: Session) -> None:
    t = now()
    s.execute(delete(Token).where(Token.expires_at < t))
    s.execute(delete(LoginChallenge).where(LoginChallenge.expires_at < t))
    s.execute(delete(OidcFlow).where(OidcFlow.expires_at < t))
    s.execute(delete(Device).where(Device.revoked_at < t - timedelta(days=90)))
