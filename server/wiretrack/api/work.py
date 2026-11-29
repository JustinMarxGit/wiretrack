"""Sites, tickets and notes.

Tickets are numbered per day, 20261129-1, 20261129-2, …, from a counter row that is bumped
atomically (INSERT … ON CONFLICT DO UPDATE … RETURNING), so two phones creating tickets at the
same moment always get different numbers. The day is the server's local date, or the date
the phone made the ticket when it was offline (up to a week back).
"""

import uuid
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Query, Request
from pydantic import BaseModel, Field
from sqlalchemy import func, or_, select, text
from sqlalchemy.orm import Session

from .. import audit, config, settings
from ..auth import Caller, CurrentCaller, client_ip, now, requires
from ..db import DB
from ..errors import bad_request, forbidden, not_found
from ..models import Media, Note, Site, Ticket, Tombstone, User

router = APIRouter(prefix="/api")

PRIORITIES = ["low", "normal", "high", "urgent"]

settings.DEFAULTS["tickets"] = {
    "statuses": [
        {"key": "open", "label": "Open", "closed": False},
        {"key": "in_progress", "label": "In progress", "closed": False},
        {"key": "waiting", "label": "Waiting for parts", "closed": False},
        {"key": "done", "label": "Done", "closed": True},
        {"key": "closed", "label": "Closed", "closed": True},
    ],
}


def statuses(s: Session) -> list[dict]:
    return settings.get(s, "tickets")["statuses"]


def closed_keys(s: Session) -> set[str]:
    return {st["key"] for st in statuses(s) if st["closed"]}


def today() -> date:
    try:
        return datetime.now(ZoneInfo(config.TIMEZONE)).date()
    except Exception:
        return datetime.now().date()


def tombstone(s: Session, table: str, row_id: uuid.UUID) -> None:
    s.add(Tombstone(table=table, row_id=row_id))


def _ref(obj, name: str) -> dict | None:
    return {"id": str(obj.id), "name": name} if obj is not None else None


def _uuid_or_400(value: str | None, what: str) -> uuid.UUID | None:
    if value in (None, ""):
        return None
    try:
        return uuid.UUID(str(value))
    except ValueError:
        raise bad_request(f"That {what} id isn't valid.")


@router.get("/meta")
def meta(c: CurrentCaller, s: DB):
    """Lists the app needs for pickers."""
    return {"statuses": statuses(s), "priorities": PRIORITIES, "server_time": now(), "today": today()}


@router.get("/people")
def people(c: requires("tickets.view"), s: DB):
    """Who tickets can be assigned to."""
    users = s.scalars(select(User).where(User.disabled.is_(False)).order_by(User.display_name, User.username)).all()
    return [{"id": str(u.id), "name": u.display_name or u.username, "username": u.username} for u in users]


# Sites -----------------------------------------------------------------------------------------

def site_json(site: Site, tickets_open: int | None = None) -> dict:
    out = {
        "id": str(site.id), "name": site.name, "address": site.address, "customer_name": site.customer_name,
        "customer_phone": site.customer_phone, "notes": site.notes, "latitude": site.latitude,
        "longitude": site.longitude, "radius_m": site.radius_m, "archived": site.archived,
        "created_at": site.created_at, "updated_at": site.updated_at, "rev": site.rev,
    }
    if tickets_open is not None:
        out["tickets_open"] = tickets_open
    return out


class SiteBody(BaseModel):
    id: uuid.UUID | None = None  # the phone may choose it (offline creation)
    name: str = Field(min_length=1, max_length=200)
    address: str = Field(default="", max_length=2000)
    customer_name: str = Field(default="", max_length=200)
    customer_phone: str = Field(default="", max_length=50)
    notes: str = Field(default="", max_length=10000)
    latitude: float | None = Field(default=None, ge=-90, le=90)
    longitude: float | None = Field(default=None, ge=-180, le=180)
    radius_m: int = Field(default=100, ge=10, le=5000)
    archived: bool = False


