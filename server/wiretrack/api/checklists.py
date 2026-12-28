"""Checklist templates and the checklists being filled in on items.

A checklist started from a template keeps its own copy of the template, so changing the
template later never changes a checklist someone already started (or finished).
"""

import uuid

from fastapi import APIRouter, Request
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from .. import audit, checklist
from ..auth import Caller, client_ip, now, requires
from ..db import DB
from ..errors import ApiError, bad_request, not_found
from ..models import Category, ChecklistRun, ChecklistTemplate, Item, ItemEvent
from .work import tombstone

router = APIRouter(prefix="/api")


def template_json(t: ChecklistTemplate, used: int | None = None) -> dict:
    out = {"id": str(t.id), "name": t.name, "description": t.description, "blocks": t.blocks, "version": t.version,
           "archived": t.archived, "updated_at": t.updated_at, "rev": t.rev}
    if used is not None:
        out["used"] = used
    return out


def _item_context(item: Item, s: Session) -> dict:
    """What conditions can look at on the item."""
    cat = s.get(Category, item.category_id) if item.category_id else None
    return {"name": item.name, "manufacturer": item.manufacturer, "model": item.model, "serial": item.serial,
            "status": item.status, "category": cat.name if cat else None, "fields": item.fields}


def run_json(s: Session, run: ChecklistRun, item: Item | None = None) -> dict:
    item = item or s.get(Item, run.item_id)
    values = {k: v.get("value") for k, v in run.answers.items()}
    result = checklist.evaluate({"blocks": run.blocks}, _item_context(item, s), values)
    return {"id": str(run.id), "item_id": str(run.item_id),
            "template_id": str(run.template_id) if run.template_id else None,
            "name": run.name, "template_version": run.template_version, "blocks": run.blocks, "answers": run.answers,
            "status": run.status, "completed_at": run.completed_at, "created_at": run.created_at,
            "item": _item_context(item, s), "rows": result["rows"], "answered": result["answered"],
            "total": result["total"], "complete": result["complete"], "rev": run.rev}


def runs_summary(s: Session, item_id: uuid.UUID) -> list[dict]:
    item = s.get(Item, item_id)
    out = []
    for run in s.scalars(select(ChecklistRun).where(ChecklistRun.item_id == item_id).order_by(ChecklistRun.created_at)):
        r = run_json(s, run, item)
        out.append({k: r[k] for k in ("id", "name", "status", "answered", "total", "complete", "completed_at")})
    return out


def _start(s: Session, c: Caller, item: Item, template: ChecklistTemplate) -> ChecklistRun:
    run = ChecklistRun(item_id=item.id, template_id=template.id, name=template.name,
                       template_version=template.version, blocks=template.blocks, created_by=c.user.id)
    item.updated_at = now()  # so phones fetch the item again
    s.add(run)
    s.add(ItemEvent(item_id=item.id, actor_id=c.user.id, actor_name=c.user.display_name or c.user.username,
                    action="checklist_started", details={"name": template.name}))
    return run


def start_category_checklists(s: Session, c: Caller, item: Item) -> None:
    """A new item gets the checklists its category (and the categories above it) start with."""
    ids, cat_id, guard = [], item.category_id, 0
    while cat_id and guard < 10:
        cat = s.get(Category, cat_id)
        if cat is None:
            break
        ids = list(cat.checklists) + ids
        cat_id, guard = cat.parent_id, guard + 1
    for tid in dict.fromkeys(ids):
        t = s.get(ChecklistTemplate, uuid.UUID(tid))
        if t is not None and not t.archived:
            _start(s, c, item, t)


# Templates ----------------------------------------------------------------------------------------

@router.get("/checklist-templates")
def list_templates(c: requires("inventory.view"), s: DB, archived: bool = False):
    used = dict(s.execute(select(ChecklistRun.template_id, func.count()).group_by(ChecklistRun.template_id)).all())
    q = select(ChecklistTemplate).order_by(func.lower(ChecklistTemplate.name))
    if not archived:
        q = q.where(ChecklistTemplate.archived.is_(False))
    return [template_json(t, used.get(t.id, 0)) for t in s.scalars(q)]


@router.get("/checklist-templates/{template_id}")
def get_template(template_id: uuid.UUID, c: requires("inventory.view"), s: DB):
    t = s.get(ChecklistTemplate, template_id)
    if t is None:
        raise not_found("That checklist template")
    return template_json(t)


class TemplateBody(BaseModel):
    id: uuid.UUID | None = None
    name: str = Field(min_length=1, max_length=100)
    description: str = Field(default="", max_length=2000)
    blocks: list = []
    archived: bool = False


def _validate(blocks: list) -> None:
    problems = checklist.validate({"blocks": blocks})
    if problems:
        raise ApiError(400, "invalid_template", problems[0]["message"], problems=problems)


