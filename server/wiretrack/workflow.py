"""How tickets move: what each team allows, and what happens by itself when a ticket changes status.

Admins set it up in the app (More → Workflow); nothing is set by default, so tickets move freely until they do.

Per status, all optional:
  roles / queues   only people with one of these roles, or in one of these queues, can set it
  next             the statuses a ticket in this status can go to next (empty: any)
  requires         what's needed before a ticket can be set to it: a note written with the change ("note"), a photo
                   ("photo"), time logged ("time"), a part ("part"), someone assigned ("assignee"), a site ("site")

Rules, run in order. "when" is what starts one:
  status           a ticket is set to "to" (from any, or one of "from") by a person, in bulk or synced from offline
                   (not when absorbed, and not by another rule: rules don't chain)
  created          a new ticket (made by a person, merged, or by a recurring rule)
  waiting          a ticket has been in "to" for "hours" (checked every 10 minutes; once per stay)
Conditions, all optional: title_words (any of them in the title), tags (has any), priorities (one of), site_id.
What it does:
  queue            put the ticket in this queue, take it out ("none"), or leave it (empty)
  assign           "keep", "clear" (nobody, so the queue picks it up), "creator" (who opened it), or a person's id
  status           set the ticket to this status
  priority, add_tags, remove_tags
  notify           tell the queue's members it's waiting for them
  notify_assignee  tell whoever has it (with "message")

Admins (settings.manage) can move tickets past the restrictions unless "admins_bypass" is switched off.
"""

import uuid
from datetime import datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from . import activity, settings
from .auth import now
from .errors import ApiError
from .models import Item, Media, Queue, QueueMember, Ticket, TicketEvent, TimeEntry, User

REQUIREMENTS = {
    "note": "a note saying what was done",
    "photo": "a photo",
    "time": "time logged",
    "part": "a part",
    "assignee": "someone assigned",
    "site": "a site",
}
ASSIGN = ("keep", "clear", "creator")

settings.DEFAULTS["workflow"] = {"statuses": {}, "rules": [], "admins_bypass": True}


def get(s: Session) -> dict:
    return settings.get(s, "workflow")


def my_queues(s: Session, user_id: uuid.UUID) -> set[uuid.UUID]:
    return set(s.scalars(select(QueueMember.queue_id).where(QueueMember.user_id == user_id)))


def _label(s: Session, key: str) -> str:
    from .api.work import status_label
    return status_label(s, key)


def check(s: Session, c, t: Ticket, to: str, note: str | None = None) -> None:
    """Refuses a status change the team's workflow doesn't allow, saying why."""
    if to == t.status:
        return
    wf = get(s)
    if wf.get("admins_bypass", True) and c.has("settings.manage"):
        return
    rule = wf.get("statuses", {}).get(to) or {}
    here = wf.get("statuses", {}).get(t.status) or {}
    label = _label(s, to)
    allowed_next = here.get("next") or []
    if allowed_next and to not in allowed_next:
        nexts = ", ".join(_label(s, k) for k in allowed_next)
        raise ApiError(409, "status_not_next", f"From {_label(s, t.status)} a ticket can only go to {nexts}.",
                       allowed=allowed_next)
    roles = [str(r) for r in rule.get("roles") or []]
    queues = [str(q) for q in rule.get("queues") or []]
    if roles or queues:
        mine = {str(q) for q in my_queues(s, c.user.id)}
        if str(c.user.role_id) not in roles and not mine.intersection(queues):
            who = [q.name for q in s.scalars(select(Queue).where(Queue.id.in_([uuid.UUID(q) for q in queues])))]
            whom = " or ".join(who) + " (or certain roles)" if who else "certain roles"
            raise ApiError(403, "status_not_yours", f"Only {whom} can set a ticket to {label}.")
    missing = []
    for need in rule.get("requires") or []:
        ok = {
            "note": lambda: bool(note and note.strip()),
            "photo": lambda: bool(s.scalar(select(func.count()).select_from(Media).where(Media.ticket_id == t.id,
                                                                                       Media.kind == "photo"))),
            "time": lambda: bool(s.scalar(select(func.count()).select_from(TimeEntry)
                                          .where(TimeEntry.ticket_id == t.id))),
            "part": lambda: bool(s.scalar(select(func.count()).select_from(Item).where(Item.ticket_id == t.id))),
            "assignee": lambda: t.assignee_id is not None,
            "site": lambda: t.site_id is not None,
        }.get(need, lambda: True)()
        if not ok:
            missing.append(need)
    if missing:
        words = [REQUIREMENTS[m] for m in missing]
        listed = words[0] if len(words) == 1 else ", ".join(words[:-1]) + " and " + words[-1]
        raise ApiError(409, "status_needs", f"Before {label}, the ticket needs {listed}.", needs=missing)


