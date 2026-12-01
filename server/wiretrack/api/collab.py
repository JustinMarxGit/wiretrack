"""Working together on tickets: statuses admins define, sending tickets to each other, absorbing tickets at the
same site, links between tickets, following, and changing many tickets at once.

Absorbing ticket abc into xyz closes abc and leaves everything on it as it was (notes, photos, parts, time);
xyz lists it, and each opens the other. "Separate again" gives abc back its old status.
"""

import re
import uuid

from fastapi import APIRouter, Request, Response
from pydantic import BaseModel, Field
from sqlalchemy import select, update
from sqlalchemy.orm import Session

from .. import activity, audit, report, settings, workflow
from ..auth import Caller, client_ip, now, requires
from ..db import DB
from ..errors import ApiError, bad_request, forbidden, not_found
from ..models import Setting, Ticket, TicketEvent, TicketLink, User
from .work import (
    PRIORITIES,
    NewTicket,
    _check_fields,
    _render,
    _ticket,
    closed_keys,
    closing_status,
    create_ticket,
    record_changes,
    status_label,
    statuses,
)

router = APIRouter(prefix="/api")

COLOR = re.compile(r"^#[0-9A-Fa-f]{6}$")


# Statuses ------------------------------------------------------------------------------------------

class StatusDef(BaseModel):
    key: str = Field(default="", max_length=40)
    label: str = Field(min_length=1, max_length=40)
    closed: bool = False
    color: str = "#6B6A64"


class StatusesBody(BaseModel):
    statuses: list[StatusDef] = Field(min_length=2, max_length=30)
    # Tickets in a status that's being removed move to another: {"waiting": "in_progress"}
    replace: dict[str, str] = {}


def _slug(label: str, taken: set[str]) -> str:
    base = re.sub(r"[^a-z0-9]+", "_", label.lower()).strip("_")[:30] or "status"
    key, n = base, 2
    while key in taken:
        key, n = f"{base}_{n}", n + 1
    return key


@router.get("/settings/tickets")
def get_ticket_settings(c: requires("tickets.view"), s: DB):
    return {"statuses": statuses(s)}


@router.put("/settings/tickets")
def put_ticket_settings(body: StatusesBody, c: requires("settings.manage"), request: Request, s: DB):
    old = {st["key"]: st for st in statuses(s)}
    out, labels = [], set()
    for st in body.statuses:
        label = st.label.strip()
        if label.lower() in labels:
            raise bad_request(f"Two statuses are called \"{label}\".", "duplicate_label")
        labels.add(label.lower())
        if not COLOR.match(st.color):
            raise bad_request("Colours look like #1565C0.", "bad_color")
        key = st.key if st.key in old else _slug(label, set(old) | {x["key"] for x in out})
        out.append({"key": key, "label": label, "closed": st.closed, "color": st.color.upper()})
    if not any(not x["closed"] for x in out) or not any(x["closed"] for x in out):
        raise bad_request("Keep at least one open and one closed status.", "need_open_and_closed")
    keys = {x["key"] for x in out}
    for gone in set(old) - keys:
        in_use = s.scalar(select(Ticket.id).where(Ticket.status == gone).limit(1))
        if in_use is None:
            continue
        target = body.replace.get(gone)
        if target not in keys:
            raise ApiError(400, "status_in_use", f"Tickets are \"{old[gone]['label']}\". Pick where they move to.",
                           status_key=gone)
        closed_now = next(x["closed"] for x in out if x["key"] == target)
        s.execute(update(Ticket).where(Ticket.status == gone).values(
            status=target, closed_at=now() if closed_now else None, updated_at=now()))
    # Statuses that switched between open and closed fix up their tickets' closed time
    for x in out:
        if x["key"] in old and old[x["key"]]["closed"] != x["closed"]:
            s.execute(update(Ticket).where(Ticket.status == x["key"]).values(
                closed_at=now() if x["closed"] else None))
    row = s.get(Setting, "tickets")
    value = {**settings.get(s, "tickets"), "statuses": out}
    if row:
        row.value = value
    else:
        s.add(Setting(key="tickets", value=value))
    audit.record(s, "ticket_statuses_changed", actor=c.user, ip=client_ip(request),
                 statuses=[x["label"] for x in out])
    return {"statuses": out}


