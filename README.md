# WireTrack

Free, open-source tickets and inventory for installation electricians, built for the phone.

WireTrack runs on your own server (a Proxmox LXC or VM) and talks to an Android app that works
on site with or without signal. It is GPL-3.0 licensed and has no tracking, ads or cloud account.

> **Status: early development (v0.1).** The server, sign-in and user control are done. The Android
> app, tickets, inventory, checklists and time tracking are being built. See the [roadmap](#roadmap).

## What it will do

- **Tickets** numbered by day (`20261129-1`, `20261129-2`, …) with a title, short description,
  internal notes, photos and videos taken in the app or picked from the phone.
- **Work locations.** Walk onto a job site and the app filters tickets and inventory to that site
  automatically.
- **Time on site.** The app quietly notes how long you were at a site and offers it as a time
  entry when you log hours on a ticket.
- **One big inventory.** Any part or device, optional serial numbers, categories you add as you go,
  device configurations (files or text, with history), allocation to tickets, and a record of what was
  installed where. Filter by ticket number, site, category, status, serial and more.
- **Checklists with real logic**: and/or/not, if / else if / else, repeat per circuit or string.
  Templates attach to categories or single items, and can be created while you add an item.
- **Your look.** Each person picks their colours, fonts and layout.
- **User control.** A global admin, custom roles, two-step sign-in, single sign-on (NetBird,
  Authentik, Keycloak, Zitadel, Entra ID, Google, any OpenID Connect provider) and an audit log.
  Nobody gets in unless an admin allows it.
- **Works offline.** Everything is saved on the phone first and syncs when there's signal.
- **Get the app from F-Droid** (planned), IzzyOnDroid or GitHub releases.

## Install the server

On your Proxmox VE host, as root:

```bash
bash -c "$(curl -fsSL https://raw.githubusercontent.com/JustinMarxGit/wiretrack/main/ct/wiretrack.sh)"
```

It asks for:

1. **LXC or VM**, and in Advanced settings which drive the system disk and database go on.
2. **The global admin account.**
3. **Where photos and videos go:** a Samba/Windows share on your NAS, an NFS export, a folder, or
   the server's own disk.
4. **Where nightly backups go:** the same choices, or an S3-compatible bucket via `wiretrack-setup`.
5. **The public address** phones will use, through your reverse proxy (e.g. `https://wiretrack.example.com`).

Then it creates the server and installs everything unattended.

> **Why isn't the database on the NAS?** PostgreSQL (like every database) relies on file locking
> that network shares don't provide reliably, and a database on SMB/NFS gets corrupted. So the
> database lives on the server's own drive, and a backup goes to your NAS every night.

### Reverse proxy

Point your reverse proxy (Nginx Proxy Manager, Caddy, Traefik…) at `http://<server-ip>:8000` and
give it HTTPS. Tell WireTrack the proxy's IP in `wiretrack-setup` → *Public address*, so sign-in
throttling sees phones' real addresses.

### Console tools (inside the LXC/VM)

| Command | What it does |
| --- | --- |
| `wiretrack-setup` | Change storage, backups, the public address, the database; reset the admin |
| `wiretrack-update` | Update to the newest release (backs up first, rolls back if it fails) |
| `wiretrack-backup run` / `list` / `restore` | Back up now, see backups, put one back |
| `wiretrack password-login on` | Turn password sign-in back on if single sign-on breaks |
| `wiretrack reset-admin [--clear-2fa]` | New admin password (and remove 2FA after a lost phone) |

Unattended installs: every question can be preset with an environment variable. See the top of
[`ct/wiretrack.sh`](ct/wiretrack.sh) and [`install/wiretrack-setup`](install/wiretrack-setup).

## Install the app

The Android app is in early testing. Until it's on F-Droid:

1. Install [Obtainium](https://github.com/ImranR98/Obtainium) (free, open source) on your phone.
2. Add the app with the URL `https://github.com/JustinMarxGit/wiretrack` and turn on
   **Include prereleases**. Obtainium installs WireTrack and keeps it up to date.
3. Open WireTrack, enter your server's address and sign in.

Or download `WireTrack-*.apk` from [Releases](https://github.com/JustinMarxGit/wiretrack/releases) and open it.

## Single sign-on

Settings → Sign-in in the app (or the API) adds a provider. For each provider, the admin picks who
may come in:

- **Only accounts an admin created** (default): the account is linked by verified email or by the
  provider's user id.
- **Members of mapped groups**: e.g. `wiretrack-techs` → Technician. Losing the group ends access
  within minutes.
- **Anyone who asks**: they wait on "Waiting for approval" until an admin approves them with a role.

Guides: [NetBird](docs/sso-netbird.md).

## Development

```bash
cd server
python3.12 -m venv ../.venv && ../.venv/bin/pip install -r requirements-dev.txt
../.venv/bin/python -m pytest      # starts an embedded PostgreSQL by itself
../.venv/bin/ruff check .
```

The API is documented at `/api/docs` on a running server. `server/bench/api_bench.py` measures
throughput and latency.

## Roadmap

| Version | What |
| --- | --- |
| 0.1 | Server, installer, storage and backups, users, roles, 2FA, SSO, audit log |
| 0.2 | Tickets, work locations, notes, photos and videos; Android app (online) |
| 0.3 | Offline app with background sync |
| 0.4 | Inventory: allocation, installed-where, categories, configs, filters |
| 0.5 | Checklists with logic, created anywhere |
| 0.6 | Site detection, auto-filter, time on site, time entries |
| 0.7 | Per-person look: colours, fonts, layouts |
| 1.0 | F-Droid release |

## License

[GPL-3.0](LICENSE). Free for anyone to use, change and share; changes you distribute stay open.
