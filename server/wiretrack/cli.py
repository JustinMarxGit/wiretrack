"""Console commands, used by wiretrack-setup and for break-glass recovery.

  python -m wiretrack.cli migrate                 create or upgrade the database tables
  python -m wiretrack.cli create-admin USERNAME [--email E]   password read from stdin or WIRETRACK_ADMIN_PASSWORD
  python -m wiretrack.cli reset-admin [--clear-2fa]           same password source
  python -m wiretrack.cli password-login on|off   turn password sign-in back on if SSO broke
  python -m wiretrack.cli status
"""

import argparse
import getpass
import os
import sys
from pathlib import Path

from . import bootstrap, config, db, settings


def migrate() -> None:
    from alembic import command
    from alembic.config import Config
    root = Path(__file__).resolve().parent.parent
    cfg = Config(str(root / "alembic.ini"))
    cfg.set_main_option("script_location", str(root / "alembic"))
    command.upgrade(cfg, "head")
    with db.session() as s:
        bootstrap.seed_roles(s)


def _password(confirm: bool = True) -> str:
    if os.environ.get("WIRETRACK_ADMIN_PASSWORD"):
        return os.environ["WIRETRACK_ADMIN_PASSWORD"]
    if not sys.stdin.isatty():
        return sys.stdin.readline().rstrip("\n")
    a = getpass.getpass("Password: ")
    if confirm and getpass.getpass("Repeat password: ") != a:
        sys.exit("The passwords don't match.")
    return a


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(prog="wiretrack")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("migrate")
    ca = sub.add_parser("create-admin")
    ca.add_argument("username")
    ca.add_argument("--email")
    ra = sub.add_parser("reset-admin")
    ra.add_argument("--clear-2fa", action="store_true")
    pl = sub.add_parser("password-login")
    pl.add_argument("state", choices=["on", "off"])
    sub.add_parser("status")
    args = p.parse_args(argv)

    try:
        if args.cmd == "migrate":
            migrate()
            print("Database is up to date.")
        elif args.cmd == "create-admin":
            with db.session() as s:
                u = bootstrap.create_global_admin(s, args.username, _password(), args.email)
            print(f"Created the global admin {u.username}.")
        elif args.cmd == "reset-admin":
            with db.session() as s:
                u = bootstrap.reset_admin(s, _password(), args.clear_2fa)
            print(f"Reset {u.username}: new password set, account unlocked, all devices signed out"
                  + (", two-step sign-in removed." if args.clear_2fa else "."))
        elif args.cmd == "password-login":
            with db.session() as s:
                settings.put(s, "sign_in", {"local_login": "enabled" if args.state == "on" else "admin_only",
                                            **({"admin_networks": []} if args.state == "on" else {})})
            print(f"Password sign-in is {'on for everyone' if args.state == 'on' else 'limited to the global admin'}.")
        elif args.cmd == "status":
            with db.session() as s:
                admin = bootstrap.global_admin(s)
                rule = settings.get(s, "sign_in")
            print(f"WireTrack {config.VERSION}")
            print(f"Global admin: {admin.username if admin else 'not created yet'}")
            print(f"Password sign-in: {rule['local_login']}")
    except bootstrap.SetupError as e:
        print(e, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
