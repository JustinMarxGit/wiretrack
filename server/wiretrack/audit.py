"""Audit log: every sign-in attempt and every change to who can do what."""

from sqlalchemy.orm import Session

from .models import AuditEntry, User


def record(s: Session, action: str, *, actor: User | None = None, actor_name: str = "", success: bool = True,
           target_type: str = "", target_id: object = "", ip: str = "", device: str = "", **details) -> None:
    s.add(AuditEntry(
        actor_id=actor.id if actor else None,
        actor_name=actor.username if actor else actor_name,
        action=action, success=success, target_type=target_type, target_id=str(target_id or ""),
        ip=ip, device=device[:100], details={k: v for k, v in details.items() if v is not None},
    ))


def record_now(action: str, **kw) -> None:
    """For failures: written in its own transaction, so it survives the request rolling back."""
    from . import db
    with db.session() as s:
        record(s, action, **kw)
