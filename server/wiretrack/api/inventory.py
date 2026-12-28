"""The inventory: categories, stock places, items, what happened to them, device configurations.

An item is either one device (often with a serial; its quantity is then always 1) or a quantity
of stock (100 m of cable). Using part of a quantity splits the entry: allocating 20 m of a
100 m roll to a ticket leaves 80 m in stock and makes a new 20 m entry on the ticket, so every
installed piece can be traced to where it went.
"""

import os
import uuid
from datetime import date, datetime
from pathlib import Path

from fastapi import APIRouter, File, Form, Query, Request, UploadFile
from fastapi.responses import FileResponse, Response
from pydantic import BaseModel, Field
from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session

from .. import activity, audit, config, pdfwords, vault
from ..auth import Caller, client_ip, now, requires
from ..db import DB
from ..errors import ApiError, bad_request, conflict, not_found
from ..models import (
    Category,
    Item,
    ItemConfig,
    ItemCredential,
    ItemDocument,
    ItemEvent,
    Media,
    Note,
    Site,
    StockPlace,
    Ticket,
    User,
)
from .media import _save, check_storage, content_disposition, remove_files, store
from .work import can_see, media_json, tombstone

router = APIRouter(prefix="/api")

STATUSES = {
    "in_stock": "In stock",
    "allocated": "Allocated to a ticket",
    "installed": "Installed",
    "removed": "Removed",
    "faulty": "Faulty",
    "returned": "Returned",
}
FIELD_TYPES = {"text", "number", "choice", "yes_no", "date"}
DEFAULT_UNITS = ["pcs", "m", "roll", "box", "pack", "kg", "l", "set"]
CONFIG_MAX_BYTES = 50 * 1024 * 1024

Viewer = requires("inventory.view")
Editor = requires("inventory.edit")


def _event(s: Session, item: Item, c: Caller, action: str, **details) -> None:
    item.updated_at = now()  # whatever was added or changed on it, phones fetch the item again
    s.add(ItemEvent(item_id=item.id, actor_id=c.user.id, actor_name=c.user.display_name or c.user.username,
                    action=action, details={k: v for k, v in details.items() if v not in (None, "")}))


# Lists for pickers ---------------------------------------------------------------------------------

def category_json(cat: Category, count: int | None = None) -> dict:
    out = {"id": str(cat.id), "name": cat.name, "parent_id": str(cat.parent_id) if cat.parent_id else None,
           "fields": cat.fields, "checklists": cat.checklists, "rev": cat.rev}
    if count is not None:
        out["items"] = count
    return out


def place_json(p: StockPlace) -> dict:
    return {"id": str(p.id), "name": p.name, "kind": p.kind, "archived": p.archived, "rev": p.rev}


@router.get("/inventory/meta")
def inventory_meta(c: Viewer, s: DB):
    """Everything the item screens need for their pickers, in one request."""
    counts = dict(s.execute(select(Item.category_id, func.count()).group_by(Item.category_id)).all())
    units = sorted(set(DEFAULT_UNITS) | {u for (u,) in s.execute(select(Item.unit).distinct()) if u})
    makers = sorted({m for (m,) in s.execute(select(Item.manufacturer).distinct()) if m}, key=str.lower)
    tags = sorted({t for (ts,) in s.execute(select(Item.tags)) for t in ts}, key=str.lower)
    return {
        "categories": [category_json(x, counts.get(x.id, 0)) for x in
                       s.scalars(select(Category).order_by(func.lower(Category.name)))],
        "stock_places": [place_json(p) for p in
                         s.scalars(select(StockPlace).where(StockPlace.archived.is_(False))
                                   .order_by(func.lower(StockPlace.name)))],
        "statuses": [{"key": k, "label": v} for k, v in STATUSES.items()],
        "units": units, "manufacturers": makers, "tags": tags,
    }


class FieldDef(BaseModel):
    key: str = Field(default="", max_length=40)
    label: str = Field(min_length=1, max_length=60)
    type: str = "text"
    options: list[str] = []
    unit: str = Field(default="", max_length=20)


class CategoryBody(BaseModel):
    id: uuid.UUID | None = None
    name: str = Field(min_length=1, max_length=100)
    parent_id: uuid.UUID | None = None
    fields: list[FieldDef] = []
    checklists: list[uuid.UUID] = []  # templates new items in it start with


def _clean_fields(fields: list[FieldDef]) -> list[dict]:
    out, seen = [], set()
    for f in fields:
        if f.type not in FIELD_TYPES:
            raise bad_request(f"Field type must be one of {', '.join(sorted(FIELD_TYPES))}.")
        key = (f.key or "".join(ch if ch.isalnum() else "_" for ch in f.label.lower())).strip("_")[:40] or "field"
        while key in seen:
            key += "_"
        seen.add(key)
        if f.type == "choice" and not [o for o in f.options if o.strip()]:
            raise bad_request(f"\"{f.label}\" is a choice, so it needs some options.")
        out.append({"key": key, "label": f.label.strip(), "type": f.type,
                    "options": [o.strip() for o in f.options if o.strip()], "unit": f.unit.strip()})
    return out


def _template_ids(s: Session, ids: list[uuid.UUID]) -> list[str]:
    from ..models import ChecklistTemplate
    found = {t.id for t in s.scalars(select(ChecklistTemplate).where(ChecklistTemplate.id.in_(ids)))} if ids else set()
    missing = set(ids) - found
    if missing:
        raise not_found("That checklist template")
    return [str(i) for i in dict.fromkeys(ids)]