@router.post("/checklist-templates", status_code=201)
def create_template(body: TemplateBody, c: requires("templates.edit"), request: Request, s: DB):
    if body.id and (existing := s.get(ChecklistTemplate, body.id)):
        return template_json(existing)
    _validate(body.blocks)
    t = ChecklistTemplate(name=body.name.strip(), description=body.description.strip(), blocks=body.blocks,
                          created_by=c.user.id)
    if body.id:
        t.id = body.id
    s.add(t)
    s.flush()
    s.refresh(t)
    audit.record(s, "checklist_template_created", actor=c.user, ip=client_ip(request), target_type="template",
                 target_id=t.id, name=t.name)
    return template_json(t, 0)


@router.put("/checklist-templates/{template_id}")
def update_template(template_id: uuid.UUID, body: TemplateBody, c: requires("templates.edit"), s: DB):
    t = s.get(ChecklistTemplate, template_id)
    if t is None:
        raise not_found("That checklist template")
    _validate(body.blocks)
    if body.blocks != t.blocks:
        t.version += 1
    t.name, t.description, t.blocks = body.name.strip(), body.description.strip(), body.blocks
    t.archived = body.archived
    t.updated_at = now()
    s.flush()
    s.refresh(t)
    return template_json(t)


@router.post("/checklist-templates/check")
def check_template(body: TemplateBody, c: requires("templates.edit")):
    """Validates without saving (the builder shows problems as you go)."""
    return {"problems": checklist.validate({"blocks": body.blocks})}


@router.delete("/checklist-templates/{template_id}")
def delete_template(template_id: uuid.UUID, c: requires("templates.edit"), request: Request, s: DB):
    t = s.get(ChecklistTemplate, template_id)
    if t is None:
        raise not_found("That checklist template")
    # Checklists already started keep their own copy; categories just stop adding it
    for cat in s.scalars(select(Category)):
        if str(t.id) in cat.checklists:
            cat.checklists = [x for x in cat.checklists if x != str(t.id)]
    tombstone(s, "checklist_templates", t.id)
    audit.record(s, "checklist_template_deleted", actor=c.user, ip=client_ip(request), target_type="template",
                 target_id=t.id, name=t.name)
    s.delete(t)
    return {"ok": True}


# Checklists on items -----------------------------------------------------------------------------------

class StartBody(BaseModel):
    template_id: uuid.UUID


@router.post("/items/{item_id}/checklists", status_code=201)
def start_checklist(item_id: uuid.UUID, body: StartBody, c: requires("inventory.edit"), s: DB):
    item = s.get(Item, item_id)
    if item is None:
        raise not_found("That item")
    t = s.get(ChecklistTemplate, body.template_id)
    if t is None:
        raise not_found("That checklist template")
    run = _start(s, c, item, t)
    s.flush()
    s.refresh(run)
    return run_json(s, run, item)


def _run(s: Session, run_id: uuid.UUID) -> ChecklistRun:
    run = s.get(ChecklistRun, run_id)
    if run is None:
        raise not_found("That checklist")
    return run


@router.get("/checklists/{run_id}")
def get_checklist(run_id: uuid.UUID, c: requires("inventory.view"), s: DB):
    return run_json(s, _run(s, run_id))


class AnswerBody(BaseModel):
    key: str = Field(min_length=1, max_length=200)
    value: object = None


@router.post("/checklists/{run_id}/answer")
def answer(run_id: uuid.UUID, body: AnswerBody, c: requires("inventory.edit"), s: DB):
    run = s.get(ChecklistRun, run_id, with_for_update=True)
    if run is None:
        raise not_found("That checklist")
    item = s.get(Item, run.item_id)
    current = run_json(s, run, item)
    row = next((r for r in current["rows"] if r["kind"] == "step" and r["key"] == body.key), None)
    if row is None:
        raise bad_request("That step isn't showing on this checklist (an earlier answer may have changed).",
                          "step_hidden")
    block = checklist.find_block({"blocks": run.blocks}, row["block"])
    try:
        value = checklist.check_answer(block, body.value)
    except ValueError as e:
        raise bad_request(str(e), "bad_answer")
    answers = dict(run.answers)
    if value is None:
        answers.pop(body.key, None)
    else:
        answers[body.key] = {"value": value, "by": c.user.display_name or c.user.username, "at": now().isoformat()}
    run.answers = answers
    after = run_json(s, run, item)
    was = run.status
    # With nothing marked required, a checklist is done once every step is answered
    any_required = any(r["kind"] == "step" and r["required"] for r in after["rows"])
    finished = after["complete"] and after["total"] > 0 and (any_required or after["answered"] == after["total"])
    run.status = "done" if finished else "open"
    if run.status == "done" and was != "done":
        run.completed_at = now()
        s.add(ItemEvent(item_id=item.id, actor_id=c.user.id, actor_name=c.user.display_name or c.user.username,
                        action="checklist_done", details={"name": run.name}))
    elif run.status != "done":
        run.completed_at = None
    run.updated_at = item.updated_at = now()
    s.flush()
    s.refresh(run)
    return run_json(s, run, item)


@router.delete("/checklists/{run_id}")
def remove_checklist(run_id: uuid.UUID, c: requires("inventory.edit"), s: DB):
    run = _run(s, run_id)
    tombstone(s, "checklist_runs", run.id)
    s.get(Item, run.item_id).updated_at = now()
    s.delete(run)
    return {"ok": True}

