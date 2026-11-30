"""The signed-in person's inbox: tickets sent or assigned to them, @mentions, notes and changes on tickets they
follow, due reminders. The phone polls it and turns new lines into phone notifications."""

import uuid

from fastapi import APIRouter, Query
from pydantic import BaseModel
from sqlalchemy import func, select, update

from ..auth import CurrentCaller, now
from ..db import DB
from ..models import Notification, Ticket

router = APIRouter(prefix="/api/inbox")


def notification_json(n: Notification, numbers: dict) -> dict:
    return {"id": str(n.id), "kind": n.kind, "title": n.title, "body": n.body, "actor": n.actor_name,
            "ticket_id": str(n.ticket_id) if n.ticket_id else None, "ticket_number": numbers.get(n.ticket_id),
            "created_at": n.created_at, "read": n.read_at is not None, "rev": n.rev}


@router.get("")
def inbox(c: CurrentCaller, s: DB, unread: bool = False, after_rev: int = 0, limit: int = Query(default=100, le=500)):
    q = select(Notification).where(Notification.user_id == c.user.id)
    if unread:
        q = q.where(Notification.read_at.is_(None))
    if after_rev:
        q = q.where(Notification.rev > after_rev)
    rows = s.scalars(q.order_by(Notification.created_at.desc()).limit(limit)).all()
    ids = {n.ticket_id for n in rows if n.ticket_id}
    numbers = dict(s.execute(select(Ticket.id, Ticket.number).where(Ticket.id.in_(ids))).all()) if ids else {}
    return [notification_json(n, numbers) for n in rows]


@router.get("/count")
def count(c: CurrentCaller, s: DB):
    unread = s.scalar(select(func.count()).select_from(Notification).where(
        Notification.user_id == c.user.id, Notification.read_at.is_(None))) or 0
    latest = s.scalar(select(func.max(Notification.rev)).where(Notification.user_id == c.user.id)) or 0
    return {"unread": unread, "latest_rev": latest}


class ReadBody(BaseModel):
    ids: list[uuid.UUID] = []
    all: bool = False
    ticket_id: uuid.UUID | None = None


@router.post("/read")
def mark_read(body: ReadBody, c: CurrentCaller, s: DB):
    """Marks lines read: the ones given, everything about one ticket (opening it), or all of them."""
    q = update(Notification).where(Notification.user_id == c.user.id, Notification.read_at.is_(None))
    if body.all:
        pass
    elif body.ticket_id:
        q = q.where(Notification.ticket_id == body.ticket_id)
    elif body.ids:
        q = q.where(Notification.id.in_(body.ids))
    else:
        return {"read": 0}
    return {"read": s.execute(q.values(read_at=now())).rowcount}
