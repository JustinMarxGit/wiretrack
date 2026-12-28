"""Time: entries people log (by hand, with a timer, or from a suggestion) and visits to sites the phone noticed.

Suggestions come from visits: short gaps are joined, blips dropped, and time already logged at that site is left
out, so the same hours are never suggested twice.
"""

import uuid
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from fastapi import APIRouter
from pydantic import BaseModel, Field
from sqlalchemy import or_, select
from sqlalchemy.orm import Session

from .. import activity, config, settings
from ..auth import Caller, now, requires
from ..db import DB
from ..errors import bad_request, conflict, forbidden, not_found
from ..models import Site, SiteVisit, Ticket, TimeEntry, User
from .work import _names, _ticket, can_see, closed_keys, tombstone

router = APIRouter(prefix="/api")

MAX_ENTRY = timedelta(hours=24)


def _tz() -> ZoneInfo:
    try:
        return ZoneInfo(config.TIMEZONE)
    except Exception:
        return ZoneInfo("UTC")


def _day_range(start: date, end: date) -> tuple[datetime, datetime]:
    tz = _tz()
    return datetime.combine(start, time.min, tz), datetime.combine(end + timedelta(days=1), time.min, tz)


def _minutes(e: TimeEntry, at: datetime | None = None) -> int:
    end = e.ended_at or at or now()
    return max(0, int((end - e.started_at).total_seconds() // 60))


def entries_json(s: Session, entries: list[TimeEntry]) -> list[dict]:
    names = _names(s, [e.user_id for e in entries])
    tickets = {t.id: t for t in s.scalars(select(Ticket).where(Ticket.id.in_({e.ticket_id for e in entries})))}
    site_ids = {e.site_id for e in entries} | {t.site_id for t in tickets.values()}
    sites = {x.id: x.name for x in s.scalars(select(Site).where(Site.id.in_(site_ids)))}
    out = []
    for e in entries:
        t = tickets.get(e.ticket_id)
        site_id = e.site_id or (t.site_id if t else None)
        out.append({"id": str(e.id), "user_id": str(e.user_id), "user": names.get(e.user_id, ""),
                    "ticket_id": str(e.ticket_id) if e.ticket_id else None,
                    "ticket_number": t.number if t else None, "ticket_title": t.title if t else None,
                    "site_id": str(site_id) if site_id else None, "site": sites.get(site_id),
                    "started_at": e.started_at, "ended_at": e.ended_at, "minutes": _minutes(e),
                    "running": e.ended_at is None, "note": e.note, "source": e.source, "rev": e.rev})
    return out


def _visible(c: Caller, user_id: uuid.UUID | None) -> uuid.UUID | None:
    """Whose time a list shows: your own, or anyone's (or everyone's) with time.view_all."""
    if c.has("time.view_all"):
        return user_id
    if user_id and user_id != c.user.id:
        raise forbidden("You can only see your own time.")
    return c.user.id


@router.get("/time")
def list_time(c: requires("time.track"), s: DB, user_id: uuid.UUID | None = None, ticket_id: uuid.UUID | None = None,
              site_id: uuid.UUID | None = None, start: date | None = None, end: date | None = None,
              limit: int = 500):
    q = select(TimeEntry).order_by(TimeEntry.started_at.desc()).limit(min(max(limit, 1), 2000))
    if (who := _visible(c, user_id)) is not None:
        q = q.where(TimeEntry.user_id == who)
    if ticket_id:
        q = q.where(TimeEntry.ticket_id == ticket_id)
    if site_id:
        q = q.where(or_(TimeEntry.site_id == site_id,
                        TimeEntry.ticket_id.in_(select(Ticket.id).where(Ticket.site_id == site_id))))
    if start or end:
        lo, hi = _day_range(start or date(2000, 1, 1), end or date(2100, 1, 1))
        q = q.where(TimeEntry.started_at >= lo, TimeEntry.started_at < hi)
    return entries_json(s, list(s.scalars(q)))


class EntryBody(BaseModel):
    id: uuid.UUID | None = None
    user_id: uuid.UUID | None = None
    ticket_id: uuid.UUID | None = None
    site_id: uuid.UUID | None = None
    started_at: datetime
    ended_at: datetime | None = None
    note: str = Field(default="", max_length=2000)
    source: str = "manual"


def _check(s: Session, c: Caller, body: EntryBody, old: TimeEntry | None = None) -> None:
    if body.source not in ("manual", "timer", "suggested"):
        raise bad_request("source must be manual, timer or suggested.")
    if body.started_at.tzinfo is None or (body.ended_at and body.ended_at.tzinfo is None):
        raise bad_request("Times need a time zone.")
    if body.ended_at is not None:
        if body.ended_at < body.started_at:
            raise bad_request("The end is before the start.", "bad_times")
        if body.ended_at - body.started_at > MAX_ENTRY:
            raise bad_request("One entry can be at most 24 hours. Split it over the days.", "too_long")
    if body.started_at > now() + timedelta(minutes=5):
        raise bad_request("That starts in the future.", "bad_times")
    # An entry may keep a ticket that has since gone to someone else; a new one has to be theirs to see
    if body.ticket_id and (old is None or old.ticket_id != body.ticket_id):
        _ticket(s, c, body.ticket_id)
    if body.site_id and s.get(Site, body.site_id) is None:
        raise not_found("That site")


def _owner(c: Caller, user_id: uuid.UUID | None) -> uuid.UUID:
    if user_id and user_id != c.user.id:
        if not c.has("time.edit_all"):
            raise forbidden("You can only log your own time.")
        return user_id
    return c.user.id


def _stop_running(s: Session, user_id: uuid.UUID, at: datetime) -> None:
    # One at a time per person, or two quick taps would both find nothing running and leave two timers going
    s.execute(select(User.id).where(User.id == user_id).with_for_update())
    for e in s.scalars(select(TimeEntry).where(TimeEntry.user_id == user_id, TimeEntry.ended_at.is_(None))):
        e.ended_at = min(max(at, e.started_at), e.started_at + MAX_ENTRY)
        e.updated_at = now()


@router.post("/time", status_code=201)
def create_entry(body: EntryBody, c: requires("time.track"), s: DB):
    if body.id and (existing := s.get(TimeEntry, body.id)):
        if existing.user_id != c.user.id and not c.has("time.view_all"):
            raise conflict("That id is already used.", "id_taken")
        return entries_json(s, [existing])[0]  # a retry from the phone
    _check(s, c, body)
    owner = _owner(c, body.user_id)
    if body.ended_at is None:  # starting a timer stops the one already running
        _stop_running(s, owner, body.started_at)
    e = TimeEntry(user_id=owner, ticket_id=body.ticket_id, site_id=body.site_id, started_at=body.started_at,
                  ended_at=body.ended_at, note=body.note.strip(), source=body.source)
    if body.id:
        e.id = body.id
    s.add(e)
    if e.ticket_id and (t := s.get(Ticket, e.ticket_id)):
        owner_user = s.get(User, owner)
        activity.event(s, t, c.user, "time", who=activity.name_of(owner_user), running=e.ended_at is None,
                       minutes=_minutes(e) if e.ended_at else None)
    s.flush()
    s.refresh(e)
    return entries_json(s, [e])[0]


def _entry(s: Session, c: Caller, entry_id: uuid.UUID) -> TimeEntry:
    e = s.get(TimeEntry, entry_id)
    if e is None or (e.user_id != c.user.id and not c.has("time.view_all")):
        raise not_found("That time entry")
    if e.user_id != c.user.id and not c.has("time.edit_all"):
        raise forbidden("You can only change your own time.")
    return e


@router.put("/time/{entry_id}")
def update_entry(entry_id: uuid.UUID, body: EntryBody, c: requires("time.track"), s: DB):
    e = _entry(s, c, entry_id)
    _check(s, c, body, e)
    if body.ended_at is None and e.ended_at is not None:  # running again: only one timer runs at a time
        _stop_running(s, e.user_id, now())
    e.ticket_id, e.site_id, e.started_at, e.ended_at = body.ticket_id, body.site_id, body.started_at, body.ended_at
    e.note = body.note.strip()
    e.updated_at = now()
    s.flush()
    s.refresh(e)
    return entries_json(s, [e])[0]


@router.delete("/time/{entry_id}")
def delete_entry(entry_id: uuid.UUID, c: requires("time.track"), s: DB):
    e = _entry(s, c, entry_id)
    tombstone(s, "time_entries", e.id)
    s.delete(e)
    return {"ok": True}


# Timer ---------------------------------------------------------------------------------------------

@router.get("/time/timer")
def running_timer(c: requires("time.track"), s: DB):
    e = s.scalar(select(TimeEntry).where(TimeEntry.user_id == c.user.id, TimeEntry.ended_at.is_(None)))
    return {"running": entries_json(s, [e])[0] if e else None}


class TimerBody(BaseModel):
    ticket_id: uuid.UUID | None = None
    site_id: uuid.UUID | None = None
    note: str = Field(default="", max_length=2000)


@router.post("/time/timer/start", status_code=201)
def start_timer(body: TimerBody, c: requires("time.track"), s: DB):
    return create_entry(EntryBody(ticket_id=body.ticket_id, site_id=body.site_id, started_at=now(), note=body.note,
                                  source="timer"), c, s)


@router.post("/time/timer/stop")
def stop_timer(c: requires("time.track"), s: DB):
    e = s.scalar(select(TimeEntry).where(TimeEntry.user_id == c.user.id, TimeEntry.ended_at.is_(None)))
    if e is None:
        return {"running": None, "stopped": None}
    _stop_running(s, c.user.id, now())
    s.flush()
    s.refresh(e)
    return {"running": None, "stopped": entries_json(s, [e])[0]}


# Visits --------------------------------------------------------------------------------------------

class VisitBody(BaseModel):
    id: uuid.UUID
    site_id: uuid.UUID
    entered_at: datetime
    left_at: datetime | None = None
    source: str = "auto"


class VisitBatch(BaseModel):
    visits: list[VisitBody] = Field(max_length=500)


@router.post("/visits")
def save_visits(body: VisitBatch, c: requires("time.track"), s: DB):
    """The phone sends its visits (new ones and ones that just ended); sending the same one again is fine."""
    saved = 0
    for v in body.visits:
        if v.entered_at.tzinfo is None or (v.left_at and v.left_at.tzinfo is None):
            raise bad_request("Times need a time zone.")
        if s.get(Site, v.site_id) is None:
            continue  # the site was deleted meanwhile
        left = v.left_at if v.left_at is None or v.left_at >= v.entered_at else v.entered_at
        row = s.get(SiteVisit, v.id)
        if row is None:
            s.add(SiteVisit(id=v.id, user_id=c.user.id, site_id=v.site_id, entered_at=v.entered_at, left_at=left,
                            source="manual" if v.source == "manual" else "auto"))
        elif row.user_id == c.user.id:
            row.entered_at, row.left_at = v.entered_at, left
        saved += 1
    return {"saved": saved}


def visits_json(s: Session, visits: list[SiteVisit]) -> list[dict]:
    sites = {x.id: x.name for x in s.scalars(select(Site).where(Site.id.in_({v.site_id for v in visits})))}
    names = _names(s, [v.user_id for v in visits])
    return [{"id": str(v.id), "user_id": str(v.user_id), "user": names.get(v.user_id, ""), "site_id": str(v.site_id),
             "site": sites.get(v.site_id), "entered_at": v.entered_at, "left_at": v.left_at, "source": v.source}
            for v in visits]


@router.get("/visits")
def list_visits(c: requires("time.track"), s: DB, user_id: uuid.UUID | None = None, start: date | None = None,
                end: date | None = None):
    today = now().astimezone(_tz()).date()
    lo, hi = _day_range(start or today - timedelta(days=7), end or today)
    q = select(SiteVisit).where(SiteVisit.entered_at < hi, or_(SiteVisit.left_at.is_(None), SiteVisit.left_at >= lo))
    if (who := _visible(c, user_id)) is not None:
        q = q.where(SiteVisit.user_id == who)
    return visits_json(s, list(s.scalars(q.order_by(SiteVisit.entered_at.desc()))))


# Suggestions ---------------------------------------------------------------------------------------

def _merge(spans: list[tuple[datetime, datetime]], gap: timedelta) -> list[tuple[datetime, datetime]]:
    out: list[list[datetime]] = []
    for a, b in sorted(spans):
        if out and a - out[-1][1] <= gap:
            out[-1][1] = max(out[-1][1], b)
        else:
            out.append([a, b])
    return [(a, b) for a, b in out]


def _subtract(span: tuple[datetime, datetime], taken: list[tuple[datetime, datetime]]):
    pieces = [span]
    for ta, tb in taken:
        nxt = []
        for a, b in pieces:
            if tb <= a or ta >= b:
                nxt.append((a, b))
                continue
            if ta > a:
                nxt.append((a, ta))
            if tb < b:
                nxt.append((tb, b))
        pieces = nxt
    return pieces


def suggestions_for(s: Session, c: Caller, day: date, site_id: uuid.UUID | None = None) -> list[dict]:
    cfg = settings.get(s, "time")
    gap, shortest = timedelta(minutes=cfg["merge_gap_minutes"]), timedelta(minutes=cfg["min_visit_minutes"])
    lo, hi = _day_range(day, day)
    at, user_id = now(), c.user.id
    q = select(SiteVisit).where(SiteVisit.user_id == user_id, SiteVisit.entered_at < hi,
                                or_(SiteVisit.left_at.is_(None), SiteVisit.left_at > lo))
    if site_id:
        q = q.where(SiteVisit.site_id == site_id)
    by_site: dict[uuid.UUID, list[tuple[datetime, datetime]]] = {}
    for v in s.scalars(q):
        a, b = max(v.entered_at, lo), min(v.left_at or at, hi)
        if b > a:
            by_site.setdefault(v.site_id, []).append((a, b))
    if not by_site:
        return []
    # Time already logged that day (anywhere: you can't be in two places at once)
    logged = [(e.started_at, e.ended_at or at) for e in s.scalars(select(TimeEntry).where(
        TimeEntry.user_id == user_id, TimeEntry.started_at < hi,
        or_(TimeEntry.ended_at.is_(None), TimeEntry.ended_at > lo)))]
    sites = {x.id: x for x in s.scalars(select(Site).where(Site.id.in_(by_site)))}
    closed = closed_keys(s)
    open_tickets: dict[uuid.UUID, list[dict]] = {}
    for t in s.scalars(select(Ticket).where(Ticket.site_id.in_(by_site)).order_by(Ticket.number)):
        if t.status not in closed and can_see(c, t, s):
            open_tickets.setdefault(t.site_id, []).append({"id": str(t.id), "number": t.number, "title": t.title})
    out = []
    for sid, spans in by_site.items():
        for span in _merge(spans, gap):
            for a, b in _subtract(span, logged):
                if b - a >= shortest:
                    out.append({"site_id": str(sid), "site": sites[sid].name, "start": a, "end": b,
                                "minutes": int((b - a).total_seconds() // 60), "still_there": b >= at - timedelta(
                                    minutes=1), "tickets": open_tickets.get(sid, [])})
    return sorted(out, key=lambda x: x["start"])


@router.get("/time/suggestions")
def suggestions(c: requires("time.track"), s: DB, day: date | None = None, ticket_id: uuid.UUID | None = None,
                site_id: uuid.UUID | None = None):
    if ticket_id:
        t = _ticket(s, c, ticket_id)
        if t.site_id is None:
            return []
        site_id = t.site_id
    return suggestions_for(s, c, day or now().astimezone(_tz()).date(), site_id)


# Reports -------------------------------------------------------------------------------------------

@router.get("/time/report")
def report(c: requires("time.track"), s: DB, start: date, end: date, group: str = "ticket",
           user_id: uuid.UUID | None = None, site_id: uuid.UUID | None = None):
    if group not in ("ticket", "site", "user", "day"):
        raise bad_request("group must be ticket, site, user or day.")
    if end < start or (end - start).days > 400:
        raise bad_request("Pick a range of up to a year.")
    rows = list_time(c, s, user_id=user_id, site_id=site_id, start=start, end=end, limit=2000)
    tz = _tz()
    totals: dict[str, dict] = {}
    for r in rows:
        if group == "ticket":
            key, label = r["ticket_id"] or "", (f"{r['ticket_number']} {r['ticket_title']}" if r["ticket_id"]
                                               else "No ticket")
        elif group == "site":
            key, label = r["site_id"] or "", r["site"] or "No site"
        elif group == "user":
            key, label = r["user_id"], r["user"]
        else:
            key = label = r["started_at"].astimezone(tz).date().isoformat()
        g = totals.setdefault(key, {"key": key, "label": label, "minutes": 0, "entries": 0})
        g["minutes"] += r["minutes"]
        g["entries"] += 1
    groups = sorted(totals.values(), key=lambda g: (g["label"] if group != "day" else g["key"]))
    return {"start": start, "end": end, "group": group, "groups": groups,
            "total_minutes": sum(g["minutes"] for g in groups)}