@router.get("/sites")
def list_sites(c: requires("sites.view"), s: DB, q: str = "", archived: bool = False):
    query = select(Site).order_by(func.lower(Site.name))
    if not archived:
        query = query.where(Site.archived.is_(False))
    if q.strip():
        like = f"%{q.strip()}%"
        query = query.where(or_(Site.name.ilike(like), Site.address.ilike(like), Site.customer_name.ilike(like)))
    sites = s.scalars(query).all()
    closed = closed_keys(s)
    counts = dict(s.execute(select(Ticket.site_id, func.count()).where(Ticket.status.notin_(closed))
                            .group_by(Ticket.site_id)).all())
    return [site_json(x, counts.get(x.id, 0)) for x in sites]


@router.post("/sites", status_code=201)
def create_site(body: SiteBody, c: requires("sites.edit"), request: Request, s: DB):
    if body.id and s.get(Site, body.id):
        return site_json(s.get(Site, body.id))  # the phone retried; it was already made
    site = Site(**body.model_dump(exclude={"id"}), created_by=c.user.id)
    if body.id:
        site.id = body.id
    s.add(site)
    s.flush()
    s.refresh(site)
    audit.record(s, "site_created", actor=c.user, ip=client_ip(request), target_type="site", target_id=site.id,
                 name=site.name)
    return site_json(site, 0)


def _site(s: Session, site_id: uuid.UUID) -> Site:
    site = s.get(Site, site_id)
    if site is None:
        raise not_found("That site")
    return site


@router.get("/sites/{site_id}")
def get_site(site_id: uuid.UUID, c: requires("sites.view"), s: DB):
    return site_json(_site(s, site_id))


@router.put("/sites/{site_id}")
def update_site(site_id: uuid.UUID, body: SiteBody, c: requires("sites.edit"), s: DB):
    site = _site(s, site_id)
    for k, v in body.model_dump(exclude={"id"}).items():
        setattr(site, k, v)
    site.updated_at = now()
    s.flush()
    s.refresh(site)
    return site_json(site)


def _site_usage(s: Session, site_id: uuid.UUID) -> dict:
    from ..models import Item, TimeEntry

    def count(model, *where):
        return s.scalar(select(func.count()).select_from(model).where(*where)) or 0
    return {"tickets": count(Ticket, Ticket.site_id == site_id), "items": count(Item, Item.site_id == site_id),
            "time_entries": count(TimeEntry, TimeEntry.site_id == site_id),
            "photos": count(Media, Media.site_id == site_id)}


@router.get("/sites/{site_id}/usage")
def site_usage(site_id: uuid.UUID, c: requires("sites.delete"), s: DB):
    """What deleting a site touches, so the app can say so before anyone confirms."""
    return _site_usage(s, _site(s, site_id).id)


@router.delete("/sites/{site_id}")
def delete_site(site_id: uuid.UUID, c: requires("sites.delete"), request: Request, s: DB, confirm: str = ""):
    """Deleting needs the site's name typed again (?confirm=Smith House), so a slip can't do it.

    Tickets, time entries and installed items stay, without a site; the site's own photos and visits go.
    """
    from ..models import Item, ItemEvent
    from .media import remove_files
    site = _site(s, site_id)
    if " ".join(confirm.split()).lower() != " ".join(site.name.split()).lower():
        raise bad_request(f"Type the site's name ({site.name}) to delete it.", "confirm_name")
    usage = _site_usage(s, site.id)
    # Items installed there keep a line in their history saying where they were
    for item in s.scalars(select(Item).where(Item.site_id == site.id)):
        s.add(ItemEvent(item_id=item.id, actor_id=c.user.id, actor_name=c.user.display_name or c.user.username,
                        action="site_deleted", details={"site": site.name}))
    media = s.scalars(select(Media).where(Media.site_id == site.id)).all()
    for m in media:
        tombstone(s, "media", m.id)
    audit.record(s, "site_deleted", actor=c.user, ip=client_ip(request), target_type="site", target_id=site.id,
                 name=site.name, **usage)
    tombstone(s, "sites", site.id)
    s.delete(site)
    s.flush()
    remove_files(media)
    return {"ok": True, **usage}


# Tickets ---------------------------------------------------------------------------------------

def next_number(s: Session, day: date) -> tuple[int, str]:
    seq = s.execute(text(
        "INSERT INTO ticket_counters (day, last) VALUES (:day, 1) "
        "ON CONFLICT (day) DO UPDATE SET last = ticket_counters.last + 1 RETURNING last"), {"day": day}).scalar_one()
    return seq, f"{day:%Y%m%d}-{seq}"