# Sending -------------------------------------------------------------------------------------------

class SendBody(BaseModel):
    user_id: uuid.UUID
    message: str = Field(default="", max_length=2000)


def _send(s: Session, c: Caller, t: Ticket, user_id: uuid.UUID, message: str) -> None:
    if user_id != c.user.id and not c.has("tickets.assign"):
        raise forbidden("You can only take tickets yourself.")
    target = s.get(User, user_id)
    if target is None or target.disabled:
        raise not_found("That person")
    before = {"status": t.status, "priority": t.priority, "assignee_id": t.assignee_id, "site_id": t.site_id,
              "due": (t.due_date, t.due_time), "tags": list(t.tags), "title": t.title, "description": t.description}
    t.assignee_id = target.id
    if before["assignee_id"] == target.id:
        # Sending again to the same person still tells them (a nudge with a message)
        activity.event(s, t, c.user, "sent", to=activity.name_of(target), to_id=str(target.id),
                       message=message.strip() or None)
        activity.notify(s, [target.id], "sent", t, f"{activity.name_of(c.user)} sent you {activity.label(t)}",
                        message.strip(), c.user)
    else:
        record_changes(s, c, t, before, message=message.strip())
    activity.follow(s, t.id, c.user.id, reason="sending")
    t.updated_at = now()


@router.post("/tickets/{ticket_id}/send")
def send_ticket(ticket_id: uuid.UUID, body: SendBody, c: requires("tickets.edit"), s: DB):
    """Hands a ticket to someone: it's theirs straight away, and they're told (with the message)."""
    t = _ticket(s, c, ticket_id)
    _send(s, c, t, body.user_id, body.message)
    s.flush()
    s.refresh(t)
    return _render(s, [t])[0]


# Absorbing and merging -----------------------------------------------------------------------------

class AbsorbBody(BaseModel):
    ticket_ids: list[uuid.UUID] = Field(min_length=1, max_length=50)


def _absorb(s: Session, c: Caller, main: Ticket, others: list[Ticket]) -> None:
    if main.absorbed_into_id:
        raise bad_request("This ticket was absorbed into another one. Separate it first.", "absorbed")
    if main.site_id is None:
        raise bad_request("Only tickets at a site can absorb others. Give this ticket a site first.", "no_site")
    closed_key = closing_status(s)
    for o in others:
        if o.id == main.id:
            raise bad_request("A ticket can't absorb itself.")
        if o.site_id != main.site_id:
            raise bad_request(f"{o.number} is at another site. Only tickets at the same site can be absorbed.",
                              "other_site")
        if o.absorbed_into_id:
            raise bad_request(f"{o.number} is already absorbed into another ticket.", "absorbed")
        if s.scalar(select(Ticket.id).where(Ticket.absorbed_into_id == o.id).limit(1)):
            raise bad_request(f"{o.number} has absorbed tickets of its own. Separate those first.", "has_absorbed")
    for o in others:
        was = o.status
        o.absorbed_into_id = main.id
        o.status = closed_key
        if o.closed_at is None:
            o.closed_at = now()
        o.updated_at = now()
        activity.event(s, o, c.user, "absorbed_into", ticket_id=str(main.id), number=main.number, was=was)
        activity.event(s, main, c.user, "absorbed", ticket_id=str(o.id), number=o.number, title=o.title)
        activity.notify_followers(s, o, c.user, "absorbed", f"{o.number} was absorbed into {activity.label(main)}")
    main.updated_at = now()
    activity.follow(s, main.id, c.user.id)


@router.post("/tickets/{ticket_id}/absorb")
def absorb(ticket_id: uuid.UUID, body: AbsorbBody, c: requires("tickets.edit"), request: Request, s: DB):
    main = _ticket(s, c, ticket_id)
    others = [_ticket(s, c, i) for i in dict.fromkeys(body.ticket_ids)]
    _absorb(s, c, main, others)
    audit.record(s, "tickets_absorbed", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=main.id,
                 number=main.number, absorbed=[o.number for o in others])
    s.flush()
    s.refresh(main)
    return _render(s, [main])[0]