def _check_parent(s: Session, cat_id: uuid.UUID | None, parent_id: uuid.UUID | None) -> None:
    seen = {cat_id}
    while parent_id is not None:
        if parent_id in seen:
            raise bad_request("A category can't be inside itself.")
        parent = s.get(Category, parent_id)
        if parent is None:
            raise not_found("That parent category")
        seen.add(parent_id)
        parent_id = parent.parent_id


@router.post("/categories", status_code=201)
def create_category(body: CategoryBody, c: requires("categories.edit"), request: Request, s: DB):
    if body.id and (existing := s.get(Category, body.id)):
        return category_json(existing)
    _check_parent(s, body.id, body.parent_id)
    cat = Category(name=body.name.strip(), parent_id=body.parent_id, fields=_clean_fields(body.fields),
                   checklists=_template_ids(s, body.checklists))
    if body.id:
        cat.id = body.id
    s.add(cat)
    s.flush()
    s.refresh(cat)
    audit.record(s, "category_created", actor=c.user, ip=client_ip(request), target_type="category",
                 target_id=cat.id, name=cat.name)
    return category_json(cat, 0)


@router.put("/categories/{category_id}")
def update_category(category_id: uuid.UUID, body: CategoryBody, c: requires("categories.edit"), s: DB):
    cat = s.get(Category, category_id)
    if cat is None:
        raise not_found("That category")
    _check_parent(s, cat.id, body.parent_id)
    cat.name, cat.parent_id, cat.fields = body.name.strip(), body.parent_id, _clean_fields(body.fields)
    cat.checklists = _template_ids(s, body.checklists)
    s.flush()
    s.refresh(cat)
    return category_json(cat)


@router.delete("/categories/{category_id}")
def delete_category(category_id: uuid.UUID, c: requires("categories.edit"), request: Request, s: DB):
    cat = s.get(Category, category_id)
    if cat is None:
        raise not_found("That category")
    # Items and sub-categories move up to the parent rather than being lost
    for item in s.scalars(select(Item).where(Item.category_id == cat.id)):
        item.category_id = cat.parent_id
    for sub in s.scalars(select(Category).where(Category.parent_id == cat.id)):
        sub.parent_id = cat.parent_id
    tombstone(s, "categories", cat.id)
    audit.record(s, "category_deleted", actor=c.user, ip=client_ip(request), target_type="category",
                 target_id=cat.id, name=cat.name)
    s.delete(cat)
    return {"ok": True}


class PlaceBody(BaseModel):
    id: uuid.UUID | None = None
    name: str = Field(min_length=1, max_length=100)
    kind: str = "store"
    archived: bool = False


@router.post("/stock-places", status_code=201)
def create_place(body: PlaceBody, c: requires("categories.edit"), s: DB):
    if body.id and (existing := s.get(StockPlace, body.id)):
        return place_json(existing)
    if body.kind not in ("store", "vehicle", "other"):
        raise bad_request("kind must be store, vehicle or other.")
    p = StockPlace(name=body.name.strip(), kind=body.kind)
    if body.id:
        p.id = body.id
    s.add(p)
    s.flush()
    s.refresh(p)
    return place_json(p)


@router.put("/stock-places/{place_id}")
def update_place(place_id: uuid.UUID, body: PlaceBody, c: requires("categories.edit"), s: DB):
    p = s.get(StockPlace, place_id)
    if p is None:
        raise not_found("That stock place")
    p.name, p.kind, p.archived = body.name.strip(), body.kind, body.archived
    s.flush()
    s.refresh(p)
    return place_json(p)


# Items ---------------------------------------------------------------------------------------------

def _descendants(s: Session, category_id: uuid.UUID) -> set[uuid.UUID]:
    rows = s.execute(select(Category.id, Category.parent_id)).all()
    children: dict = {}
    for cid, pid in rows:
        children.setdefault(pid, []).append(cid)
    out, todo = set(), [category_id]
    while todo:
        cur = todo.pop()
        if cur not in out:
            out.add(cur)
            todo.extend(children.get(cur, []))
    return out


def _render(s: Session, items: list[Item]) -> list[dict]:
    cats = {x.id: x.name for x in s.scalars(select(Category).where(Category.id.in_({i.category_id for i in items
                                                                                    if i.category_id})))}
    places = {x.id: x.name for x in s.scalars(select(StockPlace).where(
        StockPlace.id.in_({i.stock_place_id for i in items if i.stock_place_id})))}
    sites = {x.id: x.name for x in s.scalars(select(Site).where(Site.id.in_({i.site_id for i in items if i.site_id})))}
    tickets = {x.id: x for x in s.scalars(select(Ticket).where(Ticket.id.in_({i.ticket_id for i in items
                                                                              if i.ticket_id})))}

    def ref(table, key):
        return {"id": str(key), "name": table[key]} if key in table else None

    # The first photo of each item, shown next to its name in lists
    photos: dict = {}
    if items:
        for item_id, media_id, rev in s.execute(
                select(Media.item_id, Media.id, Media.rev).where(Media.item_id.in_([i.id for i in items]),
                                                                 Media.kind == "photo", Media.thumb_path.isnot(None))
                .order_by(Media.item_id, Media.created_at)):
            photos.setdefault(item_id, (str(media_id), rev))
        # A piece split off a roll shows the photo of the entry it came from
        parents = {i.parent_id for i in items if i.id not in photos and i.parent_id}
        if parents:
            parent_photos: dict = {}
            for item_id, media_id, rev in s.execute(
                    select(Media.item_id, Media.id, Media.rev).where(Media.item_id.in_(parents), Media.kind == "photo",
                                                                     Media.thumb_path.isnot(None))
                    .order_by(Media.item_id, Media.created_at)):
                parent_photos.setdefault(item_id, (str(media_id), rev))
            for i in items:
                if i.id not in photos and i.parent_id in parent_photos:
                    photos[i.id] = parent_photos[i.parent_id]

    out = []
    for i in items:
        t = tickets.get(i.ticket_id)
        out.append({
            "id": str(i.id), "name": i.name, "category": ref(cats, i.category_id),
            "manufacturer": i.manufacturer, "model": i.model, "part_number": i.part_number, "serial": i.serial,
            "quantity": i.quantity, "unit": i.unit, "status": i.status,
            "stock_place": ref(places, i.stock_place_id), "site": ref(sites, i.site_id),
            "ticket": {"id": str(t.id), "number": t.number, "title": t.title} if t else None,
            "install_location": i.install_location, "installed_at": i.installed_at, "low_stock": i.low_stock,
            "is_low": i.status == "in_stock" and i.low_stock is not None and i.quantity <= i.low_stock,
            "notes": i.notes, "fields": i.fields, "tags": i.tags,
            "parent_id": str(i.parent_id) if i.parent_id else None,
            "photo": photos[i.id][0] if i.id in photos else None,
            "photo_rev": photos[i.id][1] if i.id in photos else None,
            "created_at": i.created_at, "updated_at": i.updated_at, "rev": i.rev,
        })
    return out