def can_see(c: Caller, t: Ticket) -> bool:
    return c.has("tickets.view") and (c.has("tickets.view_all") or c.user.id in (t.assignee_id, t.created_by))


def _ticket(s: Session, c: Caller, ticket_id: uuid.UUID) -> Ticket:
    t = s.get(Ticket, ticket_id)
    if t is None or not can_see(c, t):
        raise not_found("That ticket")
    return t


def _names(s: Session, ids) -> dict:
    ids = {i for i in ids if i}
    if not ids:
        return {}
    return {u.id: (u.display_name or u.username) for u in s.scalars(select(User).where(User.id.in_(ids)))}


def ticket_json(s: Session, t: Ticket, names: dict, sites: dict, counts: dict | None = None) -> dict:
    site = sites.get(t.site_id)
    out = {
        "id": str(t.id), "number": t.number, "title": t.title, "description": t.description,
        "status": t.status, "priority": t.priority,
        "site": {"id": str(site.id), "name": site.name} if site else None,
        "assignee": {"id": str(t.assignee_id), "name": names.get(t.assignee_id, "")} if t.assignee_id else None,
        "created_by": names.get(t.created_by, ""), "due_date": t.due_date, "tags": t.tags,
        "created_at": t.created_at, "updated_at": t.updated_at, "closed_at": t.closed_at, "rev": t.rev,
    }
    if counts is not None:
        out["notes"], out["media"] = counts.get(("n", t.id), 0), counts.get(("m", t.id), 0)
    return out


def _render(s: Session, tickets: list[Ticket], with_counts: bool = True) -> list[dict]:
    names = _names(s, [t.assignee_id for t in tickets] + [t.created_by for t in tickets])
    site_ids = {t.site_id for t in tickets if t.site_id}
    sites = {x.id: x for x in s.scalars(select(Site).where(Site.id.in_(site_ids)))} if site_ids else {}
    counts: dict = {}
    if with_counts and tickets:
        ids = [t.id for t in tickets]
        for tid, n in s.execute(select(Note.ticket_id, func.count()).where(Note.ticket_id.in_(ids))
                                .group_by(Note.ticket_id)):
            counts[("n", tid)] = n
        for tid, n in s.execute(select(Media.ticket_id, func.count()).where(Media.ticket_id.in_(ids))
                                .group_by(Media.ticket_id)):
            counts[("m", tid)] = n
    return [ticket_json(s, t, names, sites, counts if with_counts else None) for t in tickets]


@router.get("/tickets")
def list_tickets(c: requires("tickets.view"), s: DB, q: str = "", status: str = "", open: bool | None = None,
                 site_id: uuid.UUID | None = None, assignee: str = "", limit: int = Query(default=100, le=500),
                 offset: int = 0):
    query = select(Ticket)
    if not c.has("tickets.view_all"):
        query = query.where(or_(Ticket.assignee_id == c.user.id, Ticket.created_by == c.user.id))
    if status:
        query = query.where(Ticket.status.in_([x for x in status.split(",") if x]))
    if open is not None:
        closed = closed_keys(s)
        query = query.where(Ticket.status.notin_(closed) if open else Ticket.status.in_(closed))
    if site_id:
        query = query.where(Ticket.site_id == site_id)
    if assignee == "me":
        query = query.where(Ticket.assignee_id == c.user.id)
    elif assignee == "none":
        query = query.where(Ticket.assignee_id.is_(None))
    elif assignee:
        query = query.where(Ticket.assignee_id == _uuid_or_400(assignee, "assignee"))
    if q.strip():
        like = f"%{q.strip()}%"
        query = query.outerjoin(Site, Site.id == Ticket.site_id).where(or_(
            Ticket.number.ilike(like), Ticket.title.ilike(like), Ticket.description.ilike(like), Site.name.ilike(like)))
    tickets = s.scalars(query.order_by(Ticket.updated_at.desc()).limit(limit).offset(offset)).all()
    return _render(s, list(tickets))


