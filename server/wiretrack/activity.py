"""What happens on tickets, and who hears about it.

Every change is a line in the ticket's history (TicketEvent). People who follow a ticket (the one who made it,
whoever it's assigned or sent to, anyone who wrote a note or was @mentioned, or who tapped Follow) get
notifications in their inbox; the phone turns new ones into phone notifications. Nobody is told about their
own changes.
"""

import re
import uuid

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from . import notifyprefs
from .models import Notification, Ticket, TicketEvent, TicketFollower, User

MENTION = re.compile(r"(?<![\w@])@([A-Za-z0-9_.-]{1,32})")


def name_of(user: User | None) -> str:
    return (user.display_name or user.username) if user else ""


def event(s: Session, t: Ticket, actor: User | None, action: str, **details) -> TicketEvent:
    e = TicketEvent(ticket_id=t.id, actor_id=actor.id if actor else None, actor_name=name_of(actor) or "WireTrack",
                    action=action, details={k: v for k, v in details.items() if v is not None})
    s.add(e)
    return e


def follow(s: Session, ticket_id: uuid.UUID, *user_ids, reason: str | None = None) -> None:
    """Has people follow a ticket. With a reason ("created", "noted", ...), people who turned that reason off don't."""
    ids = {u for u in user_ids if u}
    if reason and ids:
        ids = {u.id for u in s.scalars(select(User).where(User.id.in_(ids)))
               if notifyprefs.effective(u.notify_prefs)["follow"].get(reason, True)}
    for uid in ids:
        s.execute(insert(TicketFollower).values(ticket_id=ticket_id, user_id=uid).on_conflict_do_nothing())


def unfollow(s: Session, ticket_id: uuid.UUID, user_id: uuid.UUID) -> None:
    row = s.get(TicketFollower, (ticket_id, user_id))
    if row:
        s.delete(row)


def followers(s: Session, ticket_id: uuid.UUID) -> set[uuid.UUID]:
    return set(s.scalars(select(TicketFollower.user_id).where(TicketFollower.ticket_id == ticket_id)))


def notify(s: Session, user_ids, kind: str, ticket: Ticket | None, title: str, body: str = "",
           actor: User | None = None, dedupe_key: str | None = None) -> int:
    """Puts a line in each person's inbox (not the actor's own, not disabled accounts), as each of them chose: phone
    and inbox, inbox only, or not at all; lines about followed tickets maybe only for tickets assigned to them.
    Returns how many."""
    ids = {u for u in user_ids if u and (actor is None or u != actor.id)}
    if not ids:
        return 0
    follower_kind = kind in {k for k, *_rest, follower in notifyprefs.KINDS if follower}
    sent = 0
    for user in s.scalars(select(User).where(User.id.in_(ids), User.disabled.is_(False))):
        pref = notifyprefs.effective(user.notify_prefs)["kinds"].get(kind, {"level": "phone", "scope": "following"})
        if pref["level"] == "off":
            continue
        if follower_kind and pref["scope"] == "mine" and (ticket is None or ticket.assignee_id != user.id):
            continue
        key = f"{dedupe_key}:{user.id}" if dedupe_key else None
        if key and s.scalar(select(Notification.id).where(Notification.dedupe_key == key)):
            continue
        s.add(Notification(user_id=user.id, ticket_id=ticket.id if ticket else None, kind=kind, title=title[:300],
                           body=body[:2000], actor_name=name_of(actor), dedupe_key=key, push=pref["level"] == "phone"))
        sent += 1
    return sent


def notify_followers(s: Session, t: Ticket, actor: User | None, kind: str, title: str, body: str = "",
                     skip=()) -> int:
    return notify(s, followers(s, t.id) - set(skip), kind, t, title, body, actor)


def mentioned(s: Session, text: str) -> list[User]:
    """People @named in a note (by username), active accounts only."""
    names = {m.lower() for m in MENTION.findall(text)}
    if not names:
        return []
    return [u for u in s.scalars(select(User).where(User.disabled.is_(False))) if u.username.lower() in names]


def label(t: Ticket) -> str:
    return f"{t.number} {t.title}"
