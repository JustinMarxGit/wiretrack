"""Sites, tickets and notes.

Tickets are numbered per day, 20261129-1, 20261129-2, …, from a counter row that is bumped
atomically (INSERT … ON CONFLICT DO UPDATE … RETURNING), so two phones creating tickets at the
same moment always get different numbers. The day is the server's local date, or the date
the phone made the ticket when it was offline (up to a week back).
"""

import uuid
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Query, Request
from pydantic import BaseModel, Field
from sqlalchemy import func, or_, select, text
from sqlalchemy.orm import Session

from .. import activity, audit, config, settings, workflow
from ..auth import Caller, CurrentCaller, client_ip, now, requires
from ..db import DB
from ..errors import bad_request, conflict, forbidden, not_found
from ..models import (
    Media,
    Note,
    Queue,
    QueueMember,
    Site,
    Ticket,
    TicketEvent,
    TicketFollower,
    TicketLink,
    Tombstone,
    User,
)

router = APIRouter(prefix="/api")

PRIORITIES = ["low", "normal", "high", "urgent"]

settings.DEFAULTS["tickets"] = {
    "statuses": [
        {"key": "open", "label": "Open", "closed": False, "color": "#E8A10F"},
        {"key": "in_progress", "label": "In progress", "closed": False, "color": "#1565C0"},
        {"key": "waiting", "label": "Waiting for parts", "closed": False, "color": "#8E244D"},
        {"key": "done", "label": "Done", "closed": True, "color": "#2E7D32"},
        {"key": "closed", "label": "Closed", "closed": True, "color": "#6B6A64"},
    ],
}


def statuses(s: Session) -> list[dict]:
    return settings.get(s, "tickets")["statuses"]


def closed_keys(s: Session) -> set[str]:
    return {st["key"] for st in statuses(s) if st["closed"]}


def status_label(s: Session, key: str) -> str:
    return next((st["label"] for st in statuses(s) if st["key"] == key), key)


def closing_status(s: Session) -> str:
    """The status an absorbed ticket gets: "closed" if there is one, else the first closed status."""
    keys = [st["key"] for st in statuses(s) if st["closed"]]
    return "closed" if "closed" in keys else keys[0]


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
    mine = workflow.my_queues(s, c.user.id)
    queues = [{"id": str(q.id), "name": q.name, "color": q.color, "mine": q.id in mine}
              for q in s.scalars(select(Queue).order_by(Queue.name))]
    wf = workflow.get(s)
    return {"statuses": statuses(s), "priorities": PRIORITIES, "server_time": now(), "today": today(),
            "queues": queues, "workflow": {"statuses": wf.get("statuses", {}),
                                           "bypass": bool(wf.get("admins_bypass", True)) and c.has("settings.manage")}}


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


def can_see(c: Caller, t: Ticket, s: Session | None = None) -> bool:
    """Seeing every ticket needs tickets.view_all; otherwise your own, ones assigned to you, ones you follow, ones in
    your queues, and any ticket nobody is assigned to (so an unassigned ticket can never fall through the cracks)."""
    if not c.has("tickets.view"):
        return False
    if c.has("tickets.view_all") or t.assignee_id is None or c.user.id in (t.assignee_id, t.created_by):
        return True
    if s is not None and t.queue_id and s.get(QueueMember, (t.queue_id, c.user.id)) is not None:
        return True  # waiting in one of my queues
    return s is not None and s.get(TicketFollower, (t.id, c.user.id)) is not None


def _ticket(s: Session, c: Caller, ticket_id: uuid.UUID) -> Ticket:
    t = s.get(Ticket, ticket_id)
    if t is None or not can_see(c, t, s):
        raise not_found("That ticket")
    return t


def _names(s: Session, ids) -> dict:
    ids = {i for i in ids if i}
    if not ids:
        return {}
    return {u.id: (u.display_name or u.username) for u in s.scalars(select(User).where(User.id.in_(ids)))}


def _overdue(t: Ticket, closed: set[str]) -> bool:
    if t.due_date is None or t.status in closed:
        return False
    day = today()
    if t.due_date != day:
        return t.due_date < day
    if t.due_time is None:
        return False
    try:
        return datetime.now(ZoneInfo(config.TIMEZONE)).time() > t.due_time
    except Exception:
        return False


