# WireTrack

Free, open-source tickets and inventory for installation electricians, on the phone and at the desk.

WireTrack runs on your own server (a Proxmox LXC or VM). On site there's an Android app that works
with or without signal; at a desk, open the server's address in a browser. It is GPL-3.0 licensed and has no tracking, ads or cloud account.

> **Status: in active development.** The server and the Android app work together today, and every
> release can update from the one before it. Before 1.0, expect things to keep moving. See the
> [roadmap](#roadmap) for what's next.

<p>
  <img src="docs/images/desktop.png" width="100%" alt="The ticket list on a desktop">
</p>
<p>
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/1_tickets.png" width="24%" alt="Ticket list">
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/2_ticket.png" width="24%" alt="A ticket">
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/3_inventory.png" width="24%" alt="Inventory">
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/5_time.png" width="24%" alt="Time">
</p>

## What it does

- **Tickets** numbered by day (`20261129-1`, `20261129-2`, …) with notes, photos and videos, priorities,
  your own statuses, and a PDF job report to send to the customer.
- **Teams.** Queues for tickets waiting on a team, rules that move tickets by themselves, and limits on
  who can set each status and what a ticket needs first.
- **Sites.** Arrive at a job site and the app shows that site's tickets first.
- **Inventory.** Any part or device, with optional serial numbers, categories you add as you go, saved
  configurations with their history, and a record of what was installed where.
- **Checklists with real logic**: and/or/not, if / else if / else, repeat per circuit or string.
- **Time.** A timer per ticket, and optional time on site: the app notices how long you were there and
  offers it as a time entry.
- **Plan.** To-dos, a calendar, reminders and recurring tickets.
- **Works offline.** What you can see is kept on the phone. Changes made without signal are sent when
  the connection is back.
- **Your look.** Each person picks their colours, fonts and text size, with a gloves mode for big buttons.
- **User control.** Custom roles, two-step sign-in, single sign-on (NetBird, Authentik, Keycloak,
  Zitadel, Entra ID, Google, any OpenID Connect provider) and an audit log. Nobody gets in unless an
  admin allows it.
- **On the desktop too.** The same tickets, plan, sites, inventory and time in a browser, with tables, filters,
  tickets in tabs and changes to many tickets at once. People, roles, sign-in, workflow and server updates are
  under Settings.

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

Until the app is on F-Droid:

1. Install [Obtainium](https://github.com/ImranR98/Obtainium) (free, open source) on your phone.
2. Add the app with the URL `https://github.com/JustinMarxGit/wiretrack`. Obtainium installs
   WireTrack and keeps it up to date.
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

`requirements.txt` pins every package to an exact version and checksum, and is made from `requirements.in`.
The command to refresh it (for security fixes in those packages) is at the top of `requirements.in`.

The Android app builds with JDK 17 and the Android SDK:

```bash
cd android
./gradlew assembleDebug testDebugUnitTest
```

How the app and the desktop page should look and work is in [docs/design.md](docs/design.md).

The API is documented at `/api/docs` on a server started with `WIRETRACK_API_DOCS=1` (off by default). `server/bench/api_bench.py` measures
throughput and latency.

## Roadmap

Done so far: the server and installer, tickets and sites, inventory, checklists, time and time on site,
personal looks, team queues and workflow rules, and full offline use. What changed in each version is on
the [releases page](https://github.com/JustinMarxGit/wiretrack/releases).

Next: **1.0**, with the app on F-Droid.

## License

[GPL-3.0](LICENSE). Free for anyone to use, change and share; changes you distribute stay open.

The [Atkinson Hyperlegible Next](https://github.com/googlefonts/atkinson-hyperlegible-next) font is under the
[SIL Open Font License](docs/licenses/atkinson-next-OFL.txt). The icons are Google's Material Icons, under the Apache License 2.0.
