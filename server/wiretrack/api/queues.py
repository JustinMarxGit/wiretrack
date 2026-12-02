"""Team queues and the ticket workflow (see workflow.py): set up by admins, used by everyone."""

import re
import uuid
from typing import Literal

from fastapi import APIRouter, Request
from pydantic import BaseModel, Field, field_validator
from sqlalchemy import delete, func, select

from .. import audit, workflow
from ..auth import client_ip, requires
from ..db import DB
from ..errors import bad_request, conflict, not_found
from ..models import Queue, QueueMember, Role, Setting, Site, Ticket, User
from .work import PRIORITIES, statuses

router = APIRouter(prefix="/api")


def queue_json(q: Queue, members: list[User], waiting: int = 0) -> dict:
    return {"id": str(q.id), "name": q.name, "description": q.description, "color": q.color, "waiting": waiting,
            "members": [{"id": str(u.id), "name": u.display_name or u.username} for u in members]}


def _members(s, queue_ids) -> dict:
    out: dict = {qid: [] for qid in queue_ids}
    rows = s.execute(select(QueueMember.queue_id, User).join(User, User.id == QueueMember.user_id)
                     .where(QueueMember.queue_id.in_(queue_ids)).order_by(User.display_name, User.username))
    for qid, u in rows:
        out[qid].append(u)
    return out


@router.get("/queues")
def list_queues(c: requires("tickets.view"), s: DB):
    qs = s.scalars(select(Queue).order_by(Queue.name)).all()
    members = _members(s, [q.id for q in qs])
    waiting = dict(s.execute(select(Ticket.queue_id, func.count()).where(Ticket.queue_id.is_not(None))
                             .group_by(Ticket.queue_id)).all())
    return [queue_json(q, members[q.id], waiting.get(q.id, 0)) for q in qs]


class QueueBody(BaseModel):
    name: str = Field(min_length=1, max_length=60)
    description: str = Field(default="", max_length=500)
    color: str = "#1565C0"
    members: list[uuid.UUID] = Field(default=[], max_length=500)

    @field_validator("color")
    @classmethod
    def _color(cls, v: str) -> str:
        if not re.fullmatch(r"#[0-9A-Fa-f]{6}", v):
            raise ValueError("Use a colour like #1565C0.")
        return v.upper()


def _save(s, q: Queue, body: QueueBody) -> None:
    name = body.name.strip()
    clash = s.scalar(select(Queue).where(func.lower(Queue.name) == name.lower(), Queue.id != q.id))
    if clash:
        raise conflict(f"There's already a queue called {clash.name}.", "queue_exists")
    q.name, q.description, q.color = name, body.description.strip(), body.color
    s.add(q)
    s.flush()
    s.execute(delete(QueueMember).where(QueueMember.queue_id == q.id))
    known = set(s.scalars(select(User.id).where(User.id.in_(body.members))))
    for uid in dict.fromkeys(body.members):
        if uid in known:
            s.add(QueueMember(queue_id=q.id, user_id=uid))
    s.flush()


@router.post("/queues", status_code=201)
def create_queue(body: QueueBody, c: requires("settings.manage"), request: Request, s: DB):
    q = Queue()
    _save(s, q, body)
    audit.record(s, "queue_created", actor=c.user, ip=client_ip(request), target_type="queue", target_id=q.id,
                 name=q.name)
    return queue_json(q, _members(s, [q.id])[q.id])


@router.put("/queues/{queue_id}")
def update_queue(queue_id: uuid.UUID, body: QueueBody, c: requires("settings.manage"), s: DB):
    q = s.get(Queue, queue_id)
    if q is None:
        raise not_found("That queue")
    _save(s, q, body)
    return queue_json(q, _members(s, [q.id])[q.id])


@router.delete("/queues/{queue_id}")
def delete_queue(queue_id: uuid.UUID, c: requires("settings.manage"), request: Request, s: DB):
    q = s.get(Queue, queue_id)
    if q is None:
        raise not_found("That queue")
    # Tickets waiting in it leave it (the database does that); rules and limits stop naming it
    wf = workflow.get(s)
    qid = str(q.id)
    for st in wf.get("statuses", {}).values():
        st["queues"] = [x for x in st.get("queues") or [] if x != qid]
    for r in wf.get("rules", []):
        if r.get("queue") == qid:
            r["queue"] = None
    _store(s, wf)
    audit.record(s, "queue_deleted", actor=c.user, ip=client_ip(request), target_type="queue", target_id=q.id,
                 name=q.name)
    s.delete(q)
    return {"ok": True}


# The workflow ----------------------------------------------------------------------------------------

Need = Literal["note", "photo", "time", "part", "assignee", "site"]


class StatusLimits(BaseModel):
    roles: list[uuid.UUID] = []
    queues: list[uuid.UUID] = []
    next: list[str] = []
    requires: list[Need] = []