class NewTicket(BaseModel):
    id: uuid.UUID | None = None
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(default="", max_length=20000)
    status: str = "open"
    priority: str = "normal"
    site_id: uuid.UUID | None = None
    assignee_id: uuid.UUID | None = None
    due_date: date | None = None
    tags: list[str] = []
    # When the phone made it, if it was offline; decides the number's date
    created_on: date | None = None


def _check_fields(s: Session, c: Caller, status: str | None, priority: str | None, site_id, assignee_id,
                  current_assignee=None) -> None:
    if status is not None and status not in {st["key"] for st in statuses(s)}:
        raise bad_request("Unknown status.")
    if priority is not None and priority not in PRIORITIES:
        raise bad_request("Priority must be low, normal, high or urgent.")
    if site_id is not None and s.get(Site, site_id) is None:
        raise not_found("That site")
    if assignee_id is not None and assignee_id != current_assignee:
        if assignee_id != c.user.id and not c.has("tickets.assign"):
            raise forbidden("You can only assign tickets to yourself.")
        target = s.get(User, assignee_id)
        if target is None or target.disabled:
            raise not_found("That person")


@router.post("/tickets", status_code=201)
def create_ticket(body: NewTicket, c: requires("tickets.create"), request: Request, s: DB):
    if body.id:
        existing = s.get(Ticket, body.id)
        if existing is not None:
            return _render(s, [existing])[0]  # a retry from the phone
    _check_fields(s, c, body.status, body.priority, body.site_id, body.assignee_id)
    day = today()
    if body.created_on and day - timedelta(days=7) <= body.created_on <= day:
        day = body.created_on
    seq, number = next_number(s, day)
    t = Ticket(number=number, day=day, seq=seq, title=body.title.strip(), description=body.description,
               status=body.status, priority=body.priority, site_id=body.site_id, assignee_id=body.assignee_id,
               due_date=body.due_date, tags=[x.strip() for x in body.tags if x.strip()][:20], created_by=c.user.id)
    if body.id:
        t.id = body.id
    if t.status in closed_keys(s):
        t.closed_at = now()
    s.add(t)
    s.flush()
    s.refresh(t)
    audit.record(s, "ticket_created", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=t.id,
                 number=number)
    return _render(s, [t])[0]


def note_json(n: Note, names: dict) -> dict:
    return {"id": str(n.id), "ticket_id": str(n.ticket_id), "author": names.get(n.author_id, ""),
            "author_id": str(n.author_id) if n.author_id else None, "body": n.body, "visibility": n.visibility,
            "created_at": n.created_at, "edited_at": n.edited_at, "rev": n.rev}


def media_json(m: Media) -> dict:
    return {"id": str(m.id), "ticket_id": str(m.ticket_id) if m.ticket_id else None, "kind": m.kind,
            "content_type": m.content_type, "size": m.size, "width": m.width, "height": m.height,
            "duration_ms": m.duration_ms, "caption": m.caption, "taken_at": m.taken_at, "has_thumb": bool(m.thumb_path),
            "created_at": m.created_at, "rev": m.rev}


