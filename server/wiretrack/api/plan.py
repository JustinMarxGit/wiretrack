"""Each person's own plan: to-dos in their order of operations, each maybe at a site and for a ticket, on a day and
at a time. The calendar shows those and the tickets due for them. Also the summary of one ticket: what's done,
what still needs doing.

Reminders (the morning summary and "starts in 10 minutes") are scheduled on the phone itself, so they come on time
even without signal; the settings live in the person's preferences.
"""

import uuid
from datetime import date, time

from fastapi import APIRouter
from pydantic import BaseModel, Field
from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session

from .. import activity
from ..auth import Caller, CurrentCaller, now, requires
from ..db import DB
from ..errors import bad_request, not_found
from ..models import Item, Media, Note, Site, Ticket, TicketEvent, TicketFollower, TimeEntry, Todo, User
from .work import _names, _overdue, _ticket, can_see, closed_keys, status_label, today, tombstone

router = APIRouter(prefix="/api")


def todos_json(s: Session, todos: list[Todo]) -> list[dict]:
    sites = {x.id: x.name for x in s.scalars(select(Site).where(Site.id.in_({t.site_id for t in todos if t.site_id})))}
    ticket_ids = {t.ticket_id for t in todos if t.ticket_id}
    tickets = {x.id: x for x in s.scalars(select(Ticket).where(Ticket.id.in_(ticket_ids)))}
    out = []
    for t in todos:
        tk = tickets.get(t.ticket_id)
        out.append({"id": str(t.id), "title": t.title, "note": t.note, "day": t.day,
                    "start_time": t.start_time.strftime("%H:%M") if t.start_time else None,
                    "duration_min": t.duration_min, "position": t.position,
                    "site_id": str(t.site_id) if t.site_id else None, "site": sites.get(t.site_id),
                    "ticket_id": str(t.ticket_id) if t.ticket_id else None,
                    "ticket_number": tk.number if tk else None, "ticket_title": tk.title if tk else None,
                    "done": t.done_at is not None, "done_at": t.done_at, "rev": t.rev})
    return out


def _order(q):
    return q.order_by(Todo.day.asc().nulls_last(), Todo.position, Todo.start_time.asc().nulls_last(), Todo.created_at)


@router.get("/todos")
def list_todos(c: CurrentCaller, s: DB, start: date | None = None, end: date | None = None, done: bool | None = None,
               ticket_id: uuid.UUID | None = None):
    """Your to-dos. Without dates: everything not done plus what was done in the last week."""
    q = select(Todo).where(Todo.user_id == c.user.id)
    if start:
        q = q.where(Todo.day >= start)
    if end:
        q = q.where(Todo.day <= end)
    if done is not None:
        q = q.where(Todo.done_at.is_not(None) if done else Todo.done_at.is_(None))
    if ticket_id:
        q = q.where(Todo.ticket_id == ticket_id)
    return todos_json(s, list(s.scalars(_order(q))))


class TodoBody(BaseModel):
    id: uuid.UUID | None = None
    title: str = Field(min_length=1, max_length=200)
    note: str = Field(default="", max_length=5000)
    day: date | None = None
    start_time: time | None = None
    duration_min: int | None = Field(default=None, ge=1, le=24 * 60)
    site_id: uuid.UUID | None = None
    ticket_id: uuid.UUID | None = None
    done: bool = False


def _check(s: Session, c: Caller, body: TodoBody) -> None:
    if body.site_id and s.get(Site, body.site_id) is None:
        raise not_found("That site")
    if body.ticket_id:
        t = s.get(Ticket, body.ticket_id)
        if t is None or not can_see(c, t, s):
            raise not_found("That ticket")
    if body.start_time and not body.day:
        raise bad_request("A time needs a day.")


def _todo(s: Session, c: Caller, todo_id: uuid.UUID) -> Todo:
    t = s.get(Todo, todo_id)
    if t is None or t.user_id != c.user.id:
        raise not_found("That to-do")
    return t


