"""Every permission a role can hold, grouped for the role editor, plus the built-in roles.

The global admin holds all of them, always. Anything the server does checks one of these;
the app only uses them to hide buttons, it is never trusted to enforce them.
"""

PERMISSIONS: dict[str, dict[str, str]] = {
    "Tickets": {
        "tickets.view": "See tickets",
        "tickets.view_all": "See tickets assigned to other people (unassigned tickets are always visible)",
        "tickets.create": "Create tickets",
        "tickets.edit": "Edit tickets and add notes, photos and videos",
        "tickets.assign": "Assign tickets to people",
        "tickets.delete": "Delete tickets",
    },
    "Inventory": {
        "inventory.view": "See the inventory",
        "inventory.edit": "Add and edit items, allocate them to tickets",
        "inventory.delete": "Delete items",
        "inventory.configs": "See and edit device configurations",
        "inventory.passwords": "See and edit device passwords",
    },
    "Sites": {
        "sites.view": "See work locations",
        "sites.edit": "Add and edit work locations",
        "sites.delete": "Delete work locations",
    },
    "Lists": {
        "categories.edit": "Add and edit categories, units, stock places and tags",
        "templates.edit": "Create and edit checklist and ticket templates",
    },
    "Time": {
        "time.track": "Log own time",
        "time.view_all": "See everyone's time",
        "time.edit_all": "Edit everyone's time",
    },
    "Administration": {
        "users.manage": "Create, edit and disable users",
        "roles.manage": "Create and edit roles",
        "sso.manage": "Set up single sign-on providers and approve access requests",
        "audit.view": "See the audit log",
        "settings.manage": "Change server settings",
        "backups.manage": "Run and restore backups",
    },
}

ALL: frozenset[str] = frozenset(p for group in PERMISSIONS.values() for p in group)

# Permissions that let someone change who can do what; granting them is itself guarded
ADMIN_PERMISSIONS = frozenset({"users.manage", "roles.manage", "sso.manage", "settings.manage", "backups.manage"})

BUILTIN_ROLES = [
    {
        "name": "Admin",
        "description": "Everything, including users, roles and server settings.",
        "permissions": sorted(ALL),
        "require_2fa": True,
    },
    {
        "name": "Technician",
        "description": "Day-to-day work: tickets, inventory, sites, checklists and own time.",
        "permissions": sorted({
            "tickets.view", "tickets.view_all", "tickets.create", "tickets.edit", "tickets.assign",
            "inventory.view", "inventory.edit", "inventory.configs", "inventory.passwords",
            "sites.view", "sites.edit", "categories.edit", "templates.edit", "time.track",
        }),
        "require_2fa": False,
    },
    {
        "name": "Viewer",
        "description": "Read-only access to tickets, inventory and sites.",
        "permissions": sorted({"tickets.view", "tickets.view_all", "inventory.view", "sites.view"}),
        "require_2fa": False,
    },
]


def clean(perms) -> list[str]:
    """Drops unknown names so old or hand-made roles can't hold made-up permissions."""
    return sorted(set(perms) & ALL)