@router.get("/items")
def list_items(c: Viewer, s: DB, q: str = "", category_id: str = "", status: str = "",
               stock_place_id: uuid.UUID | None = None, site_id: uuid.UUID | None = None, ticket: str = "",
               tag: str = "", has_serial: bool | None = None, low: bool = False, manufacturer: str = "",
               installed_from: date | None = None, installed_to: date | None = None, sort: str = "updated",
               open_checklist: bool = False,
               limit: int = Query(default=200, ge=1, le=1000), offset: int = Query(default=0, ge=0)):
    query = select(Item)
    if q.strip():
        like = f"%{q.strip()}%"
        query = query.where(or_(Item.name.ilike(like), Item.serial.ilike(like), Item.part_number.ilike(like),
                                Item.model.ilike(like), Item.manufacturer.ilike(like), Item.notes.ilike(like),
                                Item.install_location.ilike(like)))
    if category_id.strip():
        # One or more categories (with their subcategories), "none" for items without one
        wanted, ids = category_id.split(","), set()
        for x in (x.strip() for x in wanted if x.strip() and x.strip() != "none"):
            try:
                ids |= _descendants(s, uuid.UUID(x))
            except ValueError:
                raise ApiError(422, "bad_category", "That category isn't valid.") from None
        conds = [Item.category_id.in_(ids)] if ids else []
        if "none" in (x.strip() for x in wanted):
            conds.append(Item.category_id.is_(None))
        query = query.where(or_(*conds))
    if status:
        query = query.where(Item.status.in_([x for x in status.split(",") if x]))
    if stock_place_id:
        query = query.where(Item.stock_place_id == stock_place_id)
    if site_id:
        query = query.where(Item.site_id == site_id)
    if ticket.strip():
        # A ticket id or its number (20261129-1)
        try:
            query = query.where(Item.ticket_id == uuid.UUID(ticket))
        except ValueError:
            query = query.join(Ticket, Ticket.id == Item.ticket_id).where(Ticket.number.ilike(f"%{ticket.strip()}%"))
    if tag:
        query = query.where(Item.tags.contains([tag]))
    if has_serial is not None:
        query = query.where(Item.serial.isnot(None) if has_serial else Item.serial.is_(None))
    if low:
        query = query.where(Item.status == "in_stock", Item.low_stock.isnot(None), Item.quantity <= Item.low_stock)
    if manufacturer:
        query = query.where(func.lower(Item.manufacturer) == manufacturer.lower())
    if open_checklist:
        from ..models import ChecklistRun
        query = query.where(Item.id.in_(select(ChecklistRun.item_id).where(ChecklistRun.status == "open")))
    if installed_from:
        query = query.where(Item.installed_at >= installed_from)
    if installed_to:
        query = query.where(Item.installed_at < datetime.combine(installed_to, datetime.max.time()))
    order = {"name": func.lower(Item.name), "quantity": Item.quantity.desc(), "installed": Item.installed_at.desc()
             .nullslast(), "updated": Item.updated_at.desc()}.get(sort, Item.updated_at.desc())
    items = s.scalars(query.order_by(order, Item.id).limit(limit).offset(offset)).all()
    return _render(s, list(items))


class ItemBody(BaseModel):
    id: uuid.UUID | None = None
    name: str = Field(min_length=1, max_length=200)
    category_id: uuid.UUID | None = None
    manufacturer: str = Field(default="", max_length=100)
    model: str = Field(default="", max_length=100)
    part_number: str = Field(default="", max_length=100)
    serial: str | None = Field(default=None, max_length=100)
    quantity: float = Field(default=1, gt=0, le=1_000_000)
    unit: str = Field(default="pcs", min_length=1, max_length=20)
    status: str = "in_stock"
    stock_place_id: uuid.UUID | None = None
    site_id: uuid.UUID | None = None
    install_location: str = Field(default="", max_length=200)
    low_stock: float | None = Field(default=None, ge=0)
    notes: str = Field(default="", max_length=20000)
    fields: dict = {}
    tags: list[str] = []
    # How many there were when the person opened the form, so saving it can't undo stock used in the meantime
    quantity_was: float | None = None