class MergeBody(BaseModel):
    ticket_ids: list[uuid.UUID] = Field(min_length=2, max_length=50)
    title: str = Field(default="", max_length=200)


@router.post("/tickets/merge", status_code=201)
def merge(body: MergeBody, c: requires("tickets.create"), request: Request, s: DB):
    """Combines tickets at one site into a new ticket that absorbs them all."""
    if not c.has("tickets.edit"):
        raise forbidden()
    others = [_ticket(s, c, i) for i in dict.fromkeys(body.ticket_ids)]
    sites = {o.site_id for o in others}
    if len(sites) != 1 or None in sites:
        raise bad_request("Only tickets at the same site can be merged.", "other_site")
    first = min(others, key=lambda o: (o.day, o.seq))
    priority = min((o.priority for o in others), key=PRIORITIES[::-1].index, default="normal")
    new = create_ticket(NewTicket(title=body.title.strip() or first.title, site_id=first.site_id, priority=priority,
                                  description="Merged from " + ", ".join(o.number for o in others),
                                  assignee_id=c.user.id), c, request, s)
    main = s.get(Ticket, uuid.UUID(new["id"]))
    _absorb(s, c, main, others)
    s.flush()
    s.refresh(main)
    return _render(s, [main])[0]


@router.post("/tickets/{ticket_id}/separate")
def separate(ticket_id: uuid.UUID, c: requires("tickets.edit"), s: DB):
    """Undoes an absorb: the ticket gets its old status back and stands on its own again."""
    t = _ticket(s, c, ticket_id)
    if t.absorbed_into_id is None:
        raise bad_request("This ticket wasn't absorbed.")
    main = s.get(Ticket, t.absorbed_into_id)
    last = s.scalar(select(TicketEvent).where(TicketEvent.ticket_id == t.id, TicketEvent.action == "absorbed_into")
                    .order_by(TicketEvent.created_at.desc()).limit(1))
    was = (last.details.get("was") if last else None) or "open"
    keys = {st["key"] for st in statuses(s)}
    t.status = was if was in keys else next(st["key"] for st in statuses(s) if not st["closed"])
    t.closed_at = now() if t.status in closed_keys(s) else None
    t.absorbed_into_id = None
    t.updated_at = now()
    activity.event(s, t, c.user, "separated", number=main.number if main else None)
    if main:
        activity.event(s, main, c.user, "separated_out", ticket_id=str(t.id), number=t.number)
    s.flush()
    s.refresh(t)
    return _render(s, [t])[0]


# Links ---------------------------------------------------------------------------------------------

class LinkBody(BaseModel):
    to_id: uuid.UUID
    kind: str = "related"  # related, follow_up (this ticket is a follow-up of the other)


@router.post("/tickets/{ticket_id}/links", status_code=201)
def link(ticket_id: uuid.UUID, body: LinkBody, c: requires("tickets.edit"), s: DB):
    t = _ticket(s, c, ticket_id)
    other = _ticket(s, c, body.to_id)
    if body.kind not in ("related", "follow_up"):
        raise bad_request("kind must be related or follow_up.")
    if other.id == t.id:
        raise bad_request("A ticket can't be linked to itself.")
    existing = s.scalar(select(TicketLink).where(
        ((TicketLink.from_id == t.id) & (TicketLink.to_id == other.id)) |
        ((TicketLink.from_id == other.id) & (TicketLink.to_id == t.id))))
    if existing:
        raise bad_request(f"{t.number} and {other.number} are already linked.", "linked")
    lk = TicketLink(from_id=t.id, to_id=other.id, kind=body.kind, created_by=c.user.id)
    s.add(lk)
    activity.event(s, t, c.user, "linked", ticket_id=str(other.id), number=other.number, kind=body.kind)
    activity.event(s, other, c.user, "linked", ticket_id=str(t.id), number=t.number,
                   kind="followed_up_by" if body.kind == "follow_up" else "related")
    s.flush()
    return {"id": str(lk.id)}


