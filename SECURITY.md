# Security

WireTrack holds customer sites, device configurations and who has access to them, so security
problems are taken seriously.

## Reporting a vulnerability

Please **don't open a public issue**. Use GitHub's private reporting instead:
**Security → Report a vulnerability** on this repository. You'll get an answer within a week.

## What WireTrack does

- **Default deny:** there is no self-registration. Only accounts an admin created, or single sign-on
  users an admin approved (or who are in a mapped group), can sign in.
- Passwords are hashed with Argon2id. Accounts lock after repeated failures, and sign-in attempts
  are rate limited.
- Two-step sign-in (TOTP + one-time recovery codes) can be required per role. It is always required
  for the global admin once password sign-in is limited to the admin.
- Tokens are random, only their SHA-256 is stored, access tokens live 15 minutes, and refresh tokens
  work once (reuse signs the device out). Admins can revoke any device and wipe its offline data.
- Single sign-on (OpenID Connect) uses PKCE end to end and verifies the ID token's signature,
  issuer, audience, expiry and nonce. Group-mapped access is checked again at token refresh.
- 2FA seeds and SSO secrets are encrypted at rest with a key kept outside the database.
- Permissions are enforced by the server on every request; the app is never trusted.
- Every sign-in and every change to users, roles, providers and sign-in rules is in the audit log.
- Passwords typed into the installer and `wiretrack-setup` are never put on a command line, in cloud-init or in a
  log; they're handed over through files only root can read, which are deleted after use.
- Server packages are pinned to exact versions and checksums (`server/requirements.txt`).
- The service runs as an unprivileged user under systemd sandboxing, and the database is only
  reachable through a local socket.

## Supported versions

Only the newest release gets security fixes. `wiretrack-update` installs it.