@router.post("/todos", status_code=201)
def create_todo(body: TodoBody, c: CurrentCaller, s: DB):
    if body.id and (existing := s.get(Todo, body.id)):
        if existing.user_id == c.user.id:
            return todos_json(s, [existing])[0]  # a retry from the phone
    _check(s, c, body)
    site_id = body.site_id
    if body.ticket_id and not site_id:
        site_id = s.get(Ticket, body.ticket_id).site_id  # a ticket's site comes along
    last = s.scalar(select(func.max(Todo.position)).where(Todo.user_id == c.user.id, Todo.day == body.day
                                                          if body.day else Todo.day.is_(None)))
    t = Todo(user_id=c.user.id, title=body.title.strip(), note=body.note.strip(), day=body.day,
             start_time=body.start_time, duration_min=body.duration_min, site_id=site_id, ticket_id=body.ticket_id,
             position=(last or 0) + 1, done_at=now() if body.done else None)
    if body.id:
        t.id = body.id
    s.add(t)
    s.flush()
    s.refresh(t)
    return todos_json(s, [t])[0]


@router.put("/todos/{todo_id}")
def update_todo(todo_id: uuid.UUID, body: TodoBody, c: CurrentCaller, s: DB):
    t = _todo(s, c, todo_id)
    _check(s, c, body)
    if body.day != t.day:
        last = s.scalar(select(func.max(Todo.position)).where(Todo.user_id == c.user.id, Todo.day == body.day
                                                              if body.day else Todo.day.is_(None)))
        t.position = (last or 0) + 1
    t.title, t.note, t.day, t.start_time = body.title.strip(), body.note.strip(), body.day, body.start_time
    t.duration_min, t.site_id, t.ticket_id = body.duration_min, body.site_id, body.ticket_id
    if body.done != (t.done_at is not None):
        t.done_at = now() if body.done else None
    t.updated_at = now()
    s.flush()
    s.refresh(t)
    return todos_json(s, [t])[0]


class DoneBody(BaseModel):
    done: bool = True


@router.post("/todos/{todo_id}/done")
def tick(todo_id: uuid.UUID, body: DoneBody, c: CurrentCaller, s: DB):
    """Ticks a to-do off (or back on)."""
    t = _todo(s, c, todo_id)
    if body.done != (t.done_at is not None):
        t.done_at = now() if body.done else None
        t.updated_at = now()
    s.flush()
    s.refresh(t)
    return todos_json(s, [t])[0]


@router.delete("/todos/{todo_id}")
def delete_todo(todo_id: uuid.UUID, c: CurrentCaller, s: DB):
    t = _todo(s, c, todo_id)
    tombstone(s, "todos", t.id)
    s.delete(t)
    return {"ok": True}


class OrderBody(BaseModel):
    ids: list[uuid.UUID] = Field(min_length=1, max_length=500)


@router.post("/todos/reorder")
def reorder(body: OrderBody, c: CurrentCaller, s: DB):
    """The order of operations: the to-dos given, first to last."""
    for i, tid in enumerate(body.ids):
        t = _todo(s, c, tid)
        t.position = i + 1
        t.updated_at = now()
    return {"ok": True}


@router.get("/calendar")
def calendar(c: CurrentCaller, s: DB, start: date, end: date):
    """Your to-dos and the open tickets due for you (assigned or following) between two days."""
    if end < start or (end - start).days > 120:
        raise bad_request("Pick up to four months.")
    todos = s.scalars(_order(select(Todo).where(Todo.user_id == c.user.id, Todo.day >= start, Todo.day <= end))).all()
    mine = select(TicketFollower.ticket_id).where(TicketFollower.user_id == c.user.id)
    closed = closed_keys(s)
    due = s.scalars(select(Ticket).where(Ticket.due_date >= start, Ticket.due_date <= end, Ticket.status.notin_(closed),
                                         or_(Ticket.assignee_id == c.user.id, Ticket.id.in_(mine)))
                    .order_by(Ticket.due_date, Ticket.due_time.asc().nulls_last())).all()
    sites = {x.id: x.name for x in s.scalars(select(Site).where(Site.id.in_({t.site_id for t in due if t.site_id})))}
    return {"todos": todos_json(s, list(todos)),
            "due": [{"id": str(t.id), "number": t.number, "title": t.title, "due_date": t.due_date,
                     "due_time": t.due_time.strftime("%H:%M") if t.due_time else None, "site": sites.get(t.site_id),
                     "status": t.status, "overdue": _overdue(t, closed)} for t in due]}


