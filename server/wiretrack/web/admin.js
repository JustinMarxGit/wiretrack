/* WireTrack web admin. Plain JavaScript, no build step, talks to the same JSON API as the app.
 *
 * Tokens live in sessionStorage, so closing the tab signs this browser out of the page (the
 * server-side session ends after its refresh token expires, or straight away with "Sign out").
 * Nothing here is trusted to enforce permissions: the server checks every request, the page
 * only hides what the signed-in person can't use.
 */
(() => {
  "use strict";

  // Small helpers ---------------------------------------------------------------------------

  const $app = document.getElementById("app");
  const $toast = document.getElementById("toast");

  /** Builds an element. Never sets HTML from strings, so nothing a user typed can become markup. */
  function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v === null || v === undefined || v === false) continue;
      if (k === "class") el.className = v;
      else if (k === "text") el.textContent = v;
      else if (k.startsWith("on") && typeof v === "function") el.addEventListener(k.slice(2).toLowerCase(), v);
      else if (["value", "checked", "disabled", "selected", "required", "readOnly"].includes(k)) el[k] = v;
      else el.setAttribute(k, v === true ? "" : v);
    }
    append(el, children);
    return el;
  }

  function append(el, children) {
    for (const c of children.flat(Infinity)) {
      if (c === null || c === undefined || c === false) continue;
      el.append(c instanceof Node ? c : document.createTextNode(String(c)));
    }
    return el;
  }

  function clear(el, ...children) {
    el.replaceChildren();
    return append(el, children);
  }

  const store = {
    get(k) { try { return sessionStorage.getItem(k); } catch { return null; } },
    set(k, v) { try { sessionStorage.setItem(k, v); } catch { /* private mode: lasts until reload */ } },
    del(k) { try { sessionStorage.removeItem(k); } catch { /* nothing stored */ } },
  };

  let toastTimer = 0;
  function toast(message, error = false) {
    $toast.textContent = message;
    $toast.className = error ? "toast error" : "toast";
    $toast.hidden = false;
    // Open dialogs cover everything else on the page; shown again as a popover, the message goes on top of them
    if ($toast.showPopover) {
      if ($toast.matches(":popover-open")) $toast.hidePopover();
      $toast.showPopover();
    }
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      if ($toast.hidePopover && $toast.matches(":popover-open")) $toast.hidePopover();
      $toast.hidden = true;
    }, error ? 6000 : 3500);
  }

  function fmtDate(value) {
    if (!value) return "Never";
    const d = new Date(value);
    if (Number.isNaN(d.getTime())) return String(value);
    return d.toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" });
  }

  function fmtBytes(n) {
    if (n === null || n === undefined) return "Unknown";
    const units = ["B", "KB", "MB", "GB", "TB"];
    let i = 0;
    while (n >= 1024 && i < units.length - 1) { n /= 1024; i++; }
    return `${n.toFixed(i && n < 10 ? 1 : 0)} ${units[i]}`;
  }

  function initials(name) {
    const parts = String(name || "?").trim().split(/[\s._-]+/).filter(Boolean);
    return ((parts[0] || "?")[0] + (parts.length > 1 ? parts[parts.length - 1][0] : "")).toUpperCase();
  }

  const humanize = (s) => String(s || "").replace(/[_.]/g, " ").replace(/^\w/, (c) => c.toUpperCase());

  async function copy(text) {
    try {
      await navigator.clipboard.writeText(text);
      toast("Copied.");
    } catch {
      toast("Couldn't copy. Select the text and copy it by hand.", true);
    }
  }

  function deviceName() {
    const ua = navigator.userAgent;
    const browser = /Firefox\//.test(ua) ? "Firefox" : /Edg\//.test(ua) ? "Edge" : /Chrome\//.test(ua) ? "Chrome"
      : /Safari\//.test(ua) ? "Safari" : "Browser";
    const os = /Android/.test(ua) ? "Android" : /iPhone|iPad|iPod/.test(ua) ? "iOS" : /Windows/.test(ua) ? "Windows"
      : /Mac OS X/.test(ua) ? "macOS" : /Linux/.test(ua) ? "Linux" : "";
    return `Web admin: ${browser}${os ? ` on ${os}` : ""}`;
  }

  // The API ----------------------------------------------------------------------------------

  class ApiError extends Error {
    constructor(status, code, message, data) {
      super(message);
      Object.assign(this, { status, code, data, handled: false });
    }
  }

  const tokens = {
    get access() { return store.get("wt.access"); },
    get refresh() { return store.get("wt.refresh"); },
    save(t) {
      store.set("wt.access", t.access_token);
      store.set("wt.refresh", t.refresh_token);
    },
    clear() { store.del("wt.access"); store.del("wt.refresh"); },
  };

  let refreshing = null;

  function refreshTokens() {
    // Several requests can expire at once; they all wait for the same refresh
    refreshing = refreshing || (async () => {
      try {
        const t = await api("POST", "/api/auth/refresh", { refresh_token: tokens.refresh }, { auth: false });
        tokens.save(t);
      } catch (e) {
        if (e.status === 401) signedOut(e.message);
        e.handled = e.status === 401;
        throw e;
      } finally {
        refreshing = null;
      }
    })();
    return refreshing;
  }

  async function api(method, path, body, { auth = true, retry = true } = {}) {
    const headers = { Accept: "application/json" };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (auth && tokens.access) headers.Authorization = `Bearer ${tokens.access}`;
    let res;
    try {
      res = await fetch(path, {
        method, headers, body: body === undefined ? undefined : JSON.stringify(body),
        credentials: "omit", cache: "no-store",
      });
    } catch {
      throw new ApiError(0, "offline", "Can't reach the server. Check your connection and try again.");
    }
    let data = null;
    try { data = await res.json(); } catch { /* not JSON */ }
    if (res.ok) return data;
    const code = (data && data.error) || "http_error";
    const message = (data && data.message) || `Something went wrong (error ${res.status}).`;
    if (auth && retry && res.status === 401 && code === "token_expired" && tokens.refresh) {
      await refreshTokens();
      return api(method, path, body, { auth, retry: false });
    }
    const err = new ApiError(res.status, code, message, data);
    if (auth && res.status === 401) {
      signedOut(message);
      err.handled = true;
    } else if (res.status === 403 && code === "restricted") {
      err.handled = true;
      loadMe();
    }
    throw err;
  }

  /** Shows an API error in place (or as a toast), unless the page already moved on because of it. */
  function showError(err, el) {
    if (err && err.handled) return;
    const message = (err && err.message) || "Something went wrong.";
    if (el) {
      el.textContent = message;
      el.hidden = false;
    } else {
      toast(message, true);
    }
    if (!(err instanceof ApiError)) console.error(err);
  }

  // Signing in -------------------------------------------------------------------------------

  let me = null;
  let perms = new Set();

  function signedOut(message) {
    tokens.clear();
    me = null;
    perms = new Set();
    closeDialogs();
    stopPage();
    renderLogin(message);
  }

  async function signOut() {
    try { await api("POST", "/api/auth/logout", undefined, { retry: false }); } catch { /* signed out anyway */ }
    signedOut("You're signed out.");
  }

  function centerCard(...children) {
    clear($app, h("div", { class: "center-card" },
      h("div", { class: "brand" }, h("img", { src: "/admin/assets/icon.svg", alt: "" }), h("span", { text: "WireTrack" })),
      children));
  }

  function formError() {
    return h("p", { class: "form-error", role: "alert", hidden: true });
  }

  /** Runs a form's action with its buttons disabled, showing any error above the buttons. */
  function onSubmit(form, errEl, action) {
    form.addEventListener("submit", async (ev) => {
      ev.preventDefault();
      // Only the ones that were usable, so a button that was greyed out for a reason stays that way
      const buttons = [...form.querySelectorAll("button")].filter((b) => !b.disabled);
      buttons.forEach((b) => { b.disabled = true; });
      errEl.hidden = true;
      try {
        await action();
      } catch (e) {
        showError(e, errEl);
      } finally {
        buttons.forEach((b) => { b.disabled = false; });
      }
    });
    return form;
  }

  function field(label, input, hint) {
    return h("label", { class: "field" }, h("span", { text: label }), input,
      hint ? h("span", { class: "hint", text: hint }) : null);
  }

  function check(label, input, hint) {
    return h("label", { class: input.disabled ? "check disabled" : "check" }, input,
      h("span", {}, label, hint ? h("span", { class: "hint", text: hint }) : null));
  }

  function selectEl(options, value, attrs = {}) {
    return h("select", attrs, options.map(([v, label]) => h("option", { value: v, selected: v === value, text: label })));
  }

  async function renderLogin(message) {
    stopPage();
    let options = { password: true, password_admin_only: false, providers: [] };
    let status = { setup_complete: true };
    try {
      [options, status] = await Promise.all([api("GET", "/api/auth/options", undefined, { auth: false }),
        api("GET", "/api/status", undefined, { auth: false })]);
    } catch (e) {
      message = message || e.message;
    }

    const err = formError();
    const username = h("input", { type: "text", name: "username", autocomplete: "username", autocapitalize: "none",
      spellcheck: "false", required: true });
    const password = h("input", { type: "password", name: "password", autocomplete: "current-password",
      required: true });
    const form = onSubmit(h("form", {},
      field("Username or email", username),
      field("Password", password),
      err,
      h("button", { class: "btn primary block", type: "submit", text: "Sign in" })), err, async () => {
      const res = await api("POST", "/api/auth/login", { username: username.value, password: password.value,
        device_name: deviceName(), platform: "web" }, { auth: false });
      if (res.mfa_required) renderMfa(res.challenge);
      else await signedIn(res);
    });

    const canPkce = !!(window.crypto && crypto.subtle);
    const sso = options.providers.length ? h("div", { class: "sso" },
      options.providers.map((p) => h("button", {
        class: "btn block", type: "button", disabled: !canPkce, text: `Sign in with ${p.name}`,
        onclick: () => startSso(p.id).catch((e) => showError(e, err)),
      })),
      canPkce ? null : h("p", { class: "muted small",
        text: "Single sign-on needs the server's https address. Open this page through it to use it." }),
    ) : null;

    const passwordShown = options.password || !options.providers.length;
    const reveal = !passwordShown && options.password_admin_only ? h("p", { class: "small" },
      h("a", { href: "#", text: "Sign in with the admin password", onclick: (ev) => {
        ev.preventDefault();
        form.hidden = false;
        reveal.hidden = true;
        username.focus();
      } })) : null;
    form.hidden = !passwordShown;

    centerCard(
      h("h1", { text: "Sign in to the admin" }),
      h("p", { class: "muted", text: "Manage people, roles, sign-in and the server." }),
      status.setup_complete ? null : h("div", { class: "notice",
        text: "Setup isn't finished. Run wiretrack-setup on the server to create the admin account." }),
      message ? h("div", { class: "notice", role: "alert", text: message }) : null,
      h("div", { class: "card" }, form,
        sso && passwordShown ? h("p", { class: "muted small center-text", text: "or" }) : null,
        sso, reveal),
    );
    if (passwordShown) username.focus();
  }

  function renderMfa(challenge) {
    const err = formError();
    let recovery = false;
    const code = h("input", { type: "text", inputmode: "numeric", autocomplete: "one-time-code", required: true,
      maxlength: "20", spellcheck: "false" });
    const label = h("span", { text: "Code from your authenticator app" });
    const toggle = h("button", { type: "button", class: "btn text", text: "Use a recovery code instead",
      onclick: () => {
        recovery = !recovery;
        label.textContent = recovery ? "Recovery code" : "Code from your authenticator app";
        toggle.textContent = recovery ? "Use my authenticator app" : "Use a recovery code instead";
        code.inputMode = recovery ? "text" : "numeric";
        code.value = "";
        code.focus();
      } });
    const form = onSubmit(h("form", {},
      h("label", { class: "field" }, label, code),
      err,
      h("button", { class: "btn primary block", type: "submit", text: "Continue" }),
      h("div", { class: "actions" }, toggle,
        h("button", { type: "button", class: "btn text", text: "Start again", onclick: () => renderLogin() }))),
    err, async () => {
      const body = recovery ? { challenge, recovery_code: code.value } : { challenge, code: code.value };
      try {
        await signedIn(await api("POST", "/api/auth/login/mfa", body, { auth: false }));
      } catch (e) {
        if (e.code === "challenge_expired") return renderLogin(e.message);
        throw e;
      }
    });
    centerCard(h("h1", { text: "Two-step sign-in" }),
      h("p", { class: "muted", text: "Enter the 6-digit code your authenticator app shows for WireTrack." }),
      h("div", { class: "card" }, form));
    code.focus();
  }

  function b64url(bytes) {
    return btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, "-").replace(/\//g, "_")
      .replace(/=+$/, "");
  }

  async function startSso(providerId) {
    const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
    const challenge = b64url(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier)));
    const state = b64url(crypto.getRandomValues(new Uint8Array(16)));
    store.set("wt.sso_verifier", verifier);
    store.set("wt.sso_state", state);
    const q = new URLSearchParams({ redirect_uri: `${location.origin}/auth/callback`, code_challenge: challenge,
      code_challenge_method: "S256", state, device_name: deviceName(), platform: "web" });
    location.assign(`/api/auth/oidc/${encodeURIComponent(providerId)}/start?${q}`);
  }

  /** Back from single sign-on at /auth/callback: swap the one-time code for tokens. */
  async function finishSso() {
    const q = new URLSearchParams(location.search);
    const verifier = store.get("wt.sso_verifier");
    const state = store.get("wt.sso_state");
    store.del("wt.sso_verifier");
    store.del("wt.sso_state");
    history.replaceState(null, "", "/admin");
    if (q.get("error")) return renderLogin(q.get("error_description") || "Single sign-on didn't work. Try again.");
    if (!q.get("code") || !verifier || q.get("state") !== state) {
      return renderLogin("That sign-in couldn't be finished. Start again from this page.");
    }
    try {
      await signedIn(await api("POST", "/api/auth/oidc/exchange", { code: q.get("code"), code_verifier: verifier },
        { auth: false }));
    } catch (e) {
      renderLogin(e.message);
    }
  }

  async function signedIn(t) {
    tokens.save(t);
    await loadMe();
  }

  async function loadMe() {
    try {
      me = await api("GET", "/api/me");
    } catch (e) {
      if (!e.handled) renderLogin(e.message);
      return;
    }
    perms = new Set(me.permissions);
    if (me.restrictions.length) renderRestrictions();
    else renderShell();
  }

  // First password change and two-step setup -------------------------------------------------

  function renderRestrictions() {
    stopPage();
    const next = me.restrictions[0];
    const done = (restrictions) => {
      me.restrictions = restrictions;
      if (restrictions.length) renderRestrictions();
      else loadMe();
    };
    const signOutBtn = h("button", { class: "btn text", type: "button", text: "Sign out", onclick: signOut });
    if (next === "password_change") {
      centerCard(h("h1", { text: "Pick a new password" }),
        h("p", { class: "muted", text: "Your password was set by an admin. Choose your own before you carry on." }),
        h("div", { class: "card" }, passwordForm(true, (res) => done(res.restrictions))),
        h("div", { class: "actions" }, signOutBtn));
    } else if (next === "mfa_setup") {
      const box = h("div", { class: "card" });
      centerCard(h("h1", { text: "Turn on two-step sign-in" }),
        h("p", { class: "muted", text: "Your role needs a code from an authenticator app each time you sign in." }),
        box, h("div", { class: "actions" }, signOutBtn));
      totpSetup(box, (res) => done(res.restrictions));
    } else {
      centerCard(h("div", { class: "notice error", text: `This account first needs: ${next}. Use the app.` }),
        h("div", { class: "actions" }, signOutBtn));
    }
  }

  function passwordForm(forced, onDone) {
    const err = formError();
    const current = h("input", { type: "password", autocomplete: "current-password", required: true });
    const pw = h("input", { type: "password", autocomplete: "new-password", required: true, minlength: "10" });
    const again = h("input", { type: "password", autocomplete: "new-password", required: true });
    const needsCurrent = !me || me.has_password;
    const form = onSubmit(h("form", {},
      needsCurrent ? field("Current password", current, forced ? "The one an admin gave you." : null) : null,
      field("New password", pw, "At least 10 characters. A few words together work well."),
      field("New password again", again),
      err,
      h("button", { class: "btn primary block", type: "submit", text: "Save password" })), err, async () => {
      if (pw.value !== again.value) throw new Error("The two new passwords don't match.");
      const res = await api("POST", "/api/me/password", { current: current.value, new: pw.value });
      form.reset();
      onDone(res);
    });
    return form;
  }

  /** Two-step setup: shows the key, asks for a first code, then shows the recovery codes once. */
  async function totpSetup(box, onDone) {
    clear(box, h("p", { class: "muted", text: "Getting a key…" }));
    let setup;
    try {
      setup = await api("POST", "/api/me/2fa/setup");
    } catch (e) {
      clear(box, h("div", { class: "notice error", text: e.message }));
      return;
    }
    const err = formError();
    const code = h("input", { type: "text", inputmode: "numeric", autocomplete: "one-time-code", required: true,
      maxlength: "8" });
    const grouped = setup.secret.replace(/(.{4})/g, "$1 ").trim();
    const form = onSubmit(h("form", {},
      h("p", {}, "1. In your authenticator app, add an account with this key ",
        h("span", { class: "muted", text: "(or open the link on this phone)" }), ":"),
      h("div", { class: "secret" }, h("span", { text: grouped }),
        h("button", { class: "btn small", type: "button", text: "Copy", onclick: () => copy(setup.secret) })),
      h("p", {}, h("a", { href: setup.uri, text: "Open in authenticator app" })),
      h("p", { text: "2. Type the 6-digit code it shows:" }),
      field("Code", code),
      err,
      h("button", { class: "btn primary block", type: "submit", text: "Turn on" })), err, async () => {
      const res = await api("POST", "/api/me/2fa/enable", { code: code.value });
      clear(box,
        h("h2", { text: "Save your recovery codes" }),
        h("p", { class: "muted", text: "Each code signs you in once if you lose your phone. They won't be shown again." }),
        h("ol", { class: "codes" }, res.recovery_codes.map((c) => h("li", { text: c }))),
        h("div", { class: "actions" },
          h("button", { class: "btn", type: "button", text: "Copy codes",
            onclick: () => copy(res.recovery_codes.join("\n")) }),
          h("button", { class: "btn primary", type: "button", text: "I've saved them", onclick: () => onDone(res) })));
    });
    clear(box, form);
  }

  // The signed-in shell ----------------------------------------------------------------------

  const PAGES = [
    { id: "people", label: "People", show: () => perms.has("users.manage"), render: pagePeople },
    { id: "roles", label: "Roles", show: () => perms.has("users.manage") || perms.has("roles.manage"),
      render: pageRoles },
    { id: "sign-in", label: "Sign-in", show: () => perms.has("sso.manage") || perms.has("settings.manage"),
      render: pageSignIn },
    { id: "audit", label: "Audit log", show: () => perms.has("audit.view"), render: pageAudit },
    { id: "workflow", label: "Workflow", show: () => perms.has("settings.manage"), render: pageWorkflow },
    { id: "server", label: "Server", show: () => perms.has("settings.manage"), render: pageServer },
    { id: "account", label: "My account", show: () => true, render: pageAccount },
  ];

  let $main = null;
  let $nav = null;
  let pageTimers = [];
  let pageGen = 0;

  function stopPage() {
    pageTimers.forEach(clearTimeout);
    pageTimers = [];
    pageGen++;
  }

  /** setTimeout that stops when the person leaves the page. */
  function later(fn, ms) {
    const gen = pageGen;
    pageTimers.push(setTimeout(() => { if (gen === pageGen) fn(); }, ms));
  }

  function closeDialogs() {
    document.querySelectorAll("dialog").forEach((d) => d.close());
  }

  function renderShell() {
    $nav = h("nav", { class: "tabs", "aria-label": "Sections" });
    $main = h("main", { id: "main" });
    clear($app,
      h("header", { class: "topbar" },
        h("div", { class: "topbar-row" },
          h("div", { class: "brand" }, h("img", { src: "/admin/assets/icon.svg", alt: "" }),
            h("span", { text: "WireTrack admin" })),
          h("span", { class: "muted small hide-narrow", text: me.display_name || me.username }),
          h("button", { class: "btn small", type: "button", text: "Sign out", onclick: signOut })),
        $nav),
      $main);
    route();
  }

  function route() {
    if (!me || !$main) return;
    const visible = PAGES.filter((p) => p.show());
    const wanted = location.hash.replace(/^#/, "");
    const page = visible.find((p) => p.id === wanted) || visible[0];
    clear($nav, visible.map((p) => h("a", { href: `#${p.id}`, text: p.label,
      "aria-current": p === page ? "page" : null })));
    const current = $nav.querySelector("[aria-current]");
    $nav.scrollLeft = current.offsetLeft - ($nav.clientWidth - current.offsetWidth) / 2;
    stopPage();
    closeDialogs();
    // Each visit draws into its own box, so a slow page can't land on top of the one opened after it
    const box = h("div", {}, h("p", { class: "loading", text: "Loading…" }));
    clear($main, box);
    const gen = pageGen;
    page.render(box).catch((e) => {
      if (gen !== pageGen) return;
      clear(box, h("div", { class: "notice error", text: e.message }));
      showError(e, null);
    });
  }
  window.addEventListener("hashchange", route);

  /** Re-renders the current page (after a change) without losing the place in the menu. */
  function reload() { route(); }

  function pageHead(title, ...actions) {
    return h("div", { class: "page-head" }, h("h1", { text: title }), actions);
  }

  function openDialog(title, ...body) {
    const content = h("div", { class: "dialog-body" }, body);
    const dlg = h("dialog", { "aria-label": title },
      h("div", { class: "dialog-head" }, h("h2", { text: title }),
        h("button", { class: "icon-btn", type: "button", "aria-label": "Close", text: "×",
          onclick: () => dlg.close() })),
      content);
    dlg.addEventListener("close", () => dlg.remove());
    document.body.append(dlg);
    dlg.showModal();
    return { dlg, body: content, close: () => dlg.close() };
  }

  function confirmAsk(title, text, okLabel, { danger = false, extra = null } = {}) {
    return new Promise((resolve) => {
      let answer = false;
      const d = openDialog(title, h("p", { text }), extra,
        h("div", { class: "actions end" },
          h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
          h("button", { class: danger ? "btn danger" : "btn primary", type: "button", text: okLabel,
            onclick: () => { answer = true; d.close(); } })));
      d.dlg.addEventListener("close", () => resolve(answer));
    });
  }

  function showSecret(title, text, secret) {
    openDialog(title, h("p", { text }),
      h("div", { class: "secret" }, h("span", { text: secret }),
        h("button", { class: "btn small", type: "button", text: "Copy", onclick: () => copy(secret) })),
      h("p", { class: "muted small", text: "It won't be shown again." }));
  }

  /** Runs an action from a button, with the button disabled meanwhile. */
  async function act(btn, fn) {
    btn.disabled = true;
    try {
      await fn();
    } catch (e) {
      showError(e);
    } finally {
      btn.disabled = false;
    }
  }

  // People -------------------------------------------------------------------------------------

  async function pagePeople(main) {
    const [users, roles, providers] = await Promise.all([
      api("GET", "/api/users"),
      api("GET", "/api/roles"),
      perms.has("sso.manage") ? api("GET", "/api/sso/providers") : Promise.resolve([]),
    ]);
    const search = h("input", { type: "search", placeholder: "Search by name, username or email",
      "aria-label": "Search people" });
    const list = h("ul", { class: "list" });
    const draw = () => {
      const q = search.value.trim().toLowerCase();
      const shown = users.filter((u) => !q || [u.username, u.display_name, u.email || ""].some((s) =>
        s.toLowerCase().includes(q)));
      clear(list, shown.length ? shown.map((u) => h("li", {}, h("button", {
        class: "row", type: "button", onclick: () => userDialog(u.id, roles, providers),
      }, h("span", { class: "avatar", text: initials(u.display_name || u.username) }),
      h("span", { class: "grow" },
        h("span", { class: "title", text: u.display_name || u.username }),
        h("span", { class: "sub", text: [`@${u.username}`, u.role.name, u.email].filter(Boolean).join(" · ") }),
        userBadges(u)),
      h("span", { class: "chev", "aria-hidden": "true", text: "›" })))) : h("li", { class: "empty",
        text: q ? "Nobody matches that search." : "No people yet." }));
    };
    search.addEventListener("input", draw);
    draw();
    clear(main,
      pageHead("People", h("button", { class: "btn primary", type: "button", text: "Add person",
        onclick: () => newUserDialog(roles) })),
      h("div", { class: "field" }, search),
      list);
  }

  function userBadges(u) {
    return h("span", { class: "badges" },
      u.is_global_admin ? h("span", { class: "badge accent", text: "Global admin" }) : null,
      u.disabled ? h("span", { class: "badge bad", text: "Disabled" }) : null,
      u.locked ? h("span", { class: "badge bad", text: "Locked" }) : null,
      u.must_change_password ? h("span", { class: "badge warn", text: "Must change password" }) : null,
      u.totp_enabled ? h("span", { class: "badge ok", text: "Two-step on" }) : null,
      !u.has_password ? h("span", { class: "badge", text: "Single sign-on only" }) : null,
      u.managed_by_sso ? h("span", { class: "badge", text: "Role from SSO groups" }) : null);
  }

  function roleOptions(roles) {
    return roles.map((r) => [r.id, r.name]);
  }

  function newUserDialog(roles) {
    const err = formError();
    const username = h("input", { type: "text", required: true, autocapitalize: "none", spellcheck: "false",
      maxlength: "32" });
    const name = h("input", { type: "text", maxlength: "100" });
    const email = h("input", { type: "email", maxlength: "254" });
    const tech = roles.find((r) => r.name === "Technician") || roles[0];
    const role = selectEl(roleOptions(roles), tech && tech.id);
    const ssoOnly = h("input", { type: "checkbox" });
    const password = h("input", { type: "password", autocomplete: "new-password", maxlength: "256" });
    const pwField = field("Password", password,
      "Leave blank to make up a temporary one. They pick their own the first time they sign in.");
    ssoOnly.addEventListener("change", () => { pwField.hidden = ssoOnly.checked; });
    const d = openDialog("Add person", onSubmit(h("form", {},
      field("Username", username, "3-32 lowercase letters, digits, dots, dashes or underscores."),
      field("Name", name),
      field("Email", email, "Optional. Needed to match single sign-on accounts by email."),
      field("Role", role),
      check("Single sign-on only", ssoOnly, "No password; they sign in through your identity provider."),
      pwField,
      err,
      h("div", { class: "actions end" },
        h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
        h("button", { class: "btn primary", type: "submit", text: "Add" }))), err, async () => {
      const u = await api("POST", "/api/users", { username: username.value, display_name: name.value,
        email: email.value || null, role_id: role.value, password: ssoOnly.checked ? "" : password.value,
        sso_only: ssoOnly.checked });
      d.close();
      reload();
      if (u.temporary_password) {
        showSecret("Temporary password", `Give this password to ${u.username}. They'll choose their own the first ` +
          "time they sign in.", u.temporary_password);
      } else {
        toast(`${u.username} was added.`);
      }
    }));
  }

  async function userDialog(id, roles, providers) {
    const d = openDialog("Person", h("p", { class: "loading", text: "Loading…" }));
    let changed = false;
    d.dlg.addEventListener("close", () => { if (changed) reload(); });
    const self = id === me.id;

    async function draw() {
      const [u, devices] = await Promise.all([api("GET", `/api/users/${id}`),
        api("GET", `/api/users/${id}/devices`)]);
      d.dlg.querySelector(".dialog-head h2").textContent = u.display_name || u.username;
      const locked = u.is_global_admin && !me.is_global_admin;
      const err = formError();
      const name = h("input", { type: "text", value: u.display_name, maxlength: "100" });
      const email = h("input", { type: "email", value: u.email || "", maxlength: "254" });
      const role = selectEl(roleOptions(roles), u.role.id, { disabled: self || u.is_global_admin });
      const roleHint = self ? "You can't change your own role." : u.is_global_admin
        ? "The global admin always has every permission." : u.managed_by_sso
          ? "Set by single sign-on groups. Picking a role here stops that." : null;
      const form = onSubmit(h("form", {},
        field("Name", name), field("Email", email), field("Role", role, roleHint), err,
        h("div", { class: "actions" }, h("button", { class: "btn primary", type: "submit", text: "Save changes" }))),
      err, async () => {
        const body = { display_name: name.value, email: email.value };
        if (role.value !== u.role.id) body.role_id = role.value;
        await api("PATCH", `/api/users/${id}`, body);
        changed = true;
        toast("Saved.");
        await draw();
      });

      const run = (fn, message) => async (ev) => act(ev.currentTarget, async () => {
        const result = await fn();
        if (result === false) return;
        changed = true;
        if (message) toast(message);
        await draw();
      });
      const actions = h("div", { class: "actions" },
        u.locked ? h("button", { class: "btn", type: "button", text: "Unlock",
          onclick: run(() => api("PATCH", `/api/users/${id}`, { unlock: true }), "Unlocked.") }) : null,
        !self && u.has_password ? h("button", { class: "btn", type: "button", text: "Reset password",
          onclick: run(async () => {
            if (!await confirmAsk("Reset password?", `${u.username} gets a temporary password and is signed out ` +
              "everywhere.", "Reset password")) return false;
            const res = await api("POST", `/api/users/${id}/reset-password`);
            showSecret("Temporary password", `Give this password to ${u.username}. They'll choose their own ` +
              "the next time they sign in.", res.temporary_password);
          }) }) : null,
        !self && u.totp_enabled ? h("button", { class: "btn", type: "button", text: "Reset two-step sign-in",
          onclick: run(async () => {
            if (!await confirmAsk("Reset two-step sign-in?", `${u.username} is signed out everywhere and sets ` +
              "two-step sign-in up again.", "Reset")) return false;
            await api("POST", `/api/users/${id}/reset-2fa`);
          }, "Two-step sign-in was reset.") }) : null,
        !self && !u.is_global_admin ? h("button", { class: u.disabled ? "btn" : "btn danger", type: "button",
          text: u.disabled ? "Enable account" : "Disable account",
          onclick: run(async () => {
            if (!u.disabled && !await confirmAsk("Disable account?", `${u.username} can't sign in and is signed ` +
              "out everywhere until you enable the account again.", "Disable", { danger: true })) return false;
            await api("PATCH", `/api/users/${id}`, { disabled: !u.disabled });
          }, u.disabled ? "Account enabled." : "Account disabled.") }) : null,
        !self && !u.is_global_admin ? h("button", { class: "btn danger", type: "button", text: "Delete",
          onclick: async (ev) => act(ev.currentTarget, async () => {
            if (!await confirmAsk("Delete this person?", `${u.username}'s account is removed for good. Their ` +
              "tickets and notes stay. Disabling the account keeps it instead.", "Delete", { danger: true })) return;
            await api("DELETE", `/api/users/${id}`);
            changed = true;
            d.close();
            toast(`${u.username} was deleted.`);
          }) }) : null);

      const providerName = (pid) => (providers.find((p) => p.id === pid) || {}).name || "Single sign-on";
      clear(d.body,
        locked ? h("div", { class: "notice", text: "Only the global admin can change this account." }) : null,
        h("p", { class: "muted" }, `@${u.username}`, userBadges(u)),
        form,
        h("h3", { class: "gap-top", text: "Account" }),
        h("dl", { class: "facts" },
          h("div", {}, h("dt", { text: "Created" }), h("dd", { text: fmtDate(u.created_at) })),
          h("div", {}, h("dt", { text: "Last sign-in" }), h("dd", { text: fmtDate(u.last_login_at) })),
          h("div", {}, h("dt", { text: "Two-step sign-in" }), h("dd", { text: u.totp_enabled ? "On" : "Off" }))),
        actions.children.length ? actions : null,
        h("h3", { class: "gap-top", text: "Single sign-on" }),
        u.sso.length ? h("ul", { class: "list" }, u.sso.map((link) => h("li", {}, h("div", { class: "row" },
          h("span", { class: "grow" }, h("span", { class: "title", text: providerName(link.provider_id) }),
            h("span", { class: "sub", text: link.email || link.subject })),
          h("button", { class: "btn small danger", type: "button", text: "Unlink",
            onclick: run(async () => {
              if (!await confirmAsk("Unlink?", "They can't sign in through this provider any more, and its " +
                "sessions end.", "Unlink", { danger: true })) return false;
              await api("DELETE", `/api/users/${id}/sso-links/${link.id}`);
            }, "Unlinked.") }))))) : h("p", { class: "muted", text: "Not linked to a sign-in provider." }),
        providers.length ? linkForm(id, providers, async () => { changed = true; await draw(); }) : null,
        h("h3", { class: "gap-top", text: "Devices" }),
        deviceList(devices, (dev) => !dev.revoked_at && !self ? async (ev) => {
          const btn = ev.currentTarget;
          const wipe = h("input", { type: "checkbox" });
          const ok = await confirmAsk("Sign out this device?", `${dev.name} has to sign in again.`, "Sign out",
            { danger: true, extra: check("Also erase WireTrack's data on it", wipe,
              "For a lost or stolen phone. Happens the next time it goes online.") });
          if (!ok) return;
          await act(btn, async () => {
            await api("POST", `/api/users/${id}/devices/${dev.id}/revoke`, { wipe: wipe.checked });
            changed = true;
            toast("Device signed out.");
            await draw();
          });
        } : null));
    }

    try {
      await draw();
    } catch (e) {
      clear(d.body, h("div", { class: "notice error", text: e.message }));
    }
  }

  function linkForm(userId, providers, onDone) {
    const err = formError();
    const provider = selectEl(providers.map((p) => [p.id, p.name]), providers[0].id);
    const subject = h("input", { type: "text", required: true, maxlength: "255", spellcheck: "false" });
    const details = h("details", {}, h("summary", { class: "btn text small", text: "Link to a provider by id" }),
      onSubmit(h("form", { class: "gap-top" }, field("Provider", provider),
        field("Subject id", subject, "The person's \"sub\" at the identity provider."), err,
        h("button", { class: "btn", type: "submit", text: "Link" })), err, async () => {
        await api("POST", `/api/users/${userId}/sso-links`, { provider_id: provider.value, subject: subject.value });
        toast("Linked.");
        await onDone();
      }));
    return details;
  }

  function deviceList(devices, actionFor) {
    if (!devices.length) return h("p", { class: "muted", text: "No devices have signed in." });
    return h("ul", { class: "list" }, devices.map((dev) => {
      const action = actionFor(dev);
      return h("li", {}, h("div", { class: "row" },
        h("span", { class: "grow" },
          h("span", { class: "title", text: dev.name }),
          h("span", { class: "sub", text: [dev.platform || null, dev.method === "sso" ? "single sign-on" : "password",
            `last used ${fmtDate(dev.last_seen_at)}`, dev.last_ip].filter(Boolean).join(" · ") }),
          h("span", { class: "badges" },
            dev.current ? h("span", { class: "badge accent", text: "This browser" }) : null,
            dev.revoked_at ? h("span", { class: "badge", text: `Signed out ${fmtDate(dev.revoked_at)}` }) : null)),
        action ? h("button", { class: "btn small", type: "button", text: "Sign out", onclick: action }) : null));
    }));
  }

  // Roles ----------------------------------------------------------------------------------------

  async function pageRoles(main) {
    const [roles, groups] = await Promise.all([api("GET", "/api/roles"), api("GET", "/api/permissions")]);
    const canEdit = perms.has("roles.manage");
    clear(main,
      pageHead("Roles", canEdit ? h("button", { class: "btn primary", type: "button", text: "New role",
        onclick: () => roleDialog(null, groups) }) : null),
      h("p", { class: "muted", text: "A role is a set of permissions. Everyone has exactly one role." }),
      h("ul", { class: "list" }, roles.map((r) => h("li", {}, h("button", {
        class: "row", type: "button", onclick: () => roleDialog(r, groups),
      }, h("span", { class: "grow" },
        h("span", { class: "title", text: r.name }),
        r.description ? h("span", { class: "sub", text: r.description }) : null,
        h("span", { class: "badges" },
          r.builtin ? h("span", { class: "badge accent", text: "Built-in" }) : null,
          r.require_2fa ? h("span", { class: "badge", text: "Needs two-step sign-in" }) : null,
          h("span", { class: "badge", text: `${r.users} ${r.users === 1 ? "person" : "people"}` }),
          h("span", { class: "badge", text: `${r.permissions.length} permissions` }))),
      h("span", { class: "chev", "aria-hidden": "true", text: "›" }))))));
  }

  function roleDialog(role, groups) {
    const all = groups.flatMap((g) => g.permissions.map((p) => p.name));
    const mine = (p) => me.is_global_admin || perms.has(p);
    const canEdit = perms.has("roles.manage");
    const outranks = role && !role.permissions.every(mine);
    const fixedAdmin = role && role.builtin && role.name === "Admin";
    const readOnly = !canEdit || outranks;
    const held = new Set(role ? role.permissions : []);

    const err = formError();
    const name = h("input", { type: "text", required: true, maxlength: "64", value: role ? role.name : "",
      disabled: readOnly });
    const desc = h("textarea", { maxlength: "500", disabled: readOnly });
    desc.value = role ? role.description : "";
    const twofa = h("input", { type: "checkbox", checked: role ? role.require_2fa : false, disabled: readOnly });
    const boxes = {};
    const fieldsets = groups.map((g) => h("fieldset", {}, h("legend", { text: g.group }),
      g.permissions.map((p) => {
        const box = h("input", { type: "checkbox", checked: fixedAdmin || held.has(p.name),
          disabled: readOnly || fixedAdmin || !mine(p.name) });
        boxes[p.name] = box;
        return check(p.label, box, mine(p.name) ? p.name : `${p.name} · you don't have this yourself`);
      })));

    const d = openDialog(role ? role.name : "New role", onSubmit(h("form", {},
      !canEdit ? h("div", { class: "notice", text: "You can look, but changing roles needs the roles permission." })
        : outranks ? h("div", { class: "notice", text: "This role can do things you can't, so you can't change it." })
          : null,
      fixedAdmin ? h("div", { class: "notice", text: "The built-in Admin role always has every permission. Make a " +
        "new role for anything less." }) : null,
      field("Name", name),
      field("Description", desc),
      check("Needs two-step sign-in", twofa, "People with this role must use an authenticator app."),
      fieldsets,
      err,
      readOnly ? null : h("div", { class: "actions end" },
        role && !role.builtin ? h("button", { class: "btn danger", type: "button", text: "Delete role",
          onclick: async (ev) => act(ev.currentTarget, async () => {
            if (!await confirmAsk("Delete role?", `The ${role.name} role is removed. Nobody may still have it.`,
              "Delete", { danger: true })) return;
            await api("DELETE", `/api/roles/${role.id}`);
            d.close();
            toast("Role deleted.");
            reload();
          }) }) : null,
        h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
        h("button", { class: "btn primary", type: "submit", text: role ? "Save" : "Create" }))), err, async () => {
      const body = { name: name.value, description: desc.value, require_2fa: twofa.checked,
        permissions: fixedAdmin ? all : all.filter((p) => boxes[p].checked) };
      if (role) await api("PUT", `/api/roles/${role.id}`, body);
      else await api("POST", "/api/roles", body);
      d.close();
      toast(role ? "Role saved." : "Role created.");
      reload();
    }));
  }

  // Sign-in: rules, providers, access requests ----------------------------------------------------

  async function pageSignIn(main) {
    const blocks = [pageHead("Sign-in")];
    const rulesBox = h("section", { class: "block" });
    const providersBox = h("section", { class: "block" });
    const requestsBox = h("section", { class: "block" });
    if (perms.has("settings.manage")) blocks.push(rulesBox);
    if (perms.has("sso.manage")) blocks.push(providersBox, requestsBox);
    clear(main, blocks);
    const jobs = [];
    if (perms.has("settings.manage")) jobs.push(drawRules(rulesBox));
    if (perms.has("sso.manage")) jobs.push(drawProviders(providersBox), drawRequests(requestsBox, "pending"));
    await Promise.all(jobs);
  }

  async function drawRules(box) {
    const rules = await api("GET", "/api/settings/sign-in");
    const err = formError();
    const mode = (value, label, hint, disabled) => check(label, h("input", { type: "radio", name: "local_login", value,
      checked: rules.local_login === value, disabled }), hint);
    const networks = h("textarea", { spellcheck: "false", rows: "3" });
    networks.value = rules.admin_networks.join("\n");
    const minutes = h("input", { type: "number", min: "1", max: "1440", value: String(rules.sso_recheck_minutes),
      required: true });
    const form = onSubmit(h("form", { class: "card" },
      h("div", { class: "field" }, h("span", { class: "field-label", text: "Who can sign in with a password" }),
        mode("enabled", "Everyone who has a password"),
        mode("admin_only", "Only the global admin, as a backup",
          me.is_global_admin ? "Everyone else signs in with single sign-on. Their password sessions end."
            : "Only the global admin can turn this on.", !me.is_global_admin && rules.local_login !== "admin_only")),
      field("Networks the admin password works from", networks,
        "Used when only the global admin has a password. One per line, like 192.168.1.0/24. Empty means anywhere."),
      field("Check single sign-on access every (minutes)", minutes,
        "How often WireTrack asks the identity provider whether someone still has access."),
      err,
      h("button", { class: "btn primary", type: "submit", text: "Save sign-in rules" })), err, async () => {
      const chosen = form.querySelector("input[name=local_login]:checked");
      const body = { admin_networks: networks.value.split(/[\s,]+/).filter(Boolean),
        sso_recheck_minutes: Number(minutes.value) };
      if (chosen && chosen.value !== rules.local_login) body.local_login = chosen.value;
      Object.assign(rules, await api("PATCH", "/api/settings/sign-in", body));
      toast("Sign-in rules saved.");
    });
    clear(box, h("h2", { text: "Sign-in rules" }), form);
  }

  const ADMISSION = [
    ["precreated", "Only people an admin added"],
    ["groups", "People in mapped groups (accounts are made for them)"],
    ["request", "Anyone can ask; an admin approves"],
  ];

  async function drawProviders(box) {
    const [providers, presets, roles] = await Promise.all([
      api("GET", "/api/sso/providers"),
      api("GET", "/api/sso/presets"),
      perms.has("users.manage") ? api("GET", "/api/roles") : Promise.resolve(null),
    ]);
    const label = Object.fromEntries(ADMISSION);
    clear(box,
      h("div", { class: "page-head" }, h("h2", { text: "Single sign-on providers" }),
        h("button", { class: "btn primary", type: "button", text: "Add provider",
          onclick: () => providerDialog(null, presets, roles) })),
      h("p", { class: "muted small" }, "Redirect URI to enter at the identity provider: ",
        h("code", { text: presets.redirect_uri })),
      providers.length ? h("ul", { class: "list" }, providers.map((p) => h("li", {}, h("button", {
        class: "row", type: "button", onclick: () => providerDialog(p, presets, roles),
      }, h("span", { class: "grow" },
        h("span", { class: "title", text: p.name }),
        h("span", { class: "sub", text: p.issuer }),
        h("span", { class: "badges" },
          h("span", { class: p.enabled ? "badge ok" : "badge", text: p.enabled ? "On" : "Off" }),
          h("span", { class: "badge", text: (presets.presets[p.preset] || {}).label || p.preset }),
          h("span", { class: "badge", text: label[p.admission] || p.admission }))),
      h("span", { class: "chev", "aria-hidden": "true", text: "›" })))))
        : h("div", { class: "card empty", text: "No single sign-on providers yet." }));
  }

  function providerDialog(p, presets, roles) {
    const err = formError();
    const presetOptions = Object.entries(presets.presets).map(([k, v]) => [k, v.label]);
    const preset = selectEl(presetOptions, p ? p.preset : "netbird");
    const help = h("span", { class: "hint" });
    const name = h("input", { type: "text", required: true, maxlength: "64", value: p ? p.name : "" });
    const issuer = h("input", { type: "text", required: true, maxlength: "500", spellcheck: "false",
      autocapitalize: "none", value: p ? p.issuer : "", placeholder: "https://sso.example.com" });
    const testOut = h("div", { hidden: true });
    const clientId = h("input", { type: "text", required: true, maxlength: "255", spellcheck: "false",
      value: p ? p.client_id : "" });
    const secret = h("input", { type: "password", maxlength: "1000", autocomplete: "off",
      placeholder: p && p.has_client_secret ? "Saved. Leave blank to keep it." : "Blank for a public client" });
    const dropSecret = h("input", { type: "checkbox" });
    const scopes = h("input", { type: "text", maxlength: "500", spellcheck: "false", value: p ? p.scopes : "" });
    const admission = selectEl(ADMISSION, p ? p.admission : "precreated");
    const groupsClaim = h("input", { type: "text", maxlength: "200", spellcheck: "false",
      value: p ? p.groups_claim : "" });
    const linkEmail = h("input", { type: "checkbox", checked: p ? p.link_by_email : true });
    const trustEmail = h("input", { type: "checkbox", checked: p ? !!p.trust_email : false });
    const enabled = h("input", { type: "checkbox", checked: p ? p.enabled : true });
    const mapRows = h("div", {});

    const addMapRow = (group = "", roleId = "") => {
      const g = h("input", { type: "text", value: group, placeholder: "Group name", "aria-label": "Group name",
        maxlength: "200" });
      const r = selectEl(roleOptions(roles || []), roleId || (roles && roles[0] && roles[0].id),
        { "aria-label": "Role" });
      const row = h("div", { class: "map-row" }, g, r,
        h("button", { class: "icon-btn", type: "button", "aria-label": "Remove", text: "×",
          onclick: () => row.remove() }));
      mapRows.append(row);
    };
    if (roles) Object.entries(p ? p.group_roles : {}).forEach(([g, r]) => addMapRow(g, r));

    const syncPreset = () => {
      const pr = presets.presets[preset.value] || {};
      help.textContent = pr.help || "";
      scopes.placeholder = pr.scopes || "";
      groupsClaim.placeholder = pr.groups_claim || "";
    };
    preset.addEventListener("change", syncPreset);
    syncPreset();

    const test = h("button", { class: "btn small", type: "button", text: "Test address",
      onclick: (ev) => act(ev.currentTarget, async () => {
        testOut.hidden = false;
        try {
          const r = await api("POST", "/api/sso/test", { issuer: issuer.value });
          clear(testOut, h("div", { class: "notice ok" }, `Found ${r.issuer}. `,
            r.supports_pkce ? "" : "It doesn't say it supports PKCE (S256). ",
            r.supports_refresh ? "" : "It may not hand out refresh tokens (offline_access)."));
        } catch (e) {
          clear(testOut, h("div", { class: "notice error", text: e.message }));
        }
      }) });

    const d = openDialog(p ? p.name : "Add provider", onSubmit(h("form", {},
      h("label", { class: "field" }, h("span", { text: "Type" }), preset, help),
      field("Name", name, "Shown on the sign-in button."),
      field("Issuer address", issuer),
      h("div", { class: "actions" }, test), testOut,
      h("p", { class: "muted small" }, "Redirect URI: ", h("code", { text: presets.redirect_uri })),
      field("Client ID", clientId),
      field("Client secret", secret),
      p && p.has_client_secret ? check("Remove the saved secret", dropSecret) : null,
      field("Scopes", scopes, "Leave blank for the usual ones for this type."),
      field("Who may sign in", admission),
      field("Groups claim", groupsClaim, "Where the identity provider lists the person's groups. Blank for the default."),
      h("div", { class: "field" }, h("span", { class: "field-label", text: "Groups that give a role" }),
        roles ? [mapRows, h("button", { class: "btn small", type: "button", text: "Add group",
          onclick: () => addMapRow() })]
          : h("p", { class: "muted small", text: "Mapping groups to roles needs the permission to manage people." })),
      check("Link existing accounts by email", linkEmail, "Only when the identity provider says the email is verified."),
      check("Trust email addresses from this provider", trustEmail, "Counts its email addresses as verified even " +
        "when it doesn't say so (NetBird's built-in sign-in doesn't). Only if people can't change their own address there."),
      check("Turned on", enabled),
      err,
      h("div", { class: "actions end" },
        p ? h("button", { class: "btn danger", type: "button", text: "Delete", onclick: async (ev) => act(
          ev.currentTarget, async () => {
            if (!await confirmAsk("Delete provider?", `Everyone signed in through ${p.name} is signed out, and ` +
              "nobody can sign in with it.", "Delete", { danger: true })) return;
            await api("DELETE", `/api/sso/providers/${p.id}`);
            d.close();
            toast("Provider deleted.");
            reload();
          }) }) : null,
        h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
        h("button", { class: "btn primary", type: "submit", text: p ? "Save" : "Add" }))), err, async () => {
      const groupRoles = {};
      mapRows.querySelectorAll(".map-row").forEach((row) => {
        const g = row.querySelector("input").value.trim();
        if (g) groupRoles[g] = row.querySelector("select").value;
      });
      const body = {
        name: name.value, preset: preset.value, issuer: issuer.value, client_id: clientId.value,
        client_secret: dropSecret.checked ? "" : secret.value || (p ? null : ""),
        scopes: scopes.value.trim() || null, admission: admission.value,
        groups_claim: groupsClaim.value.trim() || null, link_by_email: linkEmail.checked,
        trust_email: trustEmail.checked, enabled: enabled.checked,
      };
      // Without the roles list the mapping can't be shown, so the saved one is sent back untouched
      body.group_roles = roles ? groupRoles : (p ? p.group_roles : {});
      if (p) await api("PUT", `/api/sso/providers/${p.id}`, body);
      else await api("POST", "/api/sso/providers", body);
      d.close();
      toast(p ? "Provider saved." : "Provider added.");
      reload();
    }));
    return d;
  }

  async function drawRequests(box, status) {
    const list = await api("GET", `/api/sso/requests?status=${encodeURIComponent(status)}`);
    const filter = selectEl([["pending", "Waiting"], ["approved", "Approved"], ["denied", "Turned down"],
      ["all", "All"]], status, { "aria-label": "Show requests" });
    filter.addEventListener("change", () => drawRequests(box, filter.value).catch((e) => showError(e)));
    const canApprove = perms.has("users.manage");
    const redraw = () => drawRequests(box, status);
    clear(box,
      h("div", { class: "page-head" }, h("h2", { text: "Access requests" }), h("div", {}, filter)),
      list.length ? h("ul", { class: "list" }, list.map((r) => h("li", {}, h("div", { class: "row wrap" },
        h("span", { class: "grow" },
          h("span", { class: "title", text: r.name || r.email || r.preferred_username || "Unknown person" }),
          h("span", { class: "sub", text: [r.email, r.provider, `asked ${fmtDate(r.created_at)}`]
            .filter(Boolean).join(" · ") }),
          r.groups.length ? h("span", { class: "sub", text: `Groups: ${r.groups.join(", ")}` }) : null,
          h("span", { class: "badges" },
            h("span", { class: r.status === "approved" ? "badge ok" : r.status === "denied" ? "badge bad" : "badge warn",
              text: { pending: "Waiting", approved: "Approved", denied: "Turned down" }[r.status] || r.status }),
            r.email && !r.email_verified ? h("span", { class: "badge", text: "Email not verified" }) : null)),
        h("span", { class: "actions" },
          r.status === "pending" && canApprove ? h("button", { class: "btn small primary", type: "button",
            text: "Approve", onclick: () => approveDialog(r, redraw) }) : null,
          r.status === "pending" ? h("button", { class: "btn small", type: "button", text: "Turn down",
            onclick: (ev) => act(ev.currentTarget, async () => {
              await api("POST", `/api/sso/requests/${r.id}/deny`);
              toast("Request turned down.");
              await redraw();
            }) }) : h("button", { class: "btn small", type: "button", text: "Remove",
            onclick: (ev) => act(ev.currentTarget, async () => {
              await api("DELETE", `/api/sso/requests/${r.id}`);
              toast("Removed. They can ask again.");
              await redraw();
            }) })))))) : h("div", { class: "card empty", text: status === "pending" ? "Nobody is waiting."
        : "No requests." }));
  }

  async function approveDialog(r, onDone) {
    const roles = await api("GET", "/api/roles");
    const err = formError();
    const tech = roles.find((x) => x.name === "Technician") || roles[0];
    const role = selectEl(roleOptions(roles), tech && tech.id);
    const username = h("input", { type: "text", maxlength: "32", autocapitalize: "none", spellcheck: "false",
      placeholder: r.preferred_username || "Made from their name" });
    const d = openDialog("Approve access", onSubmit(h("form", {},
      h("p", { text: `${r.name || r.email} gets a WireTrack account and can sign in through ${r.provider}.` }),
      field("Role", role),
      field("Username", username, "Optional. Leave blank to make one from their details."),
      err,
      h("div", { class: "actions end" },
        h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
        h("button", { class: "btn primary", type: "submit", text: "Approve" }))), err, async () => {
      const res = await api("POST", `/api/sso/requests/${r.id}/approve`, { role_id: role.value,
        username: username.value || null });
      d.close();
      toast(`Approved. Their username is ${res.username}.`);
      await onDone();
    }));
  }

  // Audit log -----------------------------------------------------------------------------------

  async function pageAudit(main) {
    const action = h("input", { type: "text", placeholder: "e.g. login", spellcheck: "false",
      autocapitalize: "none" });
    const actor = h("input", { type: "text", placeholder: "Username", spellcheck: "false", autocapitalize: "none" });
    const result = selectEl([["", "Any"], ["true", "Worked"], ["false", "Failed"]], "");
    const since = h("input", { type: "date" });
    const list = h("ul", { class: "list" });
    const more = h("button", { class: "btn block gap-top", type: "button", text: "Show older", hidden: true });
    const err = formError();
    const PAGE = 50;
    let lastId = null;

    async function load(reset) {
      const q = new URLSearchParams({ limit: String(PAGE) });
      if (action.value.trim()) q.set("action", action.value.trim().toLowerCase().replace(/\s+/g, "_"));
      if (actor.value.trim()) q.set("actor", actor.value.trim());
      if (result.value) q.set("success", result.value);
      if (since.value) q.set("since", new Date(`${since.value}T00:00`).toISOString());
      if (!reset && lastId) q.set("before", String(lastId));
      const rows = await api("GET", `/api/audit?${q}`);
      if (reset) list.replaceChildren();
      rows.forEach((e) => list.append(auditRow(e)));
      if (reset && !rows.length) list.append(h("li", { class: "empty", text: "Nothing matches." }));
      lastId = rows.length ? rows[rows.length - 1].id : lastId;
      more.hidden = rows.length < PAGE;
    }

    more.addEventListener("click", () => act(more, () => load(false)));
    const form = onSubmit(h("form", { class: "filters" },
      field("Action", action), field("Person", actor), field("Result", result), field("Since", since),
      h("button", { class: "btn primary", type: "submit", text: "Filter" })), err, () => load(true));
    clear(main, pageHead("Audit log"),
      h("p", { class: "muted", text: "Who did what, newest first. Sign-ins, changes to people, roles and settings." }),
      form, err, list, more);
    await load(true);
  }

  function auditRow(e) {
    const details = Object.fromEntries(Object.entries(e.details || {}).filter(([, v]) => v !== null && v !== ""));
    const keys = Object.keys(details);
    return h("li", {}, h("div", { class: "row top" },
      h("span", { class: "grow" },
        h("span", { class: "title" }, humanize(e.action), " ",
          e.success ? null : h("span", { class: "badge bad", text: "Failed" })),
        h("span", { class: "sub", text: [e.actor || "System", fmtDate(e.at), e.ip, e.device].filter(Boolean)
          .join(" · ") }),
        e.target_type ? h("span", { class: "sub", text: `${humanize(e.target_type)} ${e.target_id || ""}` }) : null,
        keys.length ? h("pre", { class: "details", text: keys.map((k) => `${k}: ${typeof details[k] === "object"
          ? JSON.stringify(details[k]) : details[k]}`).join("\n") }) : null)));
  }

  // Workflow: team queues, rules that move tickets, limits per status ----------------------------------

  const NEEDS = [["note", "A note written then"], ["photo", "A photo"], ["time", "Time logged"], ["part", "A part"],
    ["assignee", "Someone assigned"], ["site", "A site"]];
  const PRIORITY = [["low", "Low"], ["normal", "Normal"], ["high", "High"], ["urgent", "Urgent"]];

  /** Checkboxes for picking several; values() gives the ticked ones. */
  function pickMany(options, chosen) {
    const boxes = options.map(([v, label]) => {
      const input = h("input", { type: "checkbox", value: v, checked: chosen.includes(v) });
      return { v, el: h("label", { class: "pick" }, input, h("span", { text: label })), input };
    });
    return { el: h("div", { class: "pick-grid" }, boxes.map((b) => b.el)),
      values: () => boxes.filter((b) => b.input.checked).map((b) => b.v) };
  }

  function words(text) {
    return text.split(/[\s,]+/).map((w) => w.trim().replace(/^#/, "")).filter(Boolean);
  }

  async function pageWorkflow(main) {
    const [wfr, meta, queues, people, sites] = await Promise.all([
      api("GET", "/api/settings/workflow"), api("GET", "/api/meta"), api("GET", "/api/queues"),
      api("GET", "/api/people"), api("GET", "/api/sites").catch(() => []),
    ]);
    const wf = wfr.workflow;
    const statuses = meta.statuses;
    const label = (k) => (statuses.find((st) => st.key === k) || {}).label || k;
    const save = async (next) => {
      await api("PUT", "/api/settings/workflow", next);
      toast("Workflow saved.");
      reload();
    };
    const qName = (id) => (queues.find((q) => q.id === id) || {}).name || "a queue";
    const pName = (id) => (people.find((x) => x.id === id) || {}).name || "someone";

    const ruleWhen = (r) => r.when === "created" ? "When a new ticket comes in"
      : r.when === "waiting" ? `When a ticket has been ${label(r.to)} for ${r.hours % 24 === 0 ? `${r.hours / 24} day(s)` : `${r.hours} hour(s)`}`
        : `When a ticket is set to ${label(r.to)}` + (r.from && r.from.length ? ` from ${r.from.map(label).join(" or ")}` : "");
    const ruleDoes = (r) => {
      const out = [];
      if (r.title_words && r.title_words.length) out.push(`if the title has ${r.title_words.map((w) => `"${w}"`).join(" or ")}`);
      if (r.tags && r.tags.length) out.push(`if tagged ${r.tags.map((t) => `#${t}`).join(" or ")}`);
      if (r.priorities && r.priorities.length) out.push(`if ${r.priorities.join(" or ")} priority`);
      if (r.status) out.push(`set it to ${label(r.status)}`);
      if (r.queue === "none") out.push("take it out of its queue");
      else if (r.queue) out.push(`put it in ${qName(r.queue)}`);
      if (r.assign === "clear") out.push("unassign it");
      else if (r.assign === "creator") out.push("assign it to who opened it");
      else if (r.assign && r.assign !== "keep") out.push(`assign it to ${pName(r.assign)}`);
      if (r.priority) out.push(`priority ${r.priority}`);
      if (r.add_tags && r.add_tags.length) out.push(`tag ${r.add_tags.map((t) => `#${t}`).join(" ")}`);
      if (r.notify_assignee) out.push("tell whoever has it");
      return out.join(", ") || "does nothing yet";
    };

    const queueBox = h("section", { class: "block" },
      h("div", { class: "page-head" }, h("h2", { text: "Queues" }),
        h("button", { class: "btn primary", type: "button", text: "Add queue", onclick: () => queueDialog(null) })),
      h("p", { class: "muted small", text: "Where tickets wait for a team, like Accounts to invoice and close. " +
        "Members see the tickets in it, are told when one arrives, and can take it." }),
      queues.length ? h("ul", { class: "list" }, queues.map((q) => h("li", {}, h("button", {
        class: "row", type: "button", onclick: () => queueDialog(q) },
      h("span", { class: "swatch", "data-color": q.color }),
      h("span", { class: "grow" }, h("span", { class: "title", text: q.name }),
        h("span", { class: "sub", text: q.members.map((m) => m.name).join(", ") || "Nobody in it yet" })),
      h("span", { class: "badge", text: `${q.waiting} waiting` }),
      h("span", { class: "chev", "aria-hidden": "true", text: "›" })))))
        : h("div", { class: "card empty", text: "No queues yet." }));

    const rulesBox = h("section", { class: "block" },
      h("div", { class: "page-head" }, h("h2", { text: "Rules" }),
        h("button", { class: "btn primary", type: "button", text: "Add rule", onclick: () => ruleDialog(-1) })),
      h("p", { class: "muted small", text: "These happen by themselves: when a ticket is set to a status, when a new " +
        "ticket comes in, or when one has waited too long in a status." }),
      wf.rules.length ? h("ul", { class: "list" }, wf.rules.map((r, i) => h("li", {}, h("button", {
        class: "row", type: "button", onclick: () => ruleDialog(i) },
      h("span", { class: "grow" }, h("span", { class: "title", text: r.name }),
        h("span", { class: "sub", text: `${ruleWhen(r)}: ${ruleDoes(r)}` })),
      h("span", { class: r.on ? "badge ok" : "badge", text: r.on ? "On" : "Off" }),
      h("span", { class: "chev", "aria-hidden": "true", text: "›" })))))
        : h("div", { class: "card empty", text: "No rules yet." }));

    const limitsBox = h("section", { class: "block" }, h("h2", { text: "Limits per status" }),
      h("p", { class: "muted small", text: "Who can set each status, which statuses can come after it, and what a " +
        "ticket needs first. Nothing picked means no limit." }),
      h("ul", { class: "list" }, statuses.map((st) => {
        const lim = wf.statuses[st.key] || {};
        const bits = [];
        const who = [...(lim.roles || []).map((id) => (wfr.roles.find((r) => r.id === id) || {}).name),
          ...(lim.queues || []).map(qName)].filter(Boolean);
        if (who.length) bits.push(`Only ${who.join(" or ")}`);
        if (lim.next && lim.next.length) bits.push(`Then: ${lim.next.map(label).join(", ")}`);
        if (lim.requires && lim.requires.length) bits.push(`Needs ${lim.requires.map((n) => (NEEDS.find((x) => x[0] === n) || [n, n])[1].toLowerCase()).join(", ")}`);
        return h("li", {}, h("button", { class: "row", type: "button", onclick: () => limitsDialog(st) },
          h("span", { class: "grow" }, h("span", { class: "title", text: st.label }),
            h("span", { class: "sub", text: bits.join(" · ") || "Anyone, any time" })),
          h("span", { class: "chev", "aria-hidden": "true", text: "›" })));
      })));

    const bypass = h("input", { type: "checkbox", checked: wf.admins_bypass });
    bypass.addEventListener("change", () => save({ ...wf, admins_bypass: bypass.checked }).catch((e) => showError(e)));
    const bypassBox = h("section", { class: "block" },
      check("Admins can always move tickets", bypass, "Admins go past the limits, to fix mistakes. Rules still run."));

    clear(main, pageHead("Workflow"), queueBox, rulesBox, limitsBox, bypassBox);
    main.querySelectorAll(".swatch").forEach((el) => { el.style.background = el.dataset.color; });

    function queueDialog(q) {
      const err = formError();
      const name = h("input", { type: "text", required: true, maxlength: "60", value: q ? q.name : "" });
      const about = h("input", { type: "text", maxlength: "500", value: q ? q.description : "" });
      const color = h("input", { type: "color", value: q ? q.color.toLowerCase() : "#1565c0" });
      const members = pickMany(people.map((x) => [x.id, x.name]), q ? q.members.map((m) => m.id) : []);
      const d = openDialog(q ? q.name : "Add queue", onSubmit(h("form", {},
        field("Name", name, "e.g. Accounts, Office, Stores"),
        field("What it's for (optional)", about),
        field("Colour", color),
        h("div", { class: "field" }, h("span", { class: "field-label", text: "Who's in it" }), members.el),
        err,
        h("div", { class: "actions end" },
          q ? h("button", { class: "btn danger", type: "button", text: "Delete", onclick: (ev) => act(ev.currentTarget, async () => {
            if (!await confirmAsk("Delete queue?", `The ${q.waiting} ticket(s) in it leave it, and rules stop naming it.`,
              "Delete", { danger: true })) return;
            await api("DELETE", `/api/queues/${q.id}`);
            d.close(); toast("Queue deleted."); reload();
          }) }) : null,
          h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
          h("button", { class: "btn primary", type: "submit", text: q ? "Save" : "Add" }))), err, async () => {
        const body = { name: name.value.trim(), description: about.value.trim(), color: color.value,
          members: members.values() };
        if (q) await api("PUT", `/api/queues/${q.id}`, body); else await api("POST", "/api/queues", body);
        d.close(); toast(q ? "Queue saved." : "Queue added."); reload();
      }));
    }

    function ruleDialog(i) {
      const r = i >= 0 ? wf.rules[i] : { name: "", on: true, when: "status", from: [], to: statuses.find((st) => st.closed)?.key,
        queue: null, assign: "keep", notify: true, add_tags: [], remove_tags: [], title_words: [], tags: [], priorities: [] };
      const err = formError();
      const statusOpts = statuses.map((st) => [st.key, st.label]);
      const name = h("input", { type: "text", required: true, maxlength: "80", value: r.name });
      const on = h("input", { type: "checkbox", checked: r.on !== false });
      const when = selectEl([["status", "It's set to a status"], ["created", "A new ticket comes in"],
        ["waiting", "It waits too long in a status"]], r.when || "status");
      const to = selectEl(statusOpts, r.to || statusOpts[0][0]);
      const from = pickMany(statusOpts, r.from || []);
      const hours = h("input", { type: "number", min: "1", max: "8760", value: r.hours || 72 });
      const titleWords = h("input", { type: "text", value: (r.title_words || []).join(", "), placeholder: "invoice, quote" });
      const hasTags = h("input", { type: "text", value: (r.tags || []).map((t) => `#${t}`).join(" "), placeholder: "#solar" });
      const prios = pickMany(PRIORITY, r.priorities || []);
      const site = selectEl([["", "Any site"], ...sites.map((x) => [x.id, x.name])], r.site_id || "");
      const setStatus = selectEl([["", "Leave it"], ...statusOpts], r.status || "");
      const queue = selectEl([["", "Leave it"], ...queues.map((q) => [q.id, q.name]), ["none", "Out of its queue"]], r.queue || "");
      const notify = h("input", { type: "checkbox", checked: r.notify !== false });
      const assign = selectEl([["keep", "Leave it"], ["clear", "Nobody (the queue picks)"], ["creator", "Who opened it"],
        ...people.map((x) => [x.id, x.name])], r.assign || "keep");
      const priority = selectEl([["", "Leave it"], ...PRIORITY], r.priority || "");
      const addTags = h("input", { type: "text", value: (r.add_tags || []).map((t) => `#${t}`).join(" ") });
      const removeTags = h("input", { type: "text", value: (r.remove_tags || []).map((t) => `#${t}`).join(" ") });
      const notifyAssignee = h("input", { type: "checkbox", checked: !!r.notify_assignee });
      const message = h("input", { type: "text", maxlength: "300", value: r.message || "" });
      const toField = field("Status", to);
      const fromField = h("div", { class: "field" }, h("span", { class: "field-label", text: "Coming from (none ticked: any)" }), from.el);
      const hoursField = field("For how many hours", hours, "72 hours is 3 days.");
      const statusField = field("Set the status to", setStatus);
      const sync = () => {
        toField.hidden = when.value === "created";
        fromField.hidden = when.value !== "status";
        hoursField.hidden = when.value !== "waiting";
        statusField.hidden = when.value === "status";
      };
      when.addEventListener("change", sync);
      sync();
      const d = openDialog(i >= 0 ? r.name : "Add rule", onSubmit(h("form", {},
        field("Name", name, "e.g. Invoice finished jobs"),
        check("Turned on", on),
        field("When", when), toField, fromField, hoursField,
        h("h3", { text: "Only for tickets that (optional)" }),
        field("Have one of these words in the title", titleWords),
        field("Have one of these tags", hasTags),
        h("div", { class: "field" }, h("span", { class: "field-label", text: "Priority" }), prios.el),
        field("At", site),
        h("h3", { text: "Then" }),
        statusField,
        field("Queue", queue), check("Tell the queue's members", notify),
        field("Assign it to", assign), field("Priority", priority),
        field("Add tags", addTags), field("Remove tags", removeTags),
        check("Tell whoever has the ticket", notifyAssignee), field("Message (optional)", message),
        err,
        h("div", { class: "actions end" },
          i >= 0 ? h("button", { class: "btn danger", type: "button", text: "Delete", onclick: (ev) => act(ev.currentTarget, async () => {
            if (!await confirmAsk("Delete rule?", `"${r.name}" stops running.`, "Delete", { danger: true })) return;
            d.close();
            await save({ ...wf, rules: wf.rules.filter((_, j) => j !== i) });
          }) }) : null,
          h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
          h("button", { class: "btn primary", type: "submit", text: i >= 0 ? "Save" : "Add" }))), err, async () => {
        const w = when.value;
        const rule = { id: r.id, name: name.value.trim(), on: on.checked, when: w,
          from: w === "status" ? from.values().filter((k) => k !== to.value) : [],
          to: w === "created" ? null : to.value, hours: w === "waiting" ? Number(hours.value) : null,
          title_words: titleWords.value.split(",").map((x) => x.trim()).filter(Boolean), tags: words(hasTags.value),
          priorities: prios.values(), site_id: site.value || null, status: w === "status" ? null : (setStatus.value || null),
          queue: queue.value || null, notify: notify.checked, assign: assign.value, priority: priority.value || null,
          add_tags: words(addTags.value), remove_tags: words(removeTags.value), notify_assignee: notifyAssignee.checked,
          message: message.value.trim() };
        const rules = i >= 0 ? wf.rules.map((x, j) => (j === i ? rule : x)) : [...wf.rules, rule];
        await api("PUT", "/api/settings/workflow", { ...wf, rules });
        d.close(); toast("Rule saved."); reload();
      }));
    }

    function limitsDialog(st) {
      const lim = wf.statuses[st.key] || {};
      const err = formError();
      const roles = pickMany(wfr.roles.map((r) => [r.id, r.name]), lim.roles || []);
      const qs = pickMany(queues.map((q) => [q.id, q.name]), lim.queues || []);
      const next = pickMany(statuses.filter((x) => x.key !== st.key).map((x) => [x.key, x.label]), lim.next || []);
      const needs = pickMany(NEEDS, lim.requires || []);
      const d = openDialog(st.label, onSubmit(h("form", {},
        h("div", { class: "field" }, h("span", { class: "field-label", text: `Who can set a ticket to ${st.label}` }),
          h("span", { class: "hint", text: "Roles" }), roles.el, h("span", { class: "hint", text: "Queues" }), qs.el),
        h("div", { class: "field" }, h("span", { class: "field-label", text: `From ${st.label}, a ticket can go to` }), next.el),
        h("div", { class: "field" }, h("span", { class: "field-label", text: `Before ${st.label}, the ticket needs` }), needs.el),
        err,
        h("div", { class: "actions end" },
          h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
          h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
        const statusesNext = { ...wf.statuses, [st.key]: { roles: roles.values(), queues: qs.values(),
          next: next.values(), requires: needs.values() } };
        await api("PUT", "/api/settings/workflow", { ...wf, statuses: statusesNext });
        d.close(); toast("Limits saved."); reload();
      }));
    }
  }

  // Server: version, updates, storage, backups, ticket statuses, job reports ------------------------

  async function pageServer(main) {
    const updateBox = h("section", { class: "block" });
    const storageBox = h("section", { class: "block" });
    const statusesBox = h("section", { class: "block" });
    const reportBox = h("section", { class: "block" });
    const blocks = [pageHead("Server"), updateBox, storageBox];
    const jobs = [drawUpdate(updateBox, false), drawStorage(storageBox)];
    if (perms.has("settings.manage")) {
      blocks.push(statusesBox, reportBox);
      jobs.push(drawStatuses(statusesBox), drawReport(reportBox));
    }
    clear(main, blocks);
    await Promise.all(jobs);
  }

  async function drawStatuses(box) {
    const data = await api("GET", "/api/settings/tickets");
    const rows = data.statuses.map((st) => ({ ...st }));
    const err = formError();
    const list = h("ul", { class: "list status-list" });

    const move = (i, by) => {
      const [row] = rows.splice(i, 1);
      rows.splice(i + by, 0, row);
      drawRows();
      const again = list.children[i + by] && list.children[i + by].querySelector(by < 0 ? ".up" : ".down");
      if (again && !again.disabled) again.focus();
    };

    function drawRows() {
      clear(list, rows.map((row, i) => {
        const label = h("input", { type: "text", maxlength: "40", value: row.label, required: true,
          "aria-label": "Status name" });
        label.addEventListener("input", () => { row.label = label.value; });
        const closed = h("input", { type: "checkbox", checked: row.closed });
        closed.addEventListener("change", () => { row.closed = closed.checked; });
        const color = h("input", { type: "color", value: row.color.toLowerCase(), "aria-label": "Colour" });
        color.addEventListener("input", () => { row.color = color.value.toUpperCase(); });
        return h("li", { class: "status-row" },
          color, label,
          h("label", { class: "check status-closed" }, closed, h("span", { text: "Closed" })),
          h("span", { class: "status-buttons" },
            h("button", { class: "icon-btn up", type: "button", "aria-label": "Move up", text: "↑",
              disabled: i === 0, onclick: () => move(i, -1) }),
            h("button", { class: "icon-btn down", type: "button", "aria-label": "Move down", text: "↓",
              disabled: i === rows.length - 1, onclick: () => move(i, 1) }),
            h("button", { class: "icon-btn", type: "button", "aria-label": "Delete", text: "×",
              onclick: () => { rows.splice(i, 1); drawRows(); } })));
      }));
      if (!rows.length) list.append(h("li", { class: "empty", text: "No statuses. Add at least two." }));
    }

    const replace = {};
    const save = async () => {
      if (rows.some((r) => !r.label.trim())) throw new ApiError(0, "invalid", "Every status needs a name.");
      const body = { statuses: rows.map((r) => ({ ...(r.key ? { key: r.key } : {}), label: r.label.trim(),
        closed: r.closed, color: r.color })), replace };
      let res;
      try {
        res = await api("PUT", "/api/settings/tickets", body);
      } catch (e) {
        if (!(e instanceof ApiError) || e.code !== "status_in_use" || !e.data) throw e;
        const target = await askReplacement(e.message, e.data.status_key, rows.filter((r) => r.key));
        if (!target) return;
        replace[e.data.status_key] = target;
        return save();
      }
      for (const k of Object.keys(replace)) delete replace[k];
      rows.splice(0, rows.length, ...res.statuses.map((st) => ({ ...st })));
      drawRows();
      toast("Ticket statuses saved.");
    };

    const form = onSubmit(h("form", { class: "card" },
      h("p", { class: "muted small", text: "The statuses tickets can have, in this order. Closed statuses count " +
        "as finished. Keep at least one open and one closed." }),
      list,
      h("div", { class: "actions" },
        h("button", { class: "btn small", type: "button", text: "+ Add status", onclick: () => {
          rows.push({ label: "", closed: false, color: "#6B6A64" });
          drawRows();
          list.lastChild.querySelector("input[type=text]").focus();
        } })),
      err,
      h("div", { class: "actions" }, h("button", { class: "btn primary", type: "submit", text: "Save statuses" }))),
    err, save);
    drawRows();
    clear(box, h("h2", { text: "Ticket statuses" }), form);
  }

  /** Asks which status the tickets of a removed one move to. Resolves to its key, or null if cancelled. */
  function askReplacement(message, gone, remaining) {
    return new Promise((resolve) => {
      let answer = null;
      if (!remaining.length) {
        const d = openDialog("Tickets use this status", h("p", { text: message }),
          h("p", { text: "Save the new statuses first, then remove this one." }),
          h("div", { class: "actions end" },
            h("button", { class: "btn primary", type: "button", text: "OK", onclick: () => d.close() })));
        d.dlg.addEventListener("close", () => resolve(null));
        return;
      }
      const target = selectEl(remaining.map((r) => [r.key, r.label]), remaining[0].key);
      const d = openDialog("Tickets use this status", h("p", { text: message }),
        field("Move them to", target),
        h("div", { class: "actions end" },
          h("button", { class: "btn text", type: "button", text: "Cancel", onclick: () => d.close() }),
          h("button", { class: "btn primary", type: "button", text: "Move and save",
            onclick: () => { answer = target.value; d.close(); } })));
      d.dlg.addEventListener("close", () => resolve(answer));
    });
  }

  async function drawReport(box) {
    const r = await api("GET", "/api/settings/report");
    const err = formError();
    const input = (key, max, type = "text") => h("input", { type, maxlength: String(max), value: r[key] || "" });
    const company = input("company", 200);
    const address = h("textarea", { maxlength: "500", rows: "3" });
    address.value = r.address || "";
    const phone = input("phone", 50, "tel");
    const email = input("email", 200, "email");
    const footer = input("footer", 300);
    const form = onSubmit(h("form", { class: "card" },
      h("p", { class: "muted small", text: "Shown at the top of job reports (PDF) that you send to customers." }),
      field("Company name", company),
      field("Address", address),
      h("div", { class: "grid2" }, field("Phone", phone), field("Email", email)),
      field("Footer", footer, "A line at the bottom of each report, like terms or a thank-you."),
      err,
      h("button", { class: "btn primary", type: "submit", text: "Save report details" })), err, async () => {
      Object.assign(r, await api("PUT", "/api/settings/report", { company: company.value.trim(),
        address: address.value.trim(), phone: phone.value.trim(), email: email.value.trim(),
        footer: footer.value.trim() }));
      toast("Report details saved.");
    });
    clear(box, h("h2", { text: "Job report details" }), form);
  }

  async function drawUpdate(box, refresh) {
    let u;
    try {
      u = await api("GET", `/api/system/update${refresh ? "?refresh=true" : ""}`);
    } catch (e) {
      if (e.code !== "offline") throw e;
      // The server restarts during an update; keep asking until it's back
      clear(box, h("h2", { text: "Version" }), h("div", { class: "card" },
        h("p", { text: "The server is restarting. This page carries on when it's back…" })));
      later(() => drawUpdate(box, false).catch(() => {}), 3000);
      return;
    }
    const p = u.progress;
    const running = u.requested || (p && p.state === "running" && Date.now() / 1000 - p.at < 900);
    const latest = u.latest;
    const facts = h("dl", { class: "facts" },
      h("div", {}, h("dt", { text: "This server" }), h("dd", { text: `v${u.version}` })),
      h("div", {}, h("dt", { text: "Newest release" }), h("dd", { text: latest ? latest.tag
        : u.checking ? "Checking…" : "Couldn't check" })));
    const card = h("div", { class: "card" }, facts);

    if (running) {
      card.append(h("div", { class: "notice gap-top" },
        h("strong", { text: "Updating" }), p && p.to ? ` to ${p.to}` : "", ": ",
        (p && p.state === "running" && p.message) || "Starting…"));
    } else if (p && p.state === "failed" && Date.now() / 1000 - p.at < 86400) {
      card.append(h("div", { class: "notice error gap-top", text: `The last update failed: ${p.message}` }));
    } else if (p && p.state === "done" && Date.now() / 1000 - p.at < 3600) {
      card.append(h("div", { class: "notice ok gap-top", text: p.message }));
    }

    if (!running && u.update_available) {
      card.append(h("p", { class: "gap-top" }, h("strong", { text: `${latest.tag} is available.` }), " ",
        latest.url ? h("a", { href: latest.url, target: "_blank", rel: "noopener noreferrer",
          text: "Release page" }) : null));
      if (latest.notes) card.append(h("div", { class: "notes", text: latest.notes }));
      if (u.can_update) {
        card.append(h("div", { class: "actions" }, h("button", { class: "btn primary", type: "button",
          text: `Update to ${latest.tag}`, onclick: (ev) => act(ev.currentTarget, async () => {
            if (!await confirmAsk("Update the server?", "The database is backed up first. WireTrack restarts " +
              "and is away for a minute or two. If the new version doesn't start, it goes back by itself.",
            "Update now")) return;
            const res = await api("POST", "/api/system/update");
            toast(`Updating to ${res.to}…`);
            await drawUpdate(box, false);
          }) })));
      } else {
        card.append(h("p", { class: "muted small gap-top", text: "This server wasn't installed with the WireTrack " +
          "installer, so update it the way it was installed." }));
      }
    } else if (!running && latest && !u.checking) {
      card.append(h("p", { class: "muted gap-top", text: "This is the newest release." }));
    }
    if (!running) {
      card.append(h("div", { class: "actions" }, h("button", { class: "btn small", type: "button",
        text: "Check again", disabled: u.checking, onclick: (ev) => act(ev.currentTarget,
          () => drawUpdate(box, true)) })));
    }
    clear(box, h("h2", { text: "Version" }), card);
    if (running || u.checking) later(() => drawUpdate(box, false).catch((e) => showError(e)), 3000);
  }

  const KIND = { local: "The server's own disk", smb: "Network share (SMB)", nfs: "Network share (NFS)",
    none: "Turned off" };

  async function drawStorage(box) {
    const st = await api("GET", "/api/system/storage");
    const place = (title, x, extra) => {
      const used = x.total ? (x.total - x.free) / x.total : null;
      const meter = h("div", { class: "meter" }, h("div", {}));
      if (used !== null) meter.firstChild.style.width = `${Math.round(used * 100)}%`;
      return h("div", { class: "card" }, h("h3", { text: title }),
        h("dl", { class: "facts gap-top" },
          h("div", {}, h("dt", { text: "Where" }), h("dd", { text: KIND[x.kind] || x.kind })),
          x.source && x.source !== x.path ? h("div", {}, h("dt", { text: "Share" }),
            h("dd", { class: "mono", text: x.source })) : null,
          h("div", {}, h("dt", { text: "Folder" }), h("dd", { class: "mono", text: x.path })),
          x.connected !== null ? h("div", {}, h("dt", { text: "Connected" }),
            h("dd", { text: x.connected ? "Yes" : "No" })) : null,
          h("div", {}, h("dt", { text: "Can write" }), h("dd", { text: x.writable ? "Yes" : "No" })),
          h("div", {}, h("dt", { text: "Free space" }), h("dd", {},
            x.total ? `${fmtBytes(x.free)} of ${fmtBytes(x.total)}` : "Unknown", x.total ? meter : null)),
          extra));
    };
    clear(box, h("h2", { text: "Storage and backups" }),
      st.warnings.map((w) => h("div", { class: "notice", text: w })),
      h("div", { class: "grid2" },
        place("Photos and videos", st.media),
        place("Backups", st.backups, h("div", {}, h("dt", { text: "Last backup" }),
          h("dd", { text: st.backups.last ? fmtDate(st.backups.last) : "None yet" })))),
      h("p", { class: "muted small gap-top", text: "Backups run on a schedule on the server. To make one now or " +
        "restore one, use wiretrack-backup on the server. To move photos or backups to a NAS, run " +
        "wiretrack-setup." }));
  }

  // My account ---------------------------------------------------------------------------------

  async function pageAccount(main) {
    const devices = await api("GET", "/api/me/devices");
    const err = formError();
    const name = h("input", { type: "text", maxlength: "100", value: me.display_name });
    const profile = onSubmit(h("form", { class: "card" },
      field("Name", name, `Username: ${me.username} · Role: ${me.role.name}`), err,
      h("button", { class: "btn primary", type: "submit", text: "Save" })), err, async () => {
      await api("PATCH", "/api/me", { display_name: name.value });
      me.display_name = name.value.trim();
      toast("Saved.");
    });
    const twofa = h("div", { class: "card" });
    const drawTwofa = () => {
      clear(twofa, me.totp_enabled
        ? h("p", { text: `On. ${me.recovery_codes_left} recovery codes left.` })
        : [h("p", { text: "Off. An authenticator app makes your account much harder to break into." }),
          h("button", { class: "btn", type: "button", text: "Turn on two-step sign-in", onclick: () => {
            totpSetup(twofa, () => {
              me.totp_enabled = true;
              me.recovery_codes_left = 10;
              drawTwofa();
              toast("Two-step sign-in is on.");
            });
          } })],
      me.totp_enabled ? h("p", { class: "muted small", text: "To turn it off or get new recovery codes, use the app." })
        : null);
    };
    drawTwofa();
    const anyNoAdmin = !PAGES.some((p) => p.id !== "account" && p.show());
    clear(main, pageHead("My account"),
      anyNoAdmin ? h("div", { class: "notice", text: "Your role has nothing to manage here. Use the WireTrack app " +
        "for tickets and inventory." }) : null,
      h("section", { class: "block" }, h("h2", { text: "Profile" }), profile),
      me.has_password ? h("section", { class: "block" }, h("h2", { text: "Password" }),
        h("div", { class: "card" }, h("p", { class: "muted", text: "Changing it signs you out everywhere else." }),
          passwordForm(false, () => toast("Password changed. Your other devices were signed out.")))) : null,
      h("section", { class: "block" }, h("h2", { text: "Two-step sign-in" }), twofa),
      h("section", { class: "block" }, h("h2", { text: "Signed-in devices" }),
        deviceList(devices, (dev) => dev.current ? null : (ev) => act(ev.currentTarget, async () => {
          if (!await confirmAsk("Sign out this device?", `${dev.name} has to sign in again.`, "Sign out")) return;
          await api("DELETE", `/api/me/devices/${dev.id}`);
          toast("Device signed out.");
          reload();
        }))));
  }

  // Start ---------------------------------------------------------------------------------------

  if (location.pathname === "/auth/callback") finishSso();
  else if (tokens.access || tokens.refresh) loadMe();
  else renderLogin();
})();
