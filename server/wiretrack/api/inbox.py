"""The signed-in person's inbox: tickets sent or assigned to them, @mentions, notes and changes on tickets they
follow, due reminders. The phone polls it and turns new lines into phone notifications."""

import re
import uuid
from datetime import datetime
from typing import Literal

from fastapi import APIRouter, Query
from pydantic import BaseModel, Field, field_validator
from sqlalchemy import func, select, update

from .. import notifyprefs
from ..auth import CurrentCaller, now
from ..db import DB
from ..models import Notification, Ticket
from .sync import ceiling

router = APIRouter(prefix="/api/inbox")


def notification_json(n: Notification, numbers: dict) -> dict:
    return {"id": str(n.id), "kind": n.kind, "title": n.title, "body": n.body, "actor": n.actor_name,
            "ticket_id": str(n.ticket_id) if n.ticket_id else None, "ticket_number": numbers.get(n.ticket_id),
            "created_at": n.created_at, "read": n.read_at is not None, "push": n.push, "rev": n.rev}


@router.get("")
def inbox(c: CurrentCaller, s: DB, unread: bool = False, after_rev: int = 0,
          limit: int = Query(default=100, ge=1, le=500)):
    q = select(Notification).where(Notification.user_id == c.user.id)
    if unread:
        q = q.where(Notification.read_at.is_(None))
    if after_rev:
        q = q.where(Notification.rev > after_rev, Notification.rev <= ceiling(s))
    rows = s.scalars(q.order_by(Notification.created_at.desc()).limit(limit)).all()
    ids = {n.ticket_id for n in rows if n.ticket_id}
    numbers = dict(s.execute(select(Ticket.id, Ticket.number).where(Ticket.id.in_(ids))).all()) if ids else {}
    return [notification_json(n, numbers) for n in rows]


@router.get("/count")
def count(c: CurrentCaller, s: DB):
    unread = s.scalar(select(func.count()).select_from(Notification).where(
        Notification.user_id == c.user.id, Notification.read_at.is_(None))) or 0
    latest = s.scalar(select(func.max(Notification.rev)).where(Notification.user_id == c.user.id,
                                                              Notification.rev <= ceiling(s))) or 0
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


# What to be told about ----------------------------------------------------------------------------

class KindChoice(BaseModel):
    level: Literal["phone", "inbox", "off"] = "phone"
    scope: Literal["following", "mine"] = "following"


class QuietHours(BaseModel):
    on: bool = False
    start: str = "19:00"
    end: str = "07:00"
    days: list[int] = Field(default=[1, 2, 3, 4, 5, 6, 7], max_length=7)
    mode: Literal["silent", "hide"] = "silent"

    @field_validator("start", "end")
    @classmethod
    def _hhmm(cls, v: str) -> str:
        m = re.fullmatch(r"([01]\d|2[0-3]):([0-5]\d)", v)
        if not m:
            raise ValueError("Use a time like 19:00.")
        return v

    @field_validator("days")
    @classmethod
    def _days(cls, v: list[int]) -> list[int]:
        if any(d < 1 or d > 7 for d in v):
            raise ValueError("Days are 1 (Monday) to 7 (Sunday).")
        return sorted(set(v))


class NotifySettings(BaseModel):
    kinds: dict[str, KindChoice] = {}
    follow: dict[str, bool] = {}
    quiet: QuietHours = QuietHours()
    paused_until: datetime | None = None


@router.get("/settings")
def get_settings(c: CurrentCaller):
    return {"settings": notifyprefs.effective(c.user.notify_prefs), **notifyprefs.catalog()}


@router.put("/settings")
def put_settings(body: NotifySettings, c: CurrentCaller):
    known_kinds = {k for k, *_ in notifyprefs.KINDS}
    known_follow = {k for k, *_ in notifyprefs.FOLLOW}
    saved = {
        "kinds": {k: v.model_dump() for k, v in body.kinds.items() if k in known_kinds},
        "follow": {k: v for k, v in body.follow.items() if k in known_follow},
        "quiet": body.quiet.model_dump(),
        "paused_until": body.paused_until.isoformat() if body.paused_until else None,
    }
    c.user.notify_prefs = saved
    return {"settings": notifyprefs.effective(saved), **notifyprefs.catalog()}
