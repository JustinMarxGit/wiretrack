# Single sign-on with NetBird

Self-hosted NetBird signs people in through an OpenID Connect identity provider: the Zitadel
instance its quickstart sets up, or the identity provider built into newer NetBird releases.
WireTrack can use the same one, so your team signs in to WireTrack with their NetBird account.

## 1. Find the issuer

On the NetBird server, look for the address NetBird itself uses:

- `setup.env`: `NETBIRD_AUTH_AUTHORITY=https://netbird.example.com`
- or `management.json`: `HttpConfig.AuthIssuer`

That address is the **issuer**. Check it in a browser: `<issuer>/.well-known/openid-configuration`
should show a page of JSON.

## 2. Add WireTrack as an application in the identity provider

In NetBird's Zitadel console (or the identity provider you use with NetBird):

1. Open the project NetBird uses (or make a new one called *WireTrack*), then **New application**.
2. Type **Web**, authentication method **Code** (with PKCE; a client secret is fine too).
3. **Redirect URI:** `https://<your-wiretrack-address>/api/auth/oidc/callback`
   (WireTrack shows the exact value when you add the provider).
4. Save, and copy the **Client ID** (and **Client Secret** if one was made).
5. To let people in by group, create roles in the project (e.g. `wiretrack-techs`,
   `wiretrack-admins`), give them to users, and turn on **Assert Roles on Authentication** in the
   project settings. WireTrack reads Zitadel's roles claim on its own.
6. Turn on **Refresh Token** for the application, so WireTrack can check every few minutes that the
   person still has access.

### NetBird's built-in identity provider

Newer NetBird releases can sign people in without Zitadel, using an identity provider built into
NetBird (based on Dex). WireTrack works with it too:

1. Add an OAuth client for WireTrack in NetBird's identity provider settings, with the redirect URI
   above. It can be a **public** client (PKCE, no secret).
2. In WireTrack, add **groups** to the scopes if you want to let people in by group (that provider
   only sends groups when asked).
3. That provider may not say whether an email is verified. Without that, WireTrack won't link an
   existing account by email. If people can't change their own email address there, tick
   **Trust email addresses from this provider** in WireTrack. Otherwise link accounts by hand
   (**Users → the person → Link sign-in**) or use access requests.

## 3. Add the provider in WireTrack

As an admin: **Settings → Sign-in → Add provider → NetBird**

- **Issuer:** from step 1. Press **Test connection**.
- **Client ID / Secret:** from step 2.
- **Who can sign in:**
  - *Only accounts an admin created*: create the person in WireTrack with the same (verified)
    email as in NetBird. They are linked the first time they sign in.
  - *Members of mapped groups*: map `wiretrack-techs` → Technician, `wiretrack-admins` → Admin, …
  - *Anyone who asks*: approve them under **Settings → Access requests**.

The app now shows **Sign in with NetBird**.

## 4. (Optional) Single sign-on only

Once SSO works: **Settings → Sign-in → Password sign-in → Only the global admin**. Everyone else
then signs in through NetBird. The global admin keeps a password with two-step sign-in as a way in
if NetBird is ever down. You can limit that to your home network.

If you get locked out anyway, on the WireTrack server console run:

```bash
wiretrack password-login on
```

## Troubleshooting

- **"Single sign-on only works from https://…"** in the web admin: open the admin page at the
  public address (`WIRETRACK_BASE_URL`). If you also use it at another address, such as a NetBird
  peer address, add it to `/etc/wiretrack/wiretrack.env`, then restart WireTrack:

  ```
  WIRETRACK_EXTRA_ORIGINS=https://wiretrack.netbird.example
  ```

  The phone app isn't affected by this; it always works.
- **"There's no WireTrack account for this sign-in"**: the person isn't linked yet. Check their email
  matches, see the email note under *NetBird's built-in identity provider* above, or link them by hand.
- **"Your account isn't in a group that's allowed"**: with Zitadel, check **Assert Roles on
  Authentication**. With the built-in provider, check the **groups** scope. The group names must
  match the ones mapped in WireTrack exactly.
- **Test connection fails:** the issuer must match exactly what
  `<issuer>/.well-known/openid-configuration` reports (WireTrack doesn't follow redirects), and it
  must be `https://`.
