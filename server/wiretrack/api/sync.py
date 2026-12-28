"""Delta sync: the phone keeps a copy of everything the person can see, and asks only for what changed.

Every synced row carries `rev` from one shared sequence (bumped by a trigger on every change), and deletions leave a
tombstone with its own rev. The phone keeps one cursor per kind and asks for rows with a higher rev, a page at a time:

  GET /api/sync/tickets?since=N   tickets as GET /api/tickets/{id} shows them (notes, photos, history, links), when the
                                  ticket or anything on it changed
  GET /api/sync/sites?since=N     GET /api/sync/items?since=N   GET /api/sync/time?since=N   GET /api/sync/todos?since=N
  GET /api/sync/deleted?since=N   [{table, id}] removed since
  GET /api/sync/ticket-ids        every ticket the person can see now, so the phone drops ones it may no longer see
                                  (assigned to someone else) and fetches ones it can newly see (followed, queued)
  GET /api/sync/tickets?ids=a,b   those tickets, whatever their rev

Each page answers {rows, next, more}: store the rows, then ask again with since=next while more is true.
"""

import uuid

from fastapi import APIRouter, Query
from sqlalchemy import func, or_, select, text, union_all
from sqlalchemy.orm import Session

from ..auth import Caller, CurrentCaller
from ..db import DB
from ..errors import ApiError, bad_request
from ..models import (
    Item,
    Media,
    Note,
    QueueMember,
    Site,
    Ticket,
    TicketEvent,
    TicketFollower,
    TicketLink,
    TimeEntry,
    Todo,
    Tombstone,
)
from . import inventory, plan, time, work

router = APIRouter(prefix="/api/sync")

MAX_PAGE = 500


# The key bump_rev() (migration 0011) locks while a change is on its way, with the rev it started from
REV_LOCK = 0x57545256


def ceiling(s: Session) -> int:
    """The highest rev that's safe to hand out.

    Revs are given out when a row changes but show up when its transaction commits, so a slow change can appear below
    ones already sent, and a phone past that point would never ask for it. Anything above the oldest change still on
    its way waits for the next sync. The order matters: the sequence first, then the locks, then the rows.
    """
    top = s.scalar(text("SELECT last_value FROM sync_rev"))
    oldest = s.scalar(text("SELECT min(objid::bigint) FROM pg_locks WHERE locktype = 'advisory' AND objsubid = 1 "
                           "AND classid::bigint = :key AND database = (SELECT oid FROM pg_database WHERE "
                           "datname = current_database())"), {"key": REV_LOCK})
    return min(top, oldest) if oldest is not None else top


def _page(rows: list, revs: list[int], since: int, limit: int) -> dict:
    return {"rows": rows, "next": max(revs) if revs else since, "more": len(revs) >= limit}


def _visible_tickets(c: Caller):
    """The tickets this person can see, as a query (the same rule as the ticket list)."""
    q = select(Ticket.id)
    if not c.has("tickets.view_all"):
        mine = select(TicketFollower.ticket_id).where(TicketFollower.user_id == c.user.id)
        queues = select(QueueMember.queue_id).where(QueueMember.user_id == c.user.id)
        q = q.where(or_(Ticket.assignee_id == c.user.id, Ticket.assignee_id.is_(None), Ticket.created_by == c.user.id,
                        Ticket.id.in_(mine), Ticket.queue_id.in_(queues)))
    return q


def _ticket_rows(s: Session, c: Caller, ids) -> list[dict]:
    out = []
    for tid in ids:
        try:
            out.append(work.get_ticket(tid, c, s))
        except ApiError:
            continue  # gone, or no longer visible
    return out