def _check_item(s: Session, body: ItemBody, item_id: uuid.UUID | None = None) -> str | None:
    if body.status not in STATUSES:
        raise bad_request("Unknown status.")
    if body.category_id and s.get(Category, body.category_id) is None:
        raise not_found("That category")
    if body.stock_place_id and s.get(StockPlace, body.stock_place_id) is None:
        raise not_found("That stock place")
    if body.site_id and s.get(Site, body.site_id) is None:
        raise not_found("That site")
    serial = (body.serial or "").strip() or None
    if serial:
        if body.quantity != 1:
            raise bad_request("An item with a serial number is one device, so its quantity is 1.")
        clash = s.scalar(select(Item).where(func.lower(Item.serial) == serial.lower(), Item.id != item_id))
        if clash:
            raise conflict(f"Serial {serial} is already in the inventory ({clash.name}).", "serial_taken")
    return serial


def _apply(item: Item, body: ItemBody, serial: str | None) -> None:
    item.name, item.category_id = body.name.strip(), body.category_id
    item.manufacturer, item.model, item.part_number = body.manufacturer.strip(), body.model.strip(), \
        body.part_number.strip()
    item.serial, item.quantity, item.unit = serial, body.quantity, body.unit.strip()
    item.status, item.stock_place_id, item.site_id = body.status, body.stock_place_id, body.site_id
    item.install_location, item.low_stock, item.notes = body.install_location.strip(), body.low_stock, body.notes
    item.fields = {str(k)[:40]: v for k, v in body.fields.items() if v not in (None, "")}
    item.tags = sorted({t.strip() for t in body.tags if t.strip()})[:30]


def _item(s: Session, item_id: uuid.UUID) -> Item:
    item = s.get(Item, item_id)
    if item is None:
        raise not_found("That item")
    return item


@router.post("/items", status_code=201)
def create_item(body: ItemBody, c: Editor, request: Request, s: DB):
    if body.id and (existing := s.get(Item, body.id)):
        return _render(s, [existing])[0]
    serial = _check_item(s, body)
    item = Item(created_by=c.user.id)
    if body.id:
        item.id = body.id
    _apply(item, body, serial)
    if item.status == "installed":
        item.installed_at = now()
    s.add(item)
    s.flush()
    _event(s, item, c, "created", quantity=item.quantity, unit=item.unit, status=item.status)
    from .checklists import start_category_checklists
    start_category_checklists(s, c, item)
    s.refresh(item)
    return _render(s, [item])[0]


def config_json(cfg: ItemConfig, names: dict) -> dict:
    return {"id": str(cfg.id), "name": cfg.name, "version": cfg.version, "kind": cfg.kind,
            "body": cfg.body if cfg.kind == "text" else "", "filename": cfg.filename,
            "content_type": cfg.content_type, "size": cfg.size, "note": cfg.note,
            "by": names.get(cfg.created_by, ""), "created_at": cfg.created_at}


@router.get("/items/{item_id}")
def get_item(item_id: uuid.UUID, c: Viewer, s: DB):
    item = _item(s, item_id)
    out = _render(s, [item])[0]
    out["history"] = [{"at": e.at, "by": e.actor_name, "action": e.action, "details": e.details}
                      for e in s.scalars(select(ItemEvent).where(ItemEvent.item_id == item.id)
                                         .order_by(ItemEvent.at.desc(), ItemEvent.id.desc()).limit(200))]
    out["media_list"] = [media_json(m) for m in
                         s.scalars(select(Media).where(Media.item_id == item.id).order_by(Media.created_at))]
    from .checklists import runs_summary
    out["checklists"] = runs_summary(s, item.id)
    out["documents"] = item_documents(s, item)
    if c.has("inventory.passwords"):
        out["logins"] = [credential_json(x) for x in s.scalars(
            select(ItemCredential).where(ItemCredential.item_id == item.id).order_by(ItemCredential.label))]
    if c.has("inventory.configs"):
        configs = s.scalars(select(ItemConfig).where(ItemConfig.item_id == item.id)
                            .order_by(ItemConfig.name, ItemConfig.version.desc())).all()
        names = {u.id: u.display_name or u.username for u in
                 s.scalars(select(User).where(User.id.in_({x.created_by for x in configs if x.created_by})))}
        latest: dict = {}
        for cfg in configs:
            latest.setdefault(cfg.name, {**config_json(cfg, names), "versions": 0})["versions"] += 1
        out["configs"] = list(latest.values())
    return out


@router.put("/items/{item_id}")
def update_item(item_id: uuid.UUID, body: ItemBody, c: Editor, s: DB):
    item = s.get(Item, item_id, with_for_update=True)
    if item is None:
        raise not_found("That item")
    if body.quantity_was is not None and abs(item.quantity - body.quantity_was) > 1e-9:
        raise conflict(f"Someone changed the stock while you were editing: there's {item.quantity:g} {item.unit} now. "
                       "Open it again and make your change.", "stock_changed")
    serial = _check_item(s, body, item.id)
    before = {k: getattr(item, k) for k in ("name", "serial", "quantity", "status", "install_location")}
    was = item.status
    _apply(item, body, serial)
    if item.status == "installed" and was != "installed":
        item.installed_at = now()
    item.updated_at = now()
    changed = {k: getattr(item, k) for k in before if getattr(item, k) != before[k]}
    s.flush()
    if changed:
        _event(s, item, c, "edited", **{k: str(v) for k, v in changed.items()})
    s.refresh(item)
    return _render(s, [item])[0]


