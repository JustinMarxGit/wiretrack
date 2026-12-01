"""How tickets move: what each team allows, and what happens by itself when a ticket changes status.

Admins set it up in the app (More → Workflow); nothing is set by default, so tickets move freely until they do.

Per status, all optional:
  roles / queues   only people with one of these roles, or in one of these queues, can set it
  next             the statuses a ticket in this status can go to next (empty: any)
  requires         what's needed before a ticket can be set to it: a note written with the change ("note"), a photo
                   ("photo"), time logged ("time"), a part ("part"), someone assigned ("assignee"), a site ("site")

Rules, run in order after a status change (by a person, in bulk or synced from offline; not when absorbed):
  from / to        the change it reacts to: from any (or some) statuses, to one status
  queue            put the ticket in this queue, take it out ("none"), or leave it (empty)
  assign           "keep", "clear" (nobody, so the queue picks it up), "creator" (who opened it), or a person's id
  priority, add_tags, remove_tags
  notify           tell the queue's members it's waiting for them

Admins (settings.manage) can move tickets past the restrictions unless "admins_bypass" is switched off.
"""

import uuid

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from . import activity, settings
from .errors import ApiError
from .models import Item, Media, Queue, QueueMember, Ticket, TimeEntry, User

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


def apply(s: Session, c, t: Ticket, was: str) -> list[str]:
    """Runs the rules for a status change that just happened. Returns the names of the rules that ran."""
    ran = []
    for rule in get(s).get("rules", []):
        if not rule.get("on", True) or rule.get("to") != t.status:
            continue
        if rule.get("from") and was not in rule["from"]:
            continue
        name = rule.get("name") or "Workflow"
        queue_id = rule.get("queue")
        if queue_id == "none" and t.queue_id is not None:
            set_queue(s, None, t, None, rule=name)
        elif queue_id and queue_id != "none":
            q = s.get(Queue, uuid.UUID(queue_id)) if _is_uuid(queue_id) else None
            if q is not None and t.queue_id != q.id:
                set_queue(s, None, t, q, rule=name, notify=rule.get("notify", True))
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
        ran.append(name)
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
