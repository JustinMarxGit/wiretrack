"""Server-wide settings stored in the database, with defaults for anything never saved."""

import copy

from sqlalchemy.orm import Session

from .models import Setting

DEFAULTS: dict[str, dict] = {
    "sign_in": {
        # enabled: everyone with a password can sign in; admin_only: only the global admin
        # (break-glass, 2FA required), everyone else uses single sign-on
        "local_login": "enabled",
        # Where the global admin may sign in with a password when local_login is admin_only
        # (CIDR list, empty = anywhere)
        "admin_networks": [],
        # How often an SSO session asks the identity provider whether the person still has access
        "sso_recheck_minutes": 15,
    },
}


def get(s: Session, key: str) -> dict:
    value = copy.deepcopy(DEFAULTS.get(key, {}))
    row = s.get(Setting, key)
    if row:
        value.update(row.value)
    return value


def put(s: Session, key: str, value: dict) -> dict:
    merged = get(s, key)
    merged.update(value)
    row = s.get(Setting, key)
    if row:
        row.value = merged
    else:
        s.add(Setting(key=key, value=merged))
    return merged