@router.delete("/items/{item_id}")
def delete_item(item_id: uuid.UUID, c: requires("inventory.delete"), request: Request, s: DB):
    item = _item(s, item_id)
    media = s.scalars(select(Media).where(Media.item_id == item.id)).all()
    configs = s.scalars(select(ItemConfig).where(ItemConfig.item_id == item.id)).all()
    docs = s.scalars(select(ItemDocument).where(ItemDocument.item_id == item.id)).all()
    # A manual shared with the model moves to another item of that model instead of going with this one
    others = _same_model(s, item)
    if others:
        for d in [d for d in docs if d.model_key and d.model_key == _model_key(item)]:
            d.item_id = others[0].id
            docs.remove(d)
        for other in others:
            other.updated_at = now()
        s.flush()
    for m in media:
        tombstone(s, "media", m.id)
    tombstone(s, "items", item.id)
    audit.record(s, "item_deleted", actor=c.user, ip=client_ip(request), target_type="item", target_id=item.id,
                 name=item.name, serial=item.serial)
    s.delete(item)
    s.flush()
    remove_files(media)
    root = config.MEDIA_DIR
    for cfg in configs:
        if cfg.path:
            (root / cfg.path).unlink(missing_ok=True)
    for d in docs:
        (root / d.path).unlink(missing_ok=True)
        pdfwords.sidecar(root / d.path).unlink(missing_ok=True)
    return {"ok": True}


# Moving stock around -------------------------------------------------------------------------------

class Action(BaseModel):
    # allocate: to a ticket · install: at a site/spot · move: to a stock place · status: faulty, removed…
    action: str
    quantity: float | None = Field(default=None, gt=0)  # leave out for all of it
    ticket_id: uuid.UUID | None = None
    site_id: uuid.UUID | None = None
    stock_place_id: uuid.UUID | None = None
    install_location: str | None = Field(default=None, max_length=200)
    status: str | None = None
    note: str = Field(default="", max_length=500)


def _split(s: Session, item: Item, quantity: float, c: Caller) -> Item:
    """Takes `quantity` off `item` as a new entry; returns the entry to act on."""
    if quantity is None or quantity >= item.quantity - 1e-9:
        return item
    if item.serial:
        raise bad_request("A device with a serial number can't be split.")
    part = Item(name=item.name, category_id=item.category_id, manufacturer=item.manufacturer, model=item.model,
                part_number=item.part_number, quantity=quantity, unit=item.unit, status=item.status,
                stock_place_id=item.stock_place_id, site_id=item.site_id, ticket_id=item.ticket_id,
                install_location=item.install_location, installed_at=item.installed_at,
                notes=item.notes, fields=dict(item.fields), tags=list(item.tags), parent_id=item.id,
                created_by=c.user.id)
    item.quantity = round(item.quantity - quantity, 6)
    item.updated_at = now()
    s.add(part)
    s.flush()
    _event(s, item, c, "split", quantity=quantity, unit=item.unit, left=item.quantity, into=str(part.id))
    _event(s, part, c, "split_from", quantity=quantity, unit=item.unit, source=str(item.id))
    return part


def _ticket_note(s: Session, c, t: Ticket, item: Item, text: str | None) -> None:
    """A note given with a part also goes on the ticket, tied to the part, so the ticket's notes say which part."""
    if text and text.strip():
        s.add(Note(ticket_id=t.id, author_id=c.user.id, body=text.strip(), item_id=item.id))
        activity.follow(s, t.id, c.user.id, reason="noted")


@router.post("/items/{item_id}/action")
def act(item_id: uuid.UUID, body: Action, c: Editor, request: Request, s: DB):
    item = s.get(Item, item_id, with_for_update=True)
    if item is None:
        raise not_found("That item")
    if body.quantity is not None and body.quantity > item.quantity + 1e-9:
        raise bad_request(f"There's only {item.quantity:g} {item.unit} here.")
    if body.action == "allocate":
        t = s.get(Ticket, body.ticket_id) if body.ticket_id else None
        if t is None or not can_see(c, t, s):
            raise not_found("That ticket")
        target = _split(s, item, body.quantity, c)
        target.status, target.ticket_id, target.stock_place_id = "allocated", t.id, None
        target.site_id = t.site_id or target.site_id
        t.updated_at = now()
        _event(s, target, c, "allocated", ticket=t.number, quantity=target.quantity, unit=target.unit, note=body.note)
        activity.event(s, t, c.user, "part", item_id=str(target.id), name=target.name,
                       amount=f"{target.quantity:g} {target.unit}", how="allocated")
        _ticket_note(s, c, t, target, body.note)
    elif body.action == "install":
        site = s.get(Site, body.site_id) if body.site_id else None
        if body.site_id and site is None:
            raise not_found("That site")
        t = s.get(Ticket, body.ticket_id) if body.ticket_id else None
        if body.ticket_id and (t is None or not can_see(c, t, s)):
            raise not_found("That ticket")
        target = _split(s, item, body.quantity, c)
        target.status, target.stock_place_id, target.installed_at = "installed", None, now()
        if t is not None:
            target.ticket_id = t.id
        target.site_id = (site.id if site else None) or (t.site_id if t else None) or target.site_id
        if body.install_location is not None:
            target.install_location = body.install_location.strip()
        where = s.get(Site, target.site_id).name if target.site_id else None
        _event(s, target, c, "installed", site=where, spot=target.install_location,
               ticket=t.number if t else None, quantity=target.quantity, unit=target.unit, note=body.note)
        if t is not None:
            activity.event(s, t, c.user, "part", item_id=str(target.id), name=target.name,
                           amount=f"{target.quantity:g} {target.unit}", how="installed",
                           spot=target.install_location or None)
            _ticket_note(s, c, t, target, body.note)
    elif body.action == "move":
        place = s.get(StockPlace, body.stock_place_id) if body.stock_place_id else None
        if place is None:
            raise not_found("That stock place")
        target = _split(s, item, body.quantity, c)
        target.status, target.stock_place_id, target.ticket_id, target.site_id = "in_stock", place.id, None, None
        target.install_location, target.installed_at = "", None
        _event(s, target, c, "moved", to=place.name, quantity=target.quantity, unit=target.unit, note=body.note)
    elif body.action == "status":
        if body.status not in STATUSES:
            raise bad_request("Unknown status.")
        target = _split(s, item, body.quantity, c)
        target.status = body.status
        _event(s, target, c, "status", status=STATUSES[body.status], quantity=target.quantity, note=body.note)
    else:
        raise bad_request("action must be allocate, install, move or status.")
    target.updated_at = now()
    s.flush()
    if target.id != item.id:
        s.refresh(item)
    s.refresh(target)
    rendered = _render(s, [item, target] if target.id != item.id else [item])
    return {"item": rendered[-1], "rest": rendered[0] if target.id != item.id else None}