# Summary of a ticket -------------------------------------------------------------------------------

def _plural(n: int, word: str) -> str:
    return f"{n} {word}{'' if n == 1 else 's'}"


@router.get("/tickets/{ticket_id}/summary")
def summary(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    """Where a ticket stands: what's done, what still needs doing, and the facts around it."""
    from .checklists import runs_summary
    t = _ticket(s, c, ticket_id)
    closed = closed_keys(s)
    is_closed = t.status in closed
    done: list[str] = []
    todo: list[str] = []

    parts = s.scalars(select(Item).where(Item.ticket_id == t.id).order_by(Item.name)).all()
    installed = [p for p in parts if p.status == "installed"]
    waiting = [p for p in parts if p.status != "installed"]
    if installed:
        done.append(f"{_plural(len(installed), 'part')} installed: " + ", ".join(
            f"{p.quantity:g} {p.unit} {p.name}" + (f" at {p.install_location}" if p.install_location else "")
            for p in installed))
    for p in waiting:
        todo.append(f"Install {p.quantity:g} {p.unit} {p.name} (on the ticket, not installed yet)")

    for p in parts:
        for r in runs_summary(s, p.id):
            if r["status"] == "done":
                done.append(f"Checklist \"{r['name']}\" on {p.name} finished")
            else:
                todo.append(f"Checklist \"{r['name']}\" on {p.name}: {r['answered']} of {r['total']} answered")

    todos = s.scalars(select(Todo).where(Todo.ticket_id == t.id).order_by(Todo.day.asc().nulls_last(),
                                                                          Todo.position)).all()
    owners = _names(s, [x.user_id for x in todos])
    finished = [x for x in todos if x.done_at]
    if finished:
        done.append(f"{_plural(len(finished), 'to-do')} ticked off: " + ", ".join(x.title for x in finished))
    for x in todos:
        if not x.done_at:
            when = x.day.strftime("%a %d %b") if x.day else "no day yet"
            if x.start_time:
                when += f" {x.start_time:%H:%M}"
            todo.append(f"{x.title} ({owners.get(x.user_id, '')}, {when})")

    if not is_closed and t.due_date:
        due = f"{t.due_date:%a %d %b}" + (f" {t.due_time:%H:%M}" if t.due_time else "")
        todo.append(("Overdue: was due " if _overdue(t, closed) else "Due ") + due)
    if not is_closed and t.assignee_id is None:
        todo.append("Nobody has it yet: send it to someone")

    absorbed = s.scalars(select(Ticket).where(Ticket.absorbed_into_id == t.id)).all()
    if absorbed:
        done.append("Absorbed: " + ", ".join(f"{a.number} {a.title}" for a in absorbed))

    logged = select(TimeEntry).where(TimeEntry.ticket_id == t.id, TimeEntry.ended_at.is_not(None))
    minutes = sum(int((e.ended_at - e.started_at).total_seconds() // 60) for e in s.scalars(logged))
    workers = _names(s, s.scalars(select(TimeEntry.user_id).where(TimeEntry.ticket_id == t.id)).all())
    notes = s.scalar(select(func.count()).select_from(Note).where(Note.ticket_id == t.id)) or 0
    photos = s.scalar(select(func.count()).select_from(Media).where(Media.ticket_id == t.id)) or 0
    last = s.scalar(select(TicketEvent).where(TicketEvent.ticket_id == t.id).order_by(TicketEvent.created_at.desc())
                    .limit(1))
    last_note = s.scalar(select(Note).where(Note.ticket_id == t.id).order_by(Note.created_at.desc()).limit(1))
    assignee = s.get(User, t.assignee_id) if t.assignee_id else None
    return {
        "number": t.number, "title": t.title, "status": status_label(s, t.status), "closed": is_closed,
        "assignee": activity.name_of(assignee) or None, "overdue": _overdue(t, closed),
        "done": done, "todo": [] if is_closed and not waiting else todo,
        "time_minutes": minutes, "worked_by": sorted(set(workers.values())), "notes": notes, "photos": photos,
        "last_note": {"body": last_note.body[:300], "at": last_note.created_at} if last_note else None,
        "last_change": {"actor": last.actor_name, "action": last.action, "at": last.created_at} if last else None,
        "opened": t.created_at, "today": today(),
    }