@router.get("/tickets")
def sync_tickets(c: CurrentCaller, s: DB, since: int = 0, limit: int = Query(default=200, ge=1, le=MAX_PAGE),
                 ids: str = ""):
    if not c.has("tickets.view"):
        return {"rows": [], "next": since, "more": False}
    if ids:
        try:
            wanted = [uuid.UUID(x) for x in ids.split(",") if x][:MAX_PAGE]
        except ValueError:
            raise bad_request("Those ticket ids aren't valid.")
        return {"rows": _ticket_rows(s, c, wanted), "next": since, "more": False}
    top = ceiling(s)
    # The highest rev of each ticket and of everything on it, for tickets that changed since
    parts = union_all(
        select(Ticket.id.label("tid"), Ticket.rev.label("rev")).where(Ticket.rev > since, Ticket.rev <= top),
        select(Note.ticket_id, Note.rev).where(Note.rev > since, Note.rev <= top),
        select(Media.ticket_id, Media.rev).where(Media.rev > since, Media.rev <= top,
                                                    Media.ticket_id.is_not(None)),
        select(TicketEvent.ticket_id, TicketEvent.rev).where(TicketEvent.rev > since, TicketEvent.rev <= top),
        select(TicketLink.from_id, TicketLink.rev).where(TicketLink.rev > since, TicketLink.rev <= top),
        select(TicketLink.to_id, TicketLink.rev).where(TicketLink.rev > since, TicketLink.rev <= top),
    ).subquery()
    changed = (select(parts.c.tid, func.max(parts.c.rev).label("rev")).group_by(parts.c.tid)
               .order_by(func.max(parts.c.rev)).limit(limit))
    rows = s.execute(changed).all()
    visible = set(s.scalars(_visible_tickets(c).where(Ticket.id.in_([r.tid for r in rows])))) if rows else set()
    return _page(_ticket_rows(s, c, [r.tid for r in rows if r.tid in visible]), [r.rev for r in rows], since, limit)


@router.get("/ticket-ids")
def sync_ticket_ids(c: CurrentCaller, s: DB):
    if not c.has("tickets.view"):
        return {"ids": []}
    return {"ids": [str(x) for x in s.scalars(_visible_tickets(c))]}


@router.get("/sites")
def sync_sites(c: CurrentCaller, s: DB, since: int = 0, limit: int = Query(default=MAX_PAGE, ge=1, le=MAX_PAGE)):
    if not c.has("sites.view"):
        return {"rows": [], "next": since, "more": False}
    sites = s.scalars(select(Site).where(Site.rev > since, Site.rev <= ceiling(s))
                      .order_by(Site.rev).limit(limit)).all()
    return _page([work.site_json(x) for x in sites], [x.rev for x in sites], since, limit)


@router.get("/items")
def sync_items(c: CurrentCaller, s: DB, since: int = 0, limit: int = Query(default=200, ge=1, le=MAX_PAGE)):
    if not c.has("inventory.view"):
        return {"rows": [], "next": since, "more": False}
    top = ceiling(s)
    parts = union_all(
        select(Item.id.label("iid"), Item.rev.label("rev")).where(Item.rev > since, Item.rev <= top),
        select(Media.item_id, Media.rev).where(Media.rev > since, Media.rev <= top,
                                                  Media.item_id.is_not(None)),
    ).subquery()
    rows = s.execute(select(parts.c.iid, func.max(parts.c.rev).label("rev")).group_by(parts.c.iid)
                     .order_by(func.max(parts.c.rev)).limit(limit)).all()
    out = []
    for r in rows:
        try:
            out.append(inventory.get_item(r.iid, c, s))
        except ApiError:
            continue
    return _page(out, [r.rev for r in rows], since, limit)


@router.get("/time")
def sync_time(c: CurrentCaller, s: DB, since: int = 0, limit: int = Query(default=MAX_PAGE, ge=1, le=MAX_PAGE)):
    if not c.has("time.track"):
        return {"rows": [], "next": since, "more": False}
    q = select(TimeEntry).where(TimeEntry.rev > since, TimeEntry.rev <= ceiling(s))
    if not c.has("time.view_all"):
        q = q.where(TimeEntry.user_id == c.user.id)
    entries = list(s.scalars(q.order_by(TimeEntry.rev).limit(limit)))
    return _page(time.entries_json(s, entries), [e.rev for e in entries], since, limit)


@router.get("/todos")
def sync_todos(c: CurrentCaller, s: DB, since: int = 0, limit: int = Query(default=MAX_PAGE, ge=1, le=MAX_PAGE)):
    todos = list(s.scalars(select(Todo).where(Todo.user_id == c.user.id, Todo.rev > since, Todo.rev <= ceiling(s))
                           .order_by(Todo.rev).limit(limit)))
    return _page(plan.todos_json(s, todos), [t.rev for t in todos], since, limit)


@router.get("/deleted")
def sync_deleted(c: CurrentCaller, s: DB, since: int = 0, limit: int = Query(default=MAX_PAGE, ge=1, le=MAX_PAGE)):
    rows = s.scalars(select(Tombstone).where(Tombstone.rev > since, Tombstone.rev <= ceiling(s))
                     .order_by(Tombstone.rev).limit(limit)).all()
    return _page([{"table": r.table, "id": str(r.row_id)} for r in rows], [r.rev for r in rows], since, limit)