def ticket_json(s: Session, t: Ticket, names: dict, sites: dict, counts: dict | None = None,
                closed: set[str] | None = None, absorbed_into: dict | None = None, queues: dict | None = None) -> dict:
    site = sites.get(t.site_id)
    q = (queues or {}).get(t.queue_id) if t.queue_id else None
    out = {
        "id": str(t.id), "number": t.number, "title": t.title, "description": t.description,
        "status": t.status, "priority": t.priority,
        "site": {"id": str(site.id), "name": site.name} if site else None,
        "assignee": {"id": str(t.assignee_id), "name": names.get(t.assignee_id, "")} if t.assignee_id else None,
        "created_by": names.get(t.created_by, ""), "due_date": t.due_date,
        "due_time": t.due_time.strftime("%H:%M") if t.due_time else None,
        "overdue": _overdue(t, closed if closed is not None else closed_keys(s)), "tags": t.tags,
        "absorbed_into": (absorbed_into or {}).get(t.absorbed_into_id) if t.absorbed_into_id else None,
        "queue": {"id": str(q.id), "name": q.name, "color": q.color} if q else None,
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
    closed = closed_keys(s)
    parent_ids = {t.absorbed_into_id for t in tickets if t.absorbed_into_id}
    parents = {p.id: {"id": str(p.id), "number": p.number, "title": p.title}
               for p in s.scalars(select(Ticket).where(Ticket.id.in_(parent_ids)))} if parent_ids else {}
    queue_ids = {t.queue_id for t in tickets if t.queue_id}
    queues = {q.id: q for q in s.scalars(select(Queue).where(Queue.id.in_(queue_ids)))} if queue_ids else {}
    return [ticket_json(s, t, names, sites, counts if with_counts else None, closed, parents, queues) for t in tickets]


PRIORITY_ORDER = {"urgent": 0, "high": 1, "normal": 2, "low": 3}


def _seen_by(c: Caller):
    """Which tickets someone's lists show (the same rule as can_see); None: all of them."""
    if c.has("tickets.view_all"):
        return None
    return or_(Ticket.assignee_id == c.user.id, Ticket.assignee_id.is_(None), Ticket.created_by == c.user.id,
               Ticket.id.in_(select(TicketFollower.ticket_id).where(TicketFollower.user_id == c.user.id)),
               Ticket.queue_id.in_(select(QueueMember.queue_id).where(QueueMember.user_id == c.user.id)))


@router.get("/tickets/counts")
def ticket_counts(c: requires("tickets.view"), s: DB):
    """How many open tickets there are in each list, for the numbers beside them on the desktop."""
    day = today()
    query = select(func.count(), func.count().filter(Ticket.assignee_id == c.user.id),
                   func.count().filter(Ticket.assignee_id.is_(None)), func.count().filter(Ticket.due_date < day),
                   func.count().filter(Ticket.due_date == day)).where(Ticket.status.notin_(closed_keys(s)))
    queues = select(Ticket.queue_id, func.count()).where(Ticket.status.notin_(closed_keys(s)),
                                                         Ticket.queue_id.is_not(None)).group_by(Ticket.queue_id)
    if (seen := _seen_by(c)) is not None:
        query, queues = query.where(seen), queues.where(seen)
    total, mine, nobody, overdue, due_today = s.execute(query).one()
    return {"open": total, "mine": mine, "unassigned": nobody, "overdue": overdue, "today": due_today,
            "queues": {str(k): n for k, n in s.execute(queues)}}


@router.get("/tickets")
def list_tickets(c: requires("tickets.view"), s: DB, q: str = "", status: str = "", open: bool | None = None,
                 site_id: uuid.UUID | None = None, assignee: str = "", limit: int = Query(default=100, ge=1, le=500),
                 offset: int = Query(default=0, ge=0), sort: str = "updated", tag: str = "", due: str = "",
                 following: bool = False,
                 sent_to_me: bool = False, queue: str = "", priority: str = ""):
    query = select(Ticket)
    mine = select(TicketFollower.ticket_id).where(TicketFollower.user_id == c.user.id)
    my_queues = select(QueueMember.queue_id).where(QueueMember.user_id == c.user.id)
    if (seen := _seen_by(c)) is not None:
        query = query.where(seen)
    if priority:
        query = query.where(Ticket.priority.in_([x for x in priority.split(",") if x]))
    if queue == "mine":
        query = query.where(Ticket.queue_id.in_(my_queues))
    elif queue == "none":
        query = query.where(Ticket.queue_id.is_(None))
    elif queue:
        query = query.where(Ticket.queue_id == _uuid_or_400(queue, "queue"))
    if following:
        query = query.where(Ticket.id.in_(mine))
    if sent_to_me:
        sent = select(TicketEvent.ticket_id).where(TicketEvent.action == "sent",
                                                   TicketEvent.details["to_id"].astext == str(c.user.id))
        query = query.where(Ticket.id.in_(sent), Ticket.assignee_id == c.user.id)
    if tag.strip():
        query = query.where(Ticket.tags.contains([tag.strip()]))
    if due:
        day = today()
        if due not in ("overdue", "today", "week"):
            raise bad_request("due must be overdue, today or week.")
        query = query.where(Ticket.status.notin_(closed_keys(s)), Ticket.due_date.is_not(None))
        if due == "overdue":
            query = query.where(Ticket.due_date < day)
        elif due == "today":
            query = query.where(Ticket.due_date == day)
        else:
            query = query.where(Ticket.due_date >= day, Ticket.due_date <= day + timedelta(days=7))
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
    order = {
        "updated": [Ticket.updated_at.desc()],
        "created": [Ticket.created_at.desc()],
        "number": [Ticket.day.desc(), Ticket.seq.desc()],
        "due": [Ticket.due_date.asc().nulls_last(), Ticket.due_time.asc().nulls_last(), Ticket.updated_at.desc()],
        "priority": [func.array_position(text("ARRAY['urgent','high','normal','low']::varchar[]"), Ticket.priority),
                     Ticket.updated_at.desc()],
    }.get(sort)
    if order is None:
        raise bad_request("sort must be updated, created, number, due or priority.")
    tickets = s.scalars(query.order_by(*order).limit(limit).offset(offset)).all()
    return _render(s, list(tickets))


@router.get("/tickets/tags")
def ticket_tags(c: requires("tickets.view"), s: DB):
    """Tags already in use, for suggestions."""
    rows = s.execute(text("SELECT DISTINCT jsonb_array_elements_text(tags) AS t FROM tickets ORDER BY 1")).all()
    return [r[0] for r in rows]


class NewTicket(BaseModel):
    id: uuid.UUID | None = None
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(default="", max_length=20000)
    status: str = "open"
    priority: str = "normal"
    site_id: uuid.UUID | None = None
    assignee_id: uuid.UUID | None = None
    due_date: date | None = None
    due_time: time | None = None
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
            if not can_see(c, existing, s):
                raise conflict("That id is already used.", "id_taken")
            return _render(s, [existing])[0]  # a retry from the phone
    _check_fields(s, c, body.status, body.priority, body.site_id, body.assignee_id)
    day = today()
    if body.created_on and day - timedelta(days=7) <= body.created_on <= day:
        day = body.created_on
    seq, number = next_number(s, day)
    t = Ticket(number=number, day=day, seq=seq, title=body.title.strip(), description=body.description,
               status=body.status, priority=body.priority, site_id=body.site_id, assignee_id=body.assignee_id,
               due_date=body.due_date, due_time=body.due_time if body.due_date else None,
               tags=[x.strip() for x in body.tags if x.strip()][:20], created_by=c.user.id)
    if body.id:
        t.id = body.id
    if t.status in closed_keys(s):
        t.closed_at = now()
    s.add(t)
    s.flush()
    s.refresh(t)
    audit.record(s, "ticket_created", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=t.id,
                 number=number)
    activity.event(s, t, c.user, "created")
    activity.follow(s, t.id, c.user.id, reason="created")
    activity.follow(s, t.id, t.assignee_id, reason="assigned")
    if t.assignee_id:
        activity.notify(s, [t.assignee_id], "assigned", t, f"{activity.label(t)} was assigned to you",
                        actor=c.user)
    workflow.created(s, t)
    s.flush()
    return _render(s, [t])[0]


def note_json(n: Note, names: dict, parts: dict | None = None) -> dict:
    return {"id": str(n.id), "ticket_id": str(n.ticket_id), "author": names.get(n.author_id, ""),
            "author_id": str(n.author_id) if n.author_id else None, "body": n.body, "visibility": n.visibility,
            "part": (parts or {}).get(n.item_id) if n.item_id else None,
            "created_at": n.created_at, "edited_at": n.edited_at, "rev": n.rev}


def note_parts(s: Session, notes) -> dict:
    """The parts that notes were written with: name, amount, installed or not, and where."""
    from ..models import Item
    ids = {n.item_id for n in notes if n.item_id}
    if not ids:
        return {}
    return {i.id: {"id": str(i.id), "name": i.name, "amount": f"{i.quantity:g} {i.unit}".strip(),
                   "installed": i.status == "installed", "spot": i.install_location or None,
                   "serial": i.serial} for i in s.scalars(select(Item).where(Item.id.in_(ids)))}


def media_json(m: Media) -> dict:
    return {"id": str(m.id), "ticket_id": str(m.ticket_id) if m.ticket_id else None, "kind": m.kind,
            "content_type": m.content_type, "size": m.size, "width": m.width, "height": m.height,
            "duration_ms": m.duration_ms, "caption": m.caption, "taken_at": m.taken_at, "has_thumb": bool(m.thumb_path),
            "created_at": m.created_at, "rev": m.rev}


def event_json(e: TicketEvent) -> dict:
    return {"id": str(e.id), "action": e.action, "actor": e.actor_name, "details": e.details,
            "created_at": e.created_at}


def _brief(t: Ticket) -> dict:
    return {"id": str(t.id), "number": t.number, "title": t.title, "status": t.status}


@router.get("/tickets/{ticket_id}")
def get_ticket(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    t = _ticket(s, c, ticket_id)
    out = _render(s, [t])[0]
    notes = s.scalars(select(Note).where(Note.ticket_id == t.id).order_by(Note.created_at)).all()
    names = _names(s, [n.author_id for n in notes])
    parts = note_parts(s, notes)
    out["notes_list"] = [note_json(n, names, parts) for n in notes]
    out["media_list"] = [media_json(m) for m in
                         s.scalars(select(Media).where(Media.ticket_id == t.id).order_by(Media.created_at)).all()]
    events = select(TicketEvent).where(TicketEvent.ticket_id == t.id).order_by(TicketEvent.created_at)
    out["history"] = [event_json(e) for e in s.scalars(events)]
    absorbed = select(Ticket).where(Ticket.absorbed_into_id == t.id).order_by(Ticket.day, Ticket.seq)
    out["absorbed"] = [_brief(x) for x in s.scalars(absorbed)]
    links = s.scalars(select(TicketLink).where(or_(TicketLink.from_id == t.id, TicketLink.to_id == t.id))).all()
    others = {x.id: x for x in s.scalars(select(Ticket).where(Ticket.id.in_(
        {lk.to_id if lk.from_id == t.id else lk.from_id for lk in links})))} if links else {}
    out["links"] = []
    for lk in links:
        other = others.get(lk.to_id if lk.from_id == t.id else lk.from_id)
        if other is None:
            continue
        # "follow_up": the "from" ticket is a follow-up of the "to" ticket
        role = "related" if lk.kind == "related" else ("follow_up_of" if lk.from_id == t.id else "followed_up_by")
        out["links"].append({"id": str(lk.id), "kind": role, "ticket": _brief(other)})
    fol = activity.followers(s, t.id)
    out["following"] = c.user.id in fol
    out["followers"] = sorted(_names(s, fol).values())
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
    due_time: time | None = None
    clear_due_date: bool = False
    clear_due_time: bool = False
    tags: list[str] | None = None
    queue_id: uuid.UUID | None = None
    clear_queue: bool = False
    # Written with a status change (some statuses ask for one); goes on the ticket as a note
    note: str | None = Field(default=None, max_length=20000)
    # The phone's id for that note, so a change it sends twice (no answer the first time) adds it once
    note_id: uuid.UUID | None = None


@router.patch("/tickets/{ticket_id}")
def update_ticket(ticket_id: uuid.UUID, body: TicketChange, c: requires("tickets.edit"), request: Request, s: DB):
    t = _ticket(s, c, ticket_id)
    _check_fields(s, c, body.status, body.priority, body.site_id, body.assignee_id, t.assignee_id)
    if body.clear_assignee and t.assignee_id not in (None, c.user.id) and not c.has("tickets.assign"):
        raise forbidden("You can't take someone else off a ticket.")
    if body.status is not None:
        workflow.check(s, c, t, body.status, body.note)
    changes = body.model_dump(exclude_none=True, exclude={"clear_site", "clear_assignee", "clear_due_date",
                                                          "clear_due_time", "clear_queue", "queue_id", "note",
                                                          "note_id"})
    if "title" in changes:
        changes["title"] = changes["title"].strip()
    if "tags" in changes:
        changes["tags"] = [x.strip() for x in changes["tags"] if x.strip()][:20]
    before = {"status": t.status, "priority": t.priority, "assignee_id": t.assignee_id, "site_id": t.site_id,
              "due": (t.due_date, t.due_time), "tags": list(t.tags), "title": t.title, "description": t.description}
    for k, v in changes.items():
        setattr(t, k, v)
    if body.clear_site:
        t.site_id = None
    if body.clear_assignee:
        t.assignee_id = None
    if body.clear_due_date:
        t.due_date, t.due_time = None, None
    if body.clear_due_time:
        t.due_time = None
    if body.note and body.note.strip() and not (body.note_id and s.get(Note, body.note_id)):
        s.add(Note(id=body.note_id or uuid.uuid4(), ticket_id=t.id, author_id=c.user.id, body=body.note.strip()))
    if body.clear_queue and t.queue_id is not None:
        workflow.set_queue(s, c.user, t, None)
    elif body.queue_id and body.queue_id != t.queue_id:
        q = s.get(Queue, body.queue_id)
        if q is None:
            raise not_found("That queue")
        workflow.set_queue(s, c.user, t, q)
    if t.status != before["status"]:
        closed = closed_keys(s)
        if t.status in closed and t.closed_at is None:
            t.closed_at = now()
        elif t.status not in closed:
            t.closed_at = None
        audit.record(s, "ticket_status", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=t.id,
                     number=t.number, status=t.status)
    record_changes(s, c, t, before)
    t.updated_at = now()
    s.flush()
    s.refresh(t)
    return _render(s, [t])[0]


def record_changes(s: Session, c: Caller, t: Ticket, before: dict, message: str | None = None) -> None:
    """History lines and notifications for what changed on a ticket."""
    if t.status != before["status"]:
        label = status_label(s, t.status)
        activity.event(s, t, c.user, "status", to=t.status, label=label, was=before["status"])
        activity.notify_followers(s, t, c.user, "status", f"{activity.label(t)}: {label}")
    if t.priority != before["priority"]:
        activity.event(s, t, c.user, "priority", to=t.priority)
    if t.assignee_id != before["assignee_id"]:
        to = s.get(User, t.assignee_id) if t.assignee_id else None
        sent = message is not None
        activity.event(s, t, c.user, "sent" if sent else "assigned", to=activity.name_of(to) or None,
                       to_id=str(to.id) if to else None, message=message or None)
        audit.record(s, "ticket_assigned", actor=c.user, target_type="ticket", target_id=t.id, number=t.number,
                     to=activity.name_of(to) or None)
        if to is not None:
            activity.follow(s, t.id, to.id, reason="assigned")
            if sent:
                activity.notify(s, [to.id], "sent", t, f"{activity.name_of(c.user)} sent you {activity.label(t)}",
                                message, c.user)
            else:
                activity.notify(s, [to.id], "assigned", t, f"{activity.label(t)} was assigned to you", actor=c.user)
    if t.site_id != before["site_id"]:
        site = s.get(Site, t.site_id) if t.site_id else None
        activity.event(s, t, c.user, "site", to=site.name if site else None)
    if (t.due_date, t.due_time) != before["due"]:
        activity.event(s, t, c.user, "due", date=t.due_date.isoformat() if t.due_date else None,
                       time=t.due_time.strftime("%H:%M") if t.due_time else None)
    if list(t.tags) != before["tags"]:
        activity.event(s, t, c.user, "tags", tags=list(t.tags))
    if t.title != before["title"] or t.description != before["description"]:
        activity.event(s, t, c.user, "edited")
    if t.status != before["status"]:
        workflow.apply(s, c, t, before["status"])


def stand_alone(s: Session, c: Caller, t: Ticket, main: Ticket | None) -> None:
    """Undoes an absorb: the ticket gets back the status it had."""
    last = s.scalar(select(TicketEvent).where(TicketEvent.ticket_id == t.id, TicketEvent.action == "absorbed_into")
                    .order_by(TicketEvent.created_at.desc()).limit(1))
    was = (last.details.get("was") if last else None) or "open"
    t.status = was if was in {st["key"] for st in statuses(s)} else \
        next(st["key"] for st in statuses(s) if not st["closed"])
    t.closed_at = now() if t.status in closed_keys(s) else None
    t.absorbed_into_id = None
    t.updated_at = now()
    activity.event(s, t, c.user, "separated", number=main.number if main else None)


@router.delete("/tickets/{ticket_id}")
def delete_ticket(ticket_id: uuid.UUID, c: requires("tickets.delete"), request: Request, s: DB, confirm: str = ""):
    """Deleting needs the ticket number typed again (?confirm=20261129-1), so a slip can't do it."""
    from ..models import Item, ItemEvent
    from .media import remove_files
    t = _ticket(s, c, ticket_id)
    if confirm.strip() != t.number:
        raise bad_request(f"Type the ticket number ({t.number}) to delete it.", "confirm_number")
    # Parts set aside for it go back to stock, and tickets it had absorbed stand on their own again
    for item in s.scalars(select(Item).where(Item.ticket_id == t.id, Item.status == "allocated").with_for_update()):
        item.status, item.ticket_id, item.site_id, item.updated_at = "in_stock", None, None, now()
        s.add(ItemEvent(item_id=item.id, actor_id=c.user.id, actor_name=activity.name_of(c.user), action="status",
                        details={"status": "In stock", "quantity": item.quantity,
                                 "note": f"Ticket {t.number} was deleted"}))
    for child in s.scalars(select(Ticket).where(Ticket.absorbed_into_id == t.id)).all():
        stand_alone(s, c, child, t)
    s.flush()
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
        if existing.ticket_id != t.id:
            raise conflict("That id is already used.", "id_taken")
        return note_json(existing, _names(s, [existing.author_id]))
    n = Note(ticket_id=t.id, author_id=c.user.id, body=body.body.strip(), visibility=body.visibility)
    if body.id:
        n.id = body.id
    s.add(n)
    t.updated_at = now()
    # @mentions are told (and follow from now on); everyone else following hears about the note
    who = activity.name_of(c.user)
    named = [u for u in activity.mentioned(s, n.body) if u.id != c.user.id]
    activity.notify(s, [u.id for u in named], "mention", t, f"{who} mentioned you on {activity.label(t)}",
                    n.body, c.user)
    activity.notify_followers(s, t, c.user, "note", f"{who} added a note to {activity.label(t)}", n.body,
                              skip=[u.id for u in named])
    activity.follow(s, t.id, c.user.id, reason="noted")
    activity.follow(s, t.id, *[u.id for u in named], reason="mentioned")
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
    s.get(Ticket, n.ticket_id).updated_at = now()
    s.flush()
    s.refresh(n)
    return note_json(n, _names(s, [n.author_id]))


@router.delete("/notes/{note_id}")
def delete_note(note_id: uuid.UUID, c: requires("tickets.edit"), s: DB):
    n = _note(s, c, note_id)
    tombstone(s, "notes", n.id)
    s.get(Ticket, n.ticket_id).updated_at = now()  # so phones fetch the ticket again, without the note
    s.delete(n)
    return {"ok": True}