@router.delete("/ticket-links/{link_id}")
def unlink(link_id: uuid.UUID, c: requires("tickets.edit"), s: DB):
    lk = s.get(TicketLink, link_id)
    if lk is None:
        raise not_found("That link")
    a, b = _ticket(s, c, lk.from_id), _ticket(s, c, lk.to_id)
    activity.event(s, a, c.user, "unlinked", number=b.number)
    activity.event(s, b, c.user, "unlinked", number=a.number)
    s.delete(lk)
    return {"ok": True}


# Following -----------------------------------------------------------------------------------------

@router.post("/tickets/{ticket_id}/follow")
def follow(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    t = _ticket(s, c, ticket_id)
    activity.follow(s, t.id, c.user.id)
    return {"following": True}


@router.delete("/tickets/{ticket_id}/follow")
def unfollow(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    t = _ticket(s, c, ticket_id)
    activity.unfollow(s, t.id, c.user.id)
    return {"following": False}


# Many at once --------------------------------------------------------------------------------------

class BulkBody(BaseModel):
    ids: list[uuid.UUID] = Field(min_length=1, max_length=200)
    status: str | None = None
    priority: str | None = None
    assignee_id: uuid.UUID | None = None
    message: str | None = Field(default=None, max_length=2000)
    add_tags: list[str] = []
    remove_tags: list[str] = []


@router.post("/tickets/bulk")
def bulk(body: BulkBody, c: requires("tickets.edit"), s: DB):
    """Changes many tickets; each one is checked on its own and reported back."""
    _check_fields(s, c, body.status, body.priority, None, None)
    results = []
    for tid in dict.fromkeys(body.ids):
        try:
            t = _ticket(s, c, tid)
            if body.status:
                workflow.check(s, c, t, body.status)
            before = {"status": t.status, "priority": t.priority, "assignee_id": t.assignee_id,
                      "site_id": t.site_id, "due": (t.due_date, t.due_time), "tags": list(t.tags),
                      "title": t.title, "description": t.description}
            if body.status:
                t.status = body.status
                closed = closed_keys(s)
                if t.status in closed and t.closed_at is None:
                    t.closed_at = now()
                elif t.status not in closed:
                    t.closed_at = None
            if body.priority:
                t.priority = body.priority
            if body.add_tags or body.remove_tags:
                tags = [x for x in t.tags if x not in body.remove_tags]
                tags += [x.strip() for x in body.add_tags if x.strip() and x.strip() not in tags]
                t.tags = tags[:20]
            record_changes(s, c, t, before)
            # Sent last, so the receiver gets one "sent you" line, not a line per change as well
            if body.assignee_id:
                _send(s, c, t, body.assignee_id, body.message or "")
            t.updated_at = now()
            s.flush()
            results.append({"id": str(tid), "ok": True, "number": t.number})
        except ApiError as e:
            results.append({"id": str(tid), "ok": False, "message": e.detail.get("message", "Not allowed.")})
    return {"results": results, "changed": sum(1 for r in results if r["ok"]), "label": status_label(s, body.status)
            if body.status else None}


# Job report ----------------------------------------------------------------------------------------

class ReportSettings(BaseModel):
    company: str = Field(default="", max_length=200)
    address: str = Field(default="", max_length=500)
    phone: str = Field(default="", max_length=50)
    email: str = Field(default="", max_length=200)
    footer: str = Field(default="", max_length=300)


@router.get("/settings/report")
def get_report_settings(c: requires("tickets.view"), s: DB):
    return settings.get(s, "report")


@router.put("/settings/report")
def put_report_settings(body: ReportSettings, c: requires("settings.manage"), s: DB):
    return settings.put(s, "report", body.model_dump())


@router.get("/tickets/{ticket_id}/report.pdf")
def job_report(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB, photos: bool = True, notes: bool = True):
    """The job report, as edited on the job card (or as the ticket is), named after the ticket."""
    t = _ticket(s, c, ticket_id)
    card = report.card_for(t)
    pdf = report.build(s, t, status_label(s, t.status), photos=photos, notes=notes, card=card)
    name = report.filename(t, card)
    return Response(pdf, media_type="application/pdf",
                    headers={"Content-Disposition": f'inline; filename="{name}"'})


@router.get("/tickets/{ticket_id}/jobcard")
def get_jobcard(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    """The job card to edit: its settings, and the notes, photos and parts there are to pick from."""
    from ..models import Item, Media, Note
    t = _ticket(s, c, ticket_id)
    ids = [t.id] + list(s.scalars(select(Ticket.id).where(Ticket.absorbed_into_id == t.id)))
    notes = s.scalars(select(Note).where(Note.ticket_id.in_(ids)).order_by(Note.created_at)).all()
    names = {u.id: activity.name_of(u) for u in s.scalars(select(User).where(
        User.id.in_({n.author_id for n in notes if n.author_id})))}
    photos = s.scalars(select(Media).where(Media.ticket_id.in_(ids), Media.kind == "photo")
                       .order_by(Media.created_at)).all()
    parts = s.scalars(select(Item).where(Item.ticket_id.in_(ids)).order_by(Item.name)).all()
    card = report.card_for(t)
    return {"card": card, "edited": t.jobcard is not None, "filename": report.filename(t, card),
            "notes": [{"id": str(n.id), "author": names.get(n.author_id, ""), "created_at": n.created_at,
                       "body": n.body} for n in notes],
            "photos": [{"id": str(m.id), "rev": m.rev} for m in photos],
            "parts": [{"id": str(p.id), "label": f"{p.quantity:g} {p.unit} {p.name}".strip()} for p in parts]}


class JobCardBody(BaseModel):
    title: str = Field(default="", max_length=200)
    description: str = Field(default="", max_length=20000)
    summary: str = Field(default="", max_length=20000)
    recommendations: str = Field(default="", max_length=20000)
    show: dict[str, bool] = {}
    hidden_notes: list[str] = Field(default=[], max_length=1000)
    note_text: dict[str, str] = {}
    photos: list[str] | None = None
    hidden_parts: list[str] = Field(default=[], max_length=1000)


@router.put("/tickets/{ticket_id}/jobcard")
def put_jobcard(ticket_id: uuid.UUID, body: JobCardBody, c: requires("tickets.edit"), s: DB):
    """Keeps the edits on the ticket, so the next report starts from them."""
    t = _ticket(s, c, ticket_id)
    if sum(len(v) for v in body.note_text.values()) > 200_000:
        raise bad_request("That's too much text.")
    t.jobcard = body.model_dump()
    s.flush()
    return get_jobcard(ticket_id, c, s)


@router.delete("/tickets/{ticket_id}/jobcard")
def reset_jobcard(ticket_id: uuid.UUID, c: requires("tickets.edit"), s: DB):
    """Back to the ticket as it is: every note, photo and part, the ticket's own words."""
    t = _ticket(s, c, ticket_id)
    t.jobcard = None
    s.flush()
    return get_jobcard(ticket_id, c, s)


@router.get("/tickets/{ticket_id}/report.words")
def job_report_words(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB):
    """Where each word is on the job report's pages, for selecting text on the phone."""
    from .. import pdfwords
    t = _ticket(s, c, ticket_id)
    pdf = report.build(s, t, status_label(s, t.status), photos=True, notes=True, card=report.card_for(t))
    return {"status": "ready", "pages": pdfwords.extract(bytes(pdf), ocr=False)}


@router.get("/tickets/{ticket_id}/report.txt")
def job_report_text(ticket_id: uuid.UUID, c: requires("tickets.view"), s: DB, photos: bool = True, notes: bool = True):
    """The job report's text, page by page, for copying on the phone."""
    t = _ticket(s, c, ticket_id)
    return {"pages": report.pdf_text(report.build(s, t, status_label(s, t.status), photos=False, notes=notes,
                                                  card=report.card_for(t)))}