class Rule(BaseModel):
    id: str | None = None
    name: str = Field(min_length=1, max_length=80)
    on: bool = True
    when: Literal["status", "created", "waiting"] = "status"
    from_: list[str] = Field(default=[], alias="from")
    to: str | None = None     # the status it's set to (status), or sits in (waiting)
    hours: float | None = Field(default=None, ge=1, le=8760)
    # Conditions
    title_words: list[str] = Field(default=[], max_length=20)
    tags: list[str] = Field(default=[], max_length=20)
    priorities: list[str] = Field(default=[], max_length=4)
    site_id: str | None = None
    # Actions (besides queue, assign, priority, tags below)
    status: str | None = None
    notify_assignee: bool = False
    message: str = Field(default="", max_length=300)
    queue: str | None = None  # a queue id, "none" to take it out, or None to leave it
    assign: str = "keep"      # keep, clear, creator, or a person's id
    priority: str | None = None
    add_tags: list[str] = Field(default=[], max_length=20)
    remove_tags: list[str] = Field(default=[], max_length=20)
    notify: bool = True

    model_config = {"populate_by_name": True}


class WorkflowBody(BaseModel):
    statuses: dict[str, StatusLimits] = {}
    rules: list[Rule] = Field(default=[], max_length=100)
    admins_bypass: bool = True


def _store(s, value: dict) -> None:
    row = s.get(Setting, "workflow")  # replaced whole, so limits and rules can be removed again
    if row:
        row.value = value
    else:
        s.add(Setting(key="workflow", value=value))


def _roles(s) -> list[dict]:
    return [{"id": str(r.id), "name": r.name} for r in s.scalars(select(Role).order_by(Role.name))]


@router.get("/settings/workflow")
def get_workflow(c: requires("settings.manage"), s: DB):
    return {"workflow": workflow.get(s), "roles": _roles(s), "requirements": workflow.REQUIREMENTS}


@router.put("/settings/workflow")
def put_workflow(body: WorkflowBody, c: requires("settings.manage"), request: Request, s: DB):
    keys = {st["key"] for st in statuses(s)}
    queues = {str(q) for q in s.scalars(select(Queue.id))}
    roles = {str(r) for r in s.scalars(select(Role.id))}

    def status_ok(k: str) -> str:
        if k not in keys:
            raise bad_request(f"There's no status \"{k}\".", "unknown_status")
        return k

    out_statuses = {}
    for key, lim in body.statuses.items():
        status_ok(key)
        bad_q = [str(q) for q in lim.queues if str(q) not in queues]
        bad_r = [str(r) for r in lim.roles if str(r) not in roles]
        if bad_q or bad_r:
            raise bad_request("A queue or role in the limits doesn't exist any more.", "unknown_ref")
        nxt = [status_ok(k) for k in dict.fromkeys(lim.next) if k != key]
        entry = {"roles": [str(r) for r in dict.fromkeys(lim.roles)],
                 "queues": [str(q) for q in dict.fromkeys(lim.queues)],
                 "next": nxt, "requires": list(dict.fromkeys(lim.requires))}
        if any(entry.values()):
            out_statuses[key] = entry
    out_rules = []
    sites = {str(x) for x in s.scalars(select(Site.id))}
    for r in body.rules:
        if r.when in ("status", "waiting"):
            if not r.to:
                raise bad_request(f"\"{r.name}\" needs a status.", "invalid")
            status_ok(r.to)
        if r.when == "waiting" and not r.hours:
            raise bad_request(f"\"{r.name}\" needs how long a ticket waits (in hours).", "invalid")
        for k in r.from_:
            status_ok(k)
        if r.status:
            status_ok(r.status)
        if r.site_id and r.site_id not in sites:
            raise bad_request(f"The site in \"{r.name}\" doesn't exist any more.", "unknown_ref")
        if any(p not in PRIORITIES for p in r.priorities):
            raise bad_request("Priority must be low, normal, high or urgent.")
        if r.queue not in (None, "", "none") and r.queue not in queues:
            raise bad_request(f"The queue in \"{r.name}\" doesn't exist any more.", "unknown_ref")
        if r.assign not in workflow.ASSIGN:
            try:
                person = s.get(User, uuid.UUID(r.assign))
            except ValueError:
                person = None
            if person is None or person.disabled:
                raise bad_request(f"The person in \"{r.name}\" isn't a current user.", "unknown_ref")
        if r.priority and r.priority not in PRIORITIES:
            raise bad_request("Priority must be low, normal, high or urgent.")
        out_rules.append({"id": r.id or uuid.uuid4().hex[:12], "name": r.name.strip(), "on": r.on, "when": r.when,
                          "from": list(dict.fromkeys(r.from_)) if r.when == "status" else [],
                          "to": r.to if r.when != "created" else None,
                          "hours": r.hours if r.when == "waiting" else None,
                          "title_words": [w.strip() for w in r.title_words if w.strip()],
                          "tags": [x.strip().lstrip("#") for x in r.tags if x.strip()],
                          "priorities": list(dict.fromkeys(r.priorities)), "site_id": r.site_id or None,
                          "status": r.status or None, "notify_assignee": r.notify_assignee,
                          "message": r.message.strip(), "queue": r.queue or None,
                          "assign": r.assign, "priority": r.priority or None,
                          "add_tags": [x.strip().lstrip("#") for x in r.add_tags if x.strip()],
                          "remove_tags": [x.strip().lstrip("#") for x in r.remove_tags if x.strip()],
                          "notify": r.notify})
    value = {"statuses": out_statuses, "rules": out_rules, "admins_bypass": body.admins_bypass}
    _store(s, value)
    audit.record(s, "workflow_changed", actor=c.user, ip=client_ip(request), rules=len(out_rules),
                 limited=sorted(out_statuses))
    return {"workflow": value, "roles": _roles(s), "requirements": workflow.REQUIREMENTS}