def drop_statuses(s: Session, gone: set[str], instead: dict[str, str]) -> None:
    """Takes removed statuses out of the workflow, or tickets could get stuck waiting to go to one that isn't there."""
    wf = get(s)

    def fit(keys) -> list[str]:
        return list(dict.fromkeys(k for k in (instead.get(k) if k in gone else k for k in keys or []) if k))

    wf["statuses"] = {k: {**v, "next": fit(v.get("next"))} for k, v in wf.get("statuses", {}).items() if k not in gone}
    rules = []
    for r in wf.get("rules", []):
        r = dict(r)
        if r.get("to") in gone:
            r["to"] = instead.get(r["to"])
            if not r["to"]:
                continue  # nothing starts it any more
        if r.get("from"):
            r["from"] = fit(r["from"])
            if not r["from"]:
                continue  # an empty "from" would mean any status
        if r.get("status") in gone:
            r["status"] = instead.get(r["status"]) or ""
        rules.append(r)
    wf["rules"] = rules
    settings.put(s, "workflow", wf)


def matches(rule: dict, t: Ticket) -> bool:
    """The rule's conditions: words in the title, tags, priority, site (all optional; every one given must fit)."""
    words = [w.lower() for w in rule.get("title_words") or [] if w.strip()]
    if words and not any(w in t.title.lower() for w in words):
        return False
    tags = rule.get("tags") or []
    if tags and not set(tags) & set(t.tags):
        return False
    if rule.get("priorities") and t.priority not in rule["priorities"]:
        return False
    if rule.get("site_id") and str(t.site_id) != rule["site_id"]:
        return False
    return True


def apply(s: Session, c, t: Ticket, was: str) -> list[str]:
    """Runs the rules for a status change that just happened. Returns the names of the rules that ran."""
    ran = []
    for rule in get(s).get("rules", []):
        if not rule.get("on", True) or (rule.get("when") or "status") != "status" or rule.get("to") != t.status:
            continue
        if rule.get("from") and was not in rule["from"]:
            continue
        if matches(rule, t):
            ran.append(act(s, t, rule))
    return ran


def created(s: Session, t: Ticket) -> list[str]:
    """Runs the rules for a new ticket (made by a person, merged, or by a recurring rule)."""
    return [act(s, t, rule) for rule in get(s).get("rules", [])
            if rule.get("on", True) and rule.get("when") == "created" and matches(rule, t)]


