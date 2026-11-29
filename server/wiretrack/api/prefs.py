"""Personal preferences (the look, saved filters, app choices) and the server-wide defaults they start from.

The app owns the shape of the look; the server only stores it, so new options never need a server update.
"""

import json

from fastapi import APIRouter
from pydantic import BaseModel, Field

from .. import settings
from ..auth import CurrentCaller, requires
from ..db import DB
from ..errors import bad_request
from ..models import Setting

router = APIRouter(prefix="/api")

MAX_PREFS = 64 * 1024


def _size_ok(value: dict) -> None:
    if len(json.dumps(value)) > MAX_PREFS:
        raise bad_request("That's too much to save (the limit is 64 KB).", "too_big")


@router.get("/me/prefs")
def get_prefs(c: CurrentCaller, s: DB):
    return {"prefs": c.user.prefs or {}, "default_look": settings.get(s, "look")}


class PrefsBody(BaseModel):
    prefs: dict


@router.put("/me/prefs")
def put_prefs(body: PrefsBody, c: CurrentCaller):
    _size_ok(body.prefs)
    c.user.prefs = body.prefs
    return {"prefs": c.user.prefs}


@router.get("/settings/look")
def get_default_look(c: requires("settings.manage"), s: DB):
    return settings.get(s, "look")


@router.put("/settings/look")
def put_default_look(body: dict, c: requires("settings.manage"), s: DB):
    _size_ok(body)
    row = s.get(Setting, "look")  # replaced whole, so options can be removed again
    if row:
        row.value = body
    else:
        s.add(Setting(key="look", value=body))
    return body


class TimeSettings(BaseModel):
    merge_gap_minutes: int = Field(ge=0, le=120)
    min_visit_minutes: int = Field(ge=0, le=120)


@router.get("/settings/time")
def get_time_settings(c: requires("time.track"), s: DB):
    return settings.get(s, "time")


@router.put("/settings/time")
def put_time_settings(body: TimeSettings, c: requires("settings.manage"), s: DB):
    return settings.put(s, "time", body.model_dump())