# Device configurations ------------------------------------------------------------------------------

Configs = requires("inventory.configs")


def _next_version(s: Session, item: Item, name: str) -> int:
    return (s.scalar(select(func.max(ItemConfig.version)).where(ItemConfig.item_id == item.id,
                                                                ItemConfig.name == name)) or 0) + 1


class TextConfig(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    body: str = Field(max_length=2_000_000)
    note: str = Field(default="", max_length=300)


@router.post("/items/{item_id}/configs", status_code=201)
def save_text_config(item_id: uuid.UUID, body: TextConfig, c: Configs, s: DB):
    c.need("inventory.edit")
    item = _item(s, item_id)
    cfg = ItemConfig(item_id=item.id, name=body.name.strip(), version=_next_version(s, item, body.name.strip()),
                     kind="text", body=body.body, size=len(body.body.encode()), note=body.note.strip(),
                     created_by=c.user.id)
    s.add(cfg)
    _event(s, item, c, "config_saved", name=cfg.name, version=cfg.version)
    s.flush()
    s.refresh(cfg)
    return config_json(cfg, {c.user.id: c.user.display_name or c.user.username})


@router.post("/items/{item_id}/configs/file", status_code=201)
def save_file_config(item_id: uuid.UUID, c: Configs, s: DB, file: UploadFile = File(...),
                     name: str = Form(..., min_length=1, max_length=100), note: str = Form(default="")):
    c.need("inventory.edit")
    item = _item(s, item_id)
    root = check_storage()
    cfg_id = uuid.uuid4()
    # Kept as an opaque file: never served inline or run, only downloaded
    rel = Path("inventory") / str(item.id) / "configs" / f"{cfg_id}.bin"
    size, _ = _save(file, root / rel, CONFIG_MAX_BYTES)
    filename = os.path.basename(file.filename or "config")[:200]
    cfg = ItemConfig(item_id=item.id, name=name.strip(), version=_next_version(s, item, name.strip()), kind="file",
                     filename=filename, path=str(rel), content_type="application/octet-stream", size=size,
                     note=note.strip()[:300], created_by=c.user.id)
    cfg.id = cfg_id
    s.add(cfg)
    _event(s, item, c, "config_saved", name=cfg.name, version=cfg.version, file=filename)
    s.flush()
    s.refresh(cfg)
    return config_json(cfg, {c.user.id: c.user.display_name or c.user.username})


@router.get("/items/{item_id}/configs/{name}")
def config_versions(item_id: uuid.UUID, name: str, c: Configs, s: DB):
    item = _item(s, item_id)
    rows = s.scalars(select(ItemConfig).where(ItemConfig.item_id == item.id, ItemConfig.name == name)
                     .order_by(ItemConfig.version.desc())).all()
    if not rows:
        raise not_found("That configuration")
    names = {u.id: u.display_name or u.username for u in
             s.scalars(select(User).where(User.id.in_({x.created_by for x in rows if x.created_by})))}
    return [config_json(r, names) for r in rows]


@router.get("/configs/{config_id}/download")
def download_config(config_id: uuid.UUID, c: Configs, s: DB):
    cfg = s.get(ItemConfig, config_id)
    if cfg is None:
        raise not_found("That configuration")
    disposition = {"Content-Disposition": content_disposition("attachment",
                                                              cfg.filename or f"{cfg.name}-v{cfg.version}.txt")}
    if cfg.kind == "text":
        return Response(cfg.body, media_type="text/plain; charset=utf-8", headers=disposition)
    path = config.MEDIA_DIR / cfg.path
    if not path.is_file():
        raise ApiError(503, "storage_unavailable", "The file isn't reachable (is the NAS connected?).")
    return FileResponse(path, media_type="application/octet-stream", headers=disposition)


# Item photos ------------------------------------------------------------------------------------------

@router.post("/items/{item_id}/media", status_code=201)
def item_photo(item_id: uuid.UUID, c: Editor, s: DB, file: UploadFile = File(...),
               thumb: UploadFile | None = File(default=None), id: uuid.UUID | None = Form(default=None),
               caption: str = Form(default=""), duration_ms: int | None = Form(default=None)):
    item = _item(s, item_id)
    if id and (existing := s.get(Media, id)):
        if existing.item_id != item.id:
            raise conflict("That id is already used.", "id_taken")
        return media_json(existing)
    m = store(c, Path("inventory") / str(item.id), file, thumb, id or uuid.uuid4(), item_id=item.id)
    m.caption = caption[:2000]
    m.duration_ms = duration_ms if m.kind == "video" else None
    s.add(m)
    item.updated_at = now()
    s.flush()
    s.refresh(m)
    return media_json(m)


# Parts on a ticket -------------------------------------------------------------------------------------

@router.get("/tickets/{ticket_id}/parts")
def ticket_parts(ticket_id: uuid.UUID, c: Viewer, s: DB):
    t = s.get(Ticket, ticket_id)
    if t is None or not can_see(c, t, s):
        raise not_found("That ticket")
    return _render(s, list(s.scalars(select(Item).where(Item.ticket_id == t.id).order_by(Item.name))))



# Device logins ---------------------------------------------------------------------------------------
#
# Passwords are vault-encrypted, never part of item lists or searches, and every time one is
# shown it goes in the audit log.

Passwords = requires("inventory.passwords")


def credential_json(cred: ItemCredential, reveal: bool = False) -> dict:
    out = {"id": str(cred.id), "label": cred.label, "username": cred.username, "address": cred.address,
           "note": cred.note, "has_secret": bool(cred.secret), "updated_at": cred.updated_at}
    if reveal:
        out["secret"] = vault.decrypt(cred.secret)
    return out


@router.get("/items/{item_id}/logins")
def list_logins(item_id: uuid.UUID, c: Passwords, s: DB):
    item = _item(s, item_id)
    return [credential_json(x) for x in
            s.scalars(select(ItemCredential).where(ItemCredential.item_id == item.id).order_by(ItemCredential.label))]


class LoginBody(BaseModel):
    label: str = Field(min_length=1, max_length=100)
    username: str = Field(default="", max_length=200)
    secret: str | None = Field(default=None, max_length=500)  # None keeps the stored one when editing
    address: str = Field(default="", max_length=300)
    note: str = Field(default="", max_length=500)


@router.post("/items/{item_id}/logins", status_code=201)
def add_login(item_id: uuid.UUID, body: LoginBody, c: Passwords, request: Request, s: DB):
    c.need("inventory.edit")
    item = _item(s, item_id)
    cred = ItemCredential(item_id=item.id, label=body.label.strip(), username=body.username.strip(),
                          secret=vault.encrypt(body.secret or ""), address=body.address.strip(),
                          note=body.note.strip(), created_by=c.user.id)
    s.add(cred)
    _event(s, item, c, "login_added", label=cred.label)
    audit.record(s, "device_login_added", actor=c.user, ip=client_ip(request), target_type="item",
                 target_id=item.id, label=cred.label)
    s.flush()
    s.refresh(cred)
    return credential_json(cred)


def _login(s: Session, login_id: uuid.UUID) -> ItemCredential:
    cred = s.get(ItemCredential, login_id)
    if cred is None:
        raise not_found("That login")
    return cred


@router.put("/logins/{login_id}")
def edit_login(login_id: uuid.UUID, body: LoginBody, c: Passwords, request: Request, s: DB):
    c.need("inventory.edit")
    cred = _login(s, login_id)
    cred.label, cred.username = body.label.strip(), body.username.strip()
    cred.address, cred.note = body.address.strip(), body.note.strip()
    if body.secret is not None:
        cred.secret = vault.encrypt(body.secret)
    cred.updated_at = _item(s, cred.item_id).updated_at = now()
    audit.record(s, "device_login_changed", actor=c.user, ip=client_ip(request), target_type="item",
                 target_id=cred.item_id, label=cred.label, password_changed=body.secret is not None)
    s.flush()
    s.refresh(cred)
    return credential_json(cred)


@router.post("/logins/{login_id}/reveal")
def reveal_login(login_id: uuid.UUID, c: Passwords, request: Request, s: DB):
    """Shows the password; a POST so it's never cached, and always audited."""
    cred = _login(s, login_id)
    audit.record(s, "device_login_shown", actor=c.user, ip=client_ip(request), target_type="item",
                 target_id=cred.item_id, label=cred.label)
    return credential_json(cred, reveal=True)


@router.delete("/logins/{login_id}")
def delete_login(login_id: uuid.UUID, c: Passwords, request: Request, s: DB):
    c.need("inventory.edit")
    cred = _login(s, login_id)
    tombstone(s, "item_credentials", cred.id)
    _item(s, cred.item_id).updated_at = now()
    audit.record(s, "device_login_deleted", actor=c.user, ip=client_ip(request), target_type="item",
                 target_id=cred.item_id, label=cred.label)
    s.delete(cred)
    return {"ok": True}


# Documents (manuals, datasheets, certificates) --------------------------------------------------------

DOC_MAX_BYTES = 200 * 1024 * 1024


def _model_key(item: Item) -> str:
    if not item.manufacturer.strip() or not item.model.strip():
        return ""
    return f"{item.manufacturer.strip().lower()}|{item.model.strip().lower()}"[:210]


def _same_model(s: Session, item: Item) -> list[Item]:
    """The other items that show documents shared with this one's model."""
    key = _model_key(item)
    if not key:
        return []
    return [i for i in s.scalars(select(Item).where(
        Item.id != item.id, func.lower(func.trim(Item.manufacturer)) == item.manufacturer.strip().lower(),
        func.lower(func.trim(Item.model)) == item.model.strip().lower()).order_by(Item.created_at))]


def document_json(d: ItemDocument, item_id: uuid.UUID) -> dict:
    return {"id": str(d.id), "title": d.title, "filename": d.filename, "content_type": d.content_type,
            "size": d.size, "shared": bool(d.model_key), "from_other_item": d.item_id != item_id,
            "created_at": d.created_at}


def item_documents(s: Session, item: Item) -> list[dict]:
    """The item's own documents, then the ones shared by other items of the same model."""
    key = _model_key(item)
    q = select(ItemDocument).where(or_(ItemDocument.item_id == item.id,
                                       ItemDocument.model_key == key if key else False))
    docs = s.scalars(q.order_by(ItemDocument.item_id != item.id, func.lower(ItemDocument.title))).all()
    return [document_json(d, item.id) for d in docs]


@router.post("/items/{item_id}/documents", status_code=201)
def upload_document(item_id: uuid.UUID, c: Editor, request: Request, s: DB, file: UploadFile = File(...),
                    title: str = Form(default="", max_length=200), share_with_model: bool = Form(default=False)):
    item = _item(s, item_id)
    if share_with_model and not _model_key(item):
        raise bad_request("Fill in the manufacturer and model first, so it can be shared with that model.")
    root = check_storage()
    doc_id = uuid.uuid4()
    filename = os.path.basename(file.filename or "document")[:200] or "document"
    rel = Path("inventory") / str(item.id) / "documents" / f"{doc_id}.bin"
    size, head = _save(file, root / rel, DOC_MAX_BYTES)
    from .media import sniff
    kind = sniff(head)
    ctype = "application/pdf" if head.startswith(b"%PDF-") else (kind[1] if kind and kind[0] == "photo" else
                                                               "application/octet-stream")
    d = ItemDocument(item_id=item.id, title=(title.strip() or filename.rsplit(".", 1)[0])[:200], filename=filename,
                     content_type=ctype, size=size, path=str(rel),
                     model_key=_model_key(item) if share_with_model else "", uploaded_by=c.user.id)
    d.id = doc_id
    s.add(d)
    _event(s, item, c, "document_added", title=d.title)
    if d.model_key:
        for other in _same_model(s, item):
            other.updated_at = now()
    audit.record(s, "document_added", actor=c.user, ip=client_ip(request), target_type="item", target_id=item.id,
                 title=d.title, size=size)
    s.flush()
    s.refresh(d)
    if ctype == "application/pdf":
        pdfwords.queue(d.id, root / rel)  # word positions and OCR, in the background
    return document_json(d, item.id)


@router.get("/documents/{doc_id}/text")
def document_text(doc_id: uuid.UUID, c: Viewer, s: DB):
    """The text of a PDF document, page by page, so it can be copied on the phone."""
    from ..report import pdf_text
    d = s.get(ItemDocument, doc_id)
    if d is None:
        raise not_found("That document")
    if d.content_type != "application/pdf":
        raise bad_request("Only PDFs have pages of text.")
    path = config.MEDIA_DIR / d.path
    if not path.is_file():
        raise ApiError(503, "storage_unavailable", "The file isn't reachable (is the NAS connected?).")
    pages = pdf_text(path)
    # Scanned pages have no text of their own; use what OCR read, when it's done
    if any(not p for p in pages):
        words = pdfwords.status(d.id, path)
        for n, page in enumerate(words["pages"][:len(pages)]):
            if not pages[n]:
                pages[n] = pdfwords.page_text(page)
    return {"pages": pages}


@router.get("/documents/{doc_id}/words")
def document_words(doc_id: uuid.UUID, c: Viewer, s: DB):
    """Where each word is on each page, for selecting text on the phone. Worked out in the background after an
    upload (with OCR for scanned pages); until then the status is "working"."""
    d = s.get(ItemDocument, doc_id)
    if d is None:
        raise not_found("That document")
    if d.content_type != "application/pdf":
        raise bad_request("Only PDFs have pages of text.")
    path = config.MEDIA_DIR / d.path
    if not path.is_file():
        raise ApiError(503, "storage_unavailable", "The file isn't reachable (is the NAS connected?).")
    return pdfwords.status(d.id, path)


@router.get("/documents/{doc_id}/file")
def document_file(doc_id: uuid.UUID, c: Viewer, s: DB):
    d = s.get(ItemDocument, doc_id)
    if d is None:
        raise not_found("That document")
    path = config.MEDIA_DIR / d.path
    if not path.is_file():
        raise ApiError(503, "storage_unavailable", "The file isn't reachable (is the NAS connected?).")
    # PDFs and photos can be shown; anything else is only ever downloaded. Nothing runs in a page.
    inline = d.content_type == "application/pdf" or d.content_type.startswith("image/")
    return FileResponse(path, media_type=d.content_type, headers={
        "Content-Disposition": content_disposition("inline" if inline else "attachment", d.filename),
        "Content-Security-Policy": "sandbox; default-src 'none'",
        "Cache-Control": "private, max-age=86400",
    })


@router.delete("/documents/{doc_id}")
def delete_document(doc_id: uuid.UUID, c: Editor, request: Request, s: DB):
    d = s.get(ItemDocument, doc_id)
    if d is None:
        raise not_found("That document")
    if d.uploaded_by != c.user.id and not c.has("inventory.delete"):
        raise ApiError(403, "forbidden", "You can only remove documents you added.")
    tombstone(s, "item_documents", d.id)
    item = _item(s, d.item_id)
    for touched in [item, *(_same_model(s, item) if d.model_key else [])]:
        touched.updated_at = now()
    audit.record(s, "document_deleted", actor=c.user, ip=client_ip(request), target_type="item", target_id=d.item_id,
                 title=d.title)
    s.delete(d)
    s.flush()
    (config.MEDIA_DIR / d.path).unlink(missing_ok=True)
    pdfwords.sidecar(config.MEDIA_DIR / d.path).unlink(missing_ok=True)
    return {"ok": True}