@router.get("/tickets/{ticket_id}")
def get_ticket(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    t = _ticket(s, c, ticket_id)
    out = _render(s, [t])[0]
    notes = s.scalars(select(Note).where(Note.ticket_id == t.id).order_by(Note.created_at)).all()
    names = _names(s, [n.author_id for n in notes])
    out["notes_list"] = [note_json(n, names) for n in notes]
    out["media_list"] = [media_json(m) for m in
                         s.scalars(select(Media).where(Media.ticket_id == t.id).order_by(Media.created_at)).all()]
    return out


class TicketChange(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=200)
    description: str | None = Field(default=None, max_length=20000)
    status: str | None = None
    priority: str | None = None
    site_id: uuid.UUID | None = None
    clear_site: bool = False
    assignee_id: uuid.UUID | None = None
    clear_assignee: bool = False
    due_date: date | None = None
    clear_due_date: bool = False
    tags: list[str] | None = None


@router.patch("/tickets/{ticket_id}")
def update_ticket(ticket_id: uuid.UUID, body: TicketChange, c: requires("tickets.edit"), request: Request, s: DB):
    t = _ticket(s, c, ticket_id)
    _check_fields(s, c, body.status, body.priority, body.site_id, body.assignee_id, t.assignee_id)
    if body.clear_assignee and t.assignee_id not in (None, c.user.id) and not c.has("tickets.assign"):
        raise forbidden("You can't take someone else off a ticket.")
    changes = body.model_dump(exclude_none=True, exclude={"clear_site", "clear_assignee", "clear_due_date"})
    if "title" in changes:
        changes["title"] = changes["title"].strip()
    if "tags" in changes:
        changes["tags"] = [x.strip() for x in changes["tags"] if x.strip()][:20]
    for k, v in changes.items():
        setattr(t, k, v)
    if body.clear_site:
        t.site_id = None
    if body.clear_assignee:
        t.assignee_id = None
    if body.clear_due_date:
        t.due_date = None
    if "status" in changes:
        closed = closed_keys(s)
        if t.status in closed and t.closed_at is None:
            t.closed_at = now()
        elif t.status not in closed:
            t.closed_at = None
        audit.record(s, "ticket_status", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=t.id,
                     number=t.number, status=t.status)
    t.updated_at = now()
    s.flush()
    s.refresh(t)
    return _render(s, [t])[0]


@router.delete("/tickets/{ticket_id}")
def delete_ticket(ticket_id: uuid.UUID, c: requires("tickets.delete"), request: Request, s: DB, confirm: str = ""):
    """Deleting needs the ticket number typed again (?confirm=20261129-1), so a slip can't do it."""
    from .media import remove_files
    t = _ticket(s, c, ticket_id)
    if confirm.strip() != t.number:
        raise bad_request(f"Type the ticket number ({t.number}) to delete it.", "confirm_number")
    media = s.scalars(select(Media).where(Media.ticket_id == t.id)).all()
    for m in media:
        tombstone(s, "media", m.id)
    for n in s.scalars(select(Note.id).where(Note.ticket_id == t.id)):
        tombstone(s, "notes", n)
    tombstone(s, "tickets", t.id)
    audit.record(s, "ticket_deleted", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=t.id,
                 number=t.number, title=t.title)
    s.delete(t)
    s.flush()
    remove_files(media)
    return {"ok": True}


# Notes ------------------------------------------------------------------------------------------

class NoteBody(BaseModel):
    id: uuid.UUID | None = None
    body: str = Field(min_length=1, max_length=20000)
    visibility: str = "internal"


@router.post("/tickets/{ticket_id}/notes", status_code=201)
def add_note(ticket_id: uuid.UUID, body: NoteBody, c: requires("tickets.edit"), s: DB):
    t = _ticket(s, c, ticket_id)
    if body.visibility not in ("internal", "external"):
        raise bad_request("visibility must be internal or external.")
    if body.id and (existing := s.get(Note, body.id)):
        return note_json(existing, _names(s, [existing.author_id]))
    n = Note(ticket_id=t.id, author_id=c.user.id, body=body.body.strip(), visibility=body.visibility)
    if body.id:
        n.id = body.id
    s.add(n)
    t.updated_at = now()
    s.flush()
    s.refresh(n)
    return note_json(n, {c.user.id: c.user.display_name or c.user.username})


def _note(s: Session, c: Caller, note_id: uuid.UUID) -> Note:
    n = s.get(Note, note_id)
    if n is None:
        raise not_found("That note")
    _ticket(s, c, n.ticket_id)
    if n.author_id != c.user.id and not c.has("tickets.delete"):
        raise forbidden("You can only change your own notes.")
    return n


class NoteChange(BaseModel):
    body: str = Field(min_length=1, max_length=20000)


@router.patch("/notes/{note_id}")
def edit_note(note_id: uuid.UUID, body: NoteChange, c: requires("tickets.edit"), s: DB):
    n = _note(s, c, note_id)
    n.body = body.body.strip()
    n.edited_at = now()
    s.flush()
    s.refresh(n)
    return note_json(n, _names(s, [n.author_id]))


@router.delete("/notes/{note_id}")
def delete_note(note_id: uuid.UUID, c: requires("tickets.edit"), s: DB):
    n = _note(s, c, note_id)
    tombstone(s, "notes", n.id)
    s.delete(n)
    return {"ok": True}