def act(s: Session, t: Ticket, rule: dict) -> str:
    """Does what a rule says to a ticket, as WireTrack (with the rule's name on each history line)."""
    name = rule.get("name") or "Workflow"
    queue_id = rule.get("queue")
    if queue_id == "none" and t.queue_id is not None:
        set_queue(s, None, t, None, rule=name)
    elif queue_id and queue_id != "none":
        q = s.get(Queue, uuid.UUID(queue_id)) if _is_uuid(queue_id) else None
        if q is not None and t.queue_id != q.id:
            set_queue(s, None, t, q, rule=name, notify=rule.get("notify", True))
    # A status set by a rule doesn't start other rules (no chains)
    status = rule.get("status")
    if status and status != t.status:
        from .api.work import closed_keys, status_label
        was = t.status
        t.status = status
        closed = closed_keys(s)
        if status in closed and t.closed_at is None:
            t.closed_at = now()
        elif status not in closed:
            t.closed_at = None
        activity.event(s, t, None, "status", to=status, label=status_label(s, status), was=was, rule=name)
        activity.notify_followers(s, t, None, "status", f"{activity.label(t)}: {status_label(s, status)} ({name})")
    assign = rule.get("assign") or "keep"
    new_assignee = t.assignee_id
    if assign == "clear":
        new_assignee = None
    elif assign == "creator":
        new_assignee = t.created_by
    elif _is_uuid(assign):
        u = s.get(User, uuid.UUID(assign))
        new_assignee = u.id if u is not None and not u.disabled else t.assignee_id
    if new_assignee != t.assignee_id:
        t.assignee_id = new_assignee
        to = s.get(User, new_assignee) if new_assignee else None
        activity.event(s, t, None, "assigned", to=activity.name_of(to) or None,
                       to_id=str(to.id) if to else None, rule=name)
        if to is not None:
            activity.follow(s, t.id, to.id, reason="assigned")
            activity.notify(s, [to.id], "assigned", t, f"{activity.label(t)} was assigned to you ({name})")
    elif rule.get("notify_assignee") and t.assignee_id:
        activity.notify(s, [t.assignee_id], "status", t, f"{activity.label(t)}: {name}",
                        rule.get("message") or "")
    if rule.get("priority") and rule["priority"] != t.priority:
        t.priority = rule["priority"]
        activity.event(s, t, None, "priority", to=t.priority, rule=name)
    add, remove = rule.get("add_tags") or [], rule.get("remove_tags") or []
    if add or remove:
        tags = [x for x in t.tags if x not in remove]
        tags += [x for x in add if x not in tags]
        if tags != list(t.tags):
            t.tags = tags[:20]
            activity.event(s, t, None, "tags", tags=list(t.tags), rule=name)
    t.updated_at = now()
    return name


def run_waiting(s: Session, at: datetime | None = None) -> int:
    """Rules for tickets that have sat in a status too long ("Waiting for parts for 3 days → tell Stores").
    Each rule acts once per stay: a ticket that leaves the status and comes back counts again. Returns how many ran."""
    rules = [r for r in get(s).get("rules", []) if r.get("on", True) and r.get("when") == "waiting" and r.get("hours")]
    if not rules:
        return 0
    at = at or now()
    ran = 0
    for rule in rules:
        cutoff = at - timedelta(hours=float(rule["hours"]))
        for t in s.scalars(select(Ticket).where(Ticket.status == rule.get("to"))):
            # When it got to this status: its last status line to here, else when it was made
            since_event = s.scalars(select(TicketEvent).where(
                TicketEvent.ticket_id == t.id, TicketEvent.action == "status",
                TicketEvent.details["to"].astext == t.status,
            ).order_by(TicketEvent.created_at.desc()).limit(1)).first()
            since = since_event.created_at if since_event else t.created_at
            if since > cutoff or not matches(rule, t):
                continue
            stay = str(since_event.id) if since_event else "created"
            done = s.scalar(select(TicketEvent.id).where(
                TicketEvent.ticket_id == t.id, TicketEvent.action == "rule",
                TicketEvent.details["rule_id"].astext == str(rule.get("id")),
                TicketEvent.details["stay"].astext == stay))
            if done:
                continue
            activity.event(s, t, None, "rule", rule_id=str(rule.get("id")), stay=stay, name=rule.get("name"),
                           hours=rule["hours"])
            act(s, t, rule)
            ran += 1
    return ran


def set_queue(s: Session, actor: User | None, t: Ticket, q: Queue | None, rule: str | None = None,
              notify: bool = True) -> None:
    """Puts a ticket in a queue (or takes it out), with a history line and the queue's members told."""
    t.queue_id = q.id if q else None
    activity.event(s, t, actor, "queue", to=q.name if q else None, queue_id=str(q.id) if q else None, rule=rule)
    if q is not None and notify:
        members = set(s.scalars(select(QueueMember.user_id).where(QueueMember.queue_id == q.id)))
        activity.notify(s, members, "queue", t, f"{activity.label(t)} is waiting in {q.name}",
                        f"Moved by {rule}" if rule else "", actor)


def _is_uuid(v) -> bool:
    try:
        uuid.UUID(str(v))
        return True
    except ValueError:
        return False
