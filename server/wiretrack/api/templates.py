"""Ticket templates (common jobs to start from) and recurring tickets (made automatically, e.g. yearly
inspections). The server's housekeeping makes recurring tickets when they're due and sends due-date reminders."""

import calendar
import logging
import uuid
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from fastapi import APIRouter
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from .. import activity, config, workflow
from ..auth import Caller, now, requires
from ..db import DB
from ..errors import bad_request, forbidden, not_found
from ..models import RecurringTicket, Site, Ticket, TicketTemplate, User
from .work import PRIORITIES, _names, closed_keys, next_number, statuses, today, tombstone

router = APIRouter(prefix="/api")
log = logging.getLogger("wiretrack")


def _tags(tags: list[str]) -> list[str]:
    return [x.strip() for x in tags if x.strip()][:20]


# Templates -----------------------------------------------------------------------------------------

def template_json(t: TicketTemplate) -> dict:
    return {"id": str(t.id), "name": t.name, "title": t.title, "description": t.description, "priority": t.priority,
            "tags": t.tags, "rev": t.rev}


class TemplateBody(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(default="", max_length=20000)
    priority: str = "normal"
    tags: list[str] = []


def _check_priority(p: str) -> None:
    if p not in PRIORITIES:
        raise bad_request("Priority must be low, normal, high or urgent.")


@router.get("/ticket-templates")
def list_templates(c: requires("tickets.view"), s: DB):
    return [template_json(t) for t in s.scalars(select(TicketTemplate).order_by(func.lower(TicketTemplate.name)))]


@router.post("/ticket-templates", status_code=201)
def create_template(body: TemplateBody, c: requires("templates.edit"), s: DB):
    _check_priority(body.priority)
    t = TicketTemplate(name=body.name.strip(), title=body.title.strip(), description=body.description,
                       priority=body.priority, tags=_tags(body.tags), created_by=c.user.id)
    s.add(t)
    s.flush()
    s.refresh(t)
    return template_json(t)


@router.put("/ticket-templates/{template_id}")
def update_template(template_id: uuid.UUID, body: TemplateBody, c: requires("templates.edit"), s: DB):
    t = s.get(TicketTemplate, template_id)
    if t is None:
        raise not_found("That template")
    _check_priority(body.priority)
    t.name, t.title, t.description = body.name.strip(), body.title.strip(), body.description
    t.priority, t.tags, t.updated_at = body.priority, _tags(body.tags), now()
    s.flush()
    s.refresh(t)
    return template_json(t)


@router.delete("/ticket-templates/{template_id}")
def delete_template(template_id: uuid.UUID, c: requires("templates.edit"), s: DB):
    t = s.get(TicketTemplate, template_id)
    if t is None:
        raise not_found("That template")
    tombstone(s, "ticket_templates", t.id)
    s.delete(t)
    return {"ok": True}


# Recurring tickets ---------------------------------------------------------------------------------

UNITS = ("day", "week", "month", "year")


def advance(d: date, every: int, unit: str, day: int | None = None) -> date:
    """The next date. `day` is the day of the month the rule is for: one for the 31st gives 28 February, then the 31st
    of March again, instead of staying on the 28th."""
    if unit == "day":
        return d + timedelta(days=every)
    if unit == "week":
        return d + timedelta(weeks=every)
    months = every * (12 if unit == "year" else 1)
    y, m = divmod(d.month - 1 + months, 12)
    year, month = d.year + y, m + 1
    return date(year, month, min(day or d.day, calendar.monthrange(year, month)[1]))


def recurring_json(r: RecurringTicket, names: dict, sites: dict) -> dict:
    return {"id": str(r.id), "name": r.name, "title": r.title, "description": r.description, "priority": r.priority,
            "tags": r.tags, "site_id": str(r.site_id) if r.site_id else None, "site": sites.get(r.site_id),
            "assignee_id": str(r.assignee_id) if r.assignee_id else None, "assignee": names.get(r.assignee_id),
            "every": r.every, "unit": r.unit, "next_on": r.next_on, "active": r.active,
            "last_ticket_id": str(r.last_ticket_id) if r.last_ticket_id else None, "rev": r.rev}


def _render_recurring(s: Session, rows: list[RecurringTicket]) -> list[dict]:
    names = _names(s, [r.assignee_id for r in rows])
    site_ids = {r.site_id for r in rows if r.site_id}
    sites = dict(s.execute(select(Site.id, Site.name).where(Site.id.in_(site_ids))).all()) if site_ids else {}
    return [recurring_json(r, names, sites) for r in rows]


class RecurringBody(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(default="", max_length=20000)
    priority: str = "normal"
    tags: list[str] = []
    site_id: uuid.UUID | None = None
    assignee_id: uuid.UUID | None = None
    every: int = Field(default=1, ge=1, le=365)
    unit: str = "month"
    next_on: date
    active: bool = True


def _check_recurring(s: Session, c: Caller, body: RecurringBody, old: RecurringTicket | None = None) -> None:
    _check_priority(body.priority)
    if body.unit not in UNITS:
        raise bad_request("unit must be day, week, month or year.")
    if body.site_id and s.get(Site, body.site_id) is None:
        raise not_found("That site")
    if body.assignee_id and (old is None or old.assignee_id != body.assignee_id):
        if body.assignee_id != c.user.id and not c.has("tickets.assign"):
            raise forbidden("You can only assign tickets to yourself.")
        u = s.get(User, body.assignee_id)
        if u is None or u.disabled:
            raise not_found("That person")


@router.get("/recurring")
def list_recurring(c: requires("tickets.view"), s: DB):
    return _render_recurring(s, list(s.scalars(select(RecurringTicket).order_by(RecurringTicket.next_on))))


@router.post("/recurring", status_code=201)
def create_recurring(body: RecurringBody, c: requires("tickets.create"), s: DB):
    _check_recurring(s, c, body)
    r = RecurringTicket(**body.model_dump(exclude={"tags"}), tags=_tags(body.tags), created_by=c.user.id,
                        anchor_day=body.next_on.day)
    s.add(r)
    s.flush()
    s.refresh(r)
    return _render_recurring(s, [r])[0]


def _recurring(s: Session, rid: uuid.UUID) -> RecurringTicket:
    r = s.get(RecurringTicket, rid)
    if r is None:
        raise not_found("That recurring ticket")
    return r


@router.put("/recurring/{rid}")
def update_recurring(rid: uuid.UUID, body: RecurringBody, c: requires("tickets.create"), s: DB):
    r = _recurring(s, rid)
    _check_recurring(s, c, body, r)
    if body.next_on != r.next_on:
        r.anchor_day = body.next_on.day
    for k, v in body.model_dump(exclude={"tags"}).items():
        setattr(r, k, v)
    r.tags = _tags(body.tags)
    s.flush()
    s.refresh(r)
    return _render_recurring(s, [r])[0]


@router.delete("/recurring/{rid}")
def delete_recurring(rid: uuid.UUID, c: requires("tickets.create"), s: DB):
    r = _recurring(s, rid)
    tombstone(s, "recurring_tickets", r.id)
    s.delete(r)
    return {"ok": True}


def make_ticket(s: Session, r: RecurringTicket, on: date) -> Ticket:
    """Makes this occurrence's ticket (due on its day) and moves the rule on to the next one."""
    seq, number = next_number(s, today())
    maker = s.get(User, r.created_by) if r.created_by else None
    t = Ticket(number=number, day=today(), seq=seq, title=r.title, description=r.description, priority=r.priority,
               site_id=r.site_id, assignee_id=r.assignee_id, due_date=on, tags=list(r.tags), created_by=r.created_by,
               status=next(st["key"] for st in statuses(s) if not st["closed"]))
    s.add(t)
    s.flush()
    activity.event(s, t, maker, "recurring", name=r.name, every=r.every, unit=r.unit)
    activity.follow(s, t.id, r.created_by, reason="created")
    activity.follow(s, t.id, r.assignee_id, reason="assigned")
    if r.assignee_id:
        activity.notify(s, [r.assignee_id], "recurring", t, f"New: {activity.label(t)} (due {on:%d %b})", r.name)
    workflow.created(s, t)
    r.last_ticket_id = t.id
    r.next_on = advance(on, r.every, r.unit, r.anchor_day)
    return t


@router.post("/recurring/{rid}/run-now", status_code=201)
def run_now(rid: uuid.UUID, c: requires("tickets.create"), s: DB):
    """Makes the next ticket straight away (and moves the rule on), instead of waiting for its day."""
    from .work import _render
    r = _recurring(s, rid)
    t = make_ticket(s, r, max(r.next_on, today()))
    s.flush()
    s.refresh(t)
    return _render(s, [t])[0]


# Housekeeping --------------------------------------------------------------------------------------

def _local_now() -> datetime:
    try:
        return datetime.now(ZoneInfo(config.TIMEZONE))
    except Exception:
        return datetime.now()


def run_due(s: Session, at: datetime | None = None) -> dict:
    """Recurring tickets whose day has come, and due reminders (from 07:00, once per ticket per day)."""
    at = at or _local_now()
    day = at.date()
    made = 0
    for r in s.scalars(select(RecurringTicket).where(RecurringTicket.active.is_(True), RecurringTicket.next_on <= day)
                       .with_for_update(skip_locked=True)):
        # A long pause (server off) makes one ticket, not one per missed occurrence
        while advance(r.next_on, r.every, r.unit, r.anchor_day) <= day:
            r.next_on = advance(r.next_on, r.every, r.unit, r.anchor_day)
        make_ticket(s, r, r.next_on)
        made += 1
    reminded = 0
    if at.time() >= time(7, 0):
        closed = closed_keys(s)
        due = s.scalars(select(Ticket).where(Ticket.due_date.is_not(None), Ticket.due_date <= day,
                                             Ticket.status.notin_(closed), Ticket.assignee_id.is_not(None)))
        for t in due:
            kind = "due_today" if t.due_date == day else "overdue"
            when = f" at {t.due_time:%H:%M}" if t.due_time and kind == "due_today" else ""
            title = (f"Due today{when}: {activity.label(t)}" if kind == "due_today"
                     else f"Overdue since {t.due_date:%d %b}: {activity.label(t)}")
            reminded += activity.notify(s, [t.assignee_id], kind, t, title, dedupe_key=f"{kind}:{t.id}:{day}")
    return {"recurring": made, "reminders": reminded}
