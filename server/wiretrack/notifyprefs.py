"""What each person wants to be told about.

Every kind of inbox line can go to the phone and the inbox, the inbox only, or nowhere. Lines about tickets someone
follows (notes, status changes, absorbing) can be limited to tickets assigned to them. Following itself can be
switched off per reason, so a ticket doesn't keep talking to someone who only wrote one note on it. Quiet hours and
pausing are kept here too, so they're the same on every phone, but only the phone acts on them.
"""

KINDS = [
    # key, label, what it is, default level, about followed tickets (can be limited to "mine")
    ("sent", "Sent to me", "Someone sends you a ticket, with their message", "phone", False),
    ("assigned", "Assigned to me", "A ticket is assigned to you", "phone", False),
    ("mention", "@mentions", "Someone writes @you in a note", "phone", False),
    ("note", "New notes", "A note is added to a ticket you follow", "phone", True),
    ("status", "Status changes", "A ticket you follow changes status", "phone", True),
    ("absorbed", "Absorbed tickets", "A ticket you follow is absorbed into another one", "phone", True),
    ("due_today", "Due today", "Your tickets due today, in the morning", "phone", False),
    ("overdue", "Overdue", "Your tickets past their due day, each morning", "phone", False),
    ("queue", "In my queues", "A ticket lands in a queue you're in (e.g. Accounts, to invoice)", "phone", False),
    ("recurring", "Recurring tickets", "A recurring ticket is made for you", "phone", False),
]
LEVELS = ("phone", "inbox", "off")
SCOPES = ("following", "mine")

FOLLOW = [
    # key, label, default
    ("created", "Tickets I create", True),
    ("assigned", "Tickets sent or assigned to me", True),
    ("noted", "Tickets I write a note on", True),
    ("mentioned", "Tickets I'm @mentioned on", True),
    ("sending", "Tickets I send to someone", True),
]

QUIET_DEFAULT = {"on": False, "start": "19:00", "end": "07:00", "days": [1, 2, 3, 4, 5, 6, 7], "mode": "silent"}


def effective(raw: dict | None) -> dict:
    """The saved choices with the defaults filled in for anything not chosen yet (or added since)."""
    raw = raw or {}
    kinds_in = raw.get("kinds") or {}
    kinds = {}
    for key, _label, _about, level, _follower in KINDS:
        k = kinds_in.get(key) or {}
        kinds[key] = {"level": k.get("level") if k.get("level") in LEVELS else level,
                      "scope": k.get("scope") if k.get("scope") in SCOPES else "following"}
    follow_in = raw.get("follow") or {}
    follow = {key: bool(follow_in.get(key, default)) for key, _label, default in FOLLOW}
    quiet = {**QUIET_DEFAULT, **(raw.get("quiet") or {})}
    return {"kinds": kinds, "follow": follow, "quiet": quiet, "paused_until": raw.get("paused_until")}


def catalog() -> dict:
    """The choices, with words for the app to show."""
    return {
        "kinds": [{"key": k, "label": label, "about": about, "follower": follower}
                  for k, label, about, _level, follower in KINDS],
        "follow": [{"key": k, "label": label} for k, label, _default in FOLLOW],
    }
