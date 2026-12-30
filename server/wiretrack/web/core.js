/* WireTrack on the desktop: what every page shares. Plain JavaScript modules, no build step, the same JSON API as the
 * phone app.
 *
 * The page holds a sign-in that lasts minutes, in memory. What keeps the person signed in is a cookie that scripts
 * can't read (see auth_routes.py). Nothing here is trusted to enforce permissions: the server checks every request,
 * the pages only hide what the signed-in person can't use.
 */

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
  return `${browser}${os ? ` on ${os}` : ""}`;
}

// The API ----------------------------------------------------------------------------------

class ApiError extends Error {
  constructor(status, code, message, data) {
    super(message);
    Object.assign(this, { status, code, data, handled: false });
  }
}

let access = null;
let refreshing = null;

/** "stay" when the person asked to stay signed in on this computer, "session" until the browser closes. */
let mode = "session";
const webHeader = () => ({ "X-WireTrack-Web": mode });

function refreshAccess() {
  // Several requests can expire at once; they all wait for the same refresh
  refreshing = refreshing || (async () => {
    try {
      access = (await api("POST", "/api/auth/refresh", {}, { auth: false })).access_token;
    } catch (e) {
      if (e.status === 401 && access) signedOut(e.message);
      e.handled = e.status === 401;
      throw e;
    } finally {
      refreshing = null;
    }
  })();
  return refreshing;
}

async function api(method, path, body, { auth = true, retry = true, blob = false } = {}) {
  const headers = { Accept: blob ? "*/*" : "application/json" };
  const form = body instanceof FormData;
  if (body !== undefined && !form) headers["Content-Type"] = "application/json";
  if (path.startsWith("/api/auth/")) Object.assign(headers, webHeader());
  if (auth && access) headers.Authorization = `Bearer ${access}`;
  let res;
  try {
    res = await fetch(path, {
      method, headers, body: body === undefined ? undefined : form ? body : JSON.stringify(body),
      // Only signing in and out needs the cookie; photos may be kept by the browser, answers never are
      credentials: path.startsWith("/api/auth/") ? "same-origin" : "omit", cache: blob ? "default" : "no-store",
    });
  } catch {
    throw new ApiError(0, "offline", "Can't reach the server. Check your connection and try again.");
  }
  if (blob && res.ok) return res.blob();
  let data = null;
  try { data = await res.json(); } catch { /* not JSON */ }
  if (res.ok) return data;
  const code = (data && data.error) || "http_error";
  const message = (data && data.message) || `Something went wrong (error ${res.status}).`;
  if (auth && retry && res.status === 401 && code === "token_expired") {
    await refreshAccess();
    return api(method, path, body, { auth, retry: false, blob });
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
const can = (perm) => perms.has(perm);
/** Set by app.js: draws the app once someone is signed in, and tidies up when they aren't any more. */
const hooks = { ready() {}, gone() {} };

function signedOut(message) {
  access = null;
  me = null;
  perms = new Set();
  hooks.gone();
  closeDialogs();
  stopPage();
  renderLogin(message);
}

async function signOut() {
  try { await api("POST", "/api/auth/logout", undefined, { retry: false }); } catch { /* signed out anyway */ }
  history.replaceState(null, "", "/"); // whoever signs in next starts at their own tickets
  signedOut("You're signed out.");
}

function centerCard(...children) {
  clear($app, h("div", { class: "center-card" },
    h("div", { class: "brand" }, h("img", { src: "/assets/icon.svg", alt: "" }), h("span", { text: "WireTrack" })),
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

/** The box for a code from an authenticator app. Password managers go by the name and id as well as autocomplete.
 *  Seven characters: some show the code as "123 456". */
function codeInput() {
  return h("input", { type: "text", id: "totpcode", name: "totpcode", inputmode: "numeric",
    autocomplete: "one-time-code", required: true, maxlength: "7", spellcheck: "false" });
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
  const stay = h("input", { type: "checkbox" });
  const username = h("input", { type: "text", name: "username", autocomplete: "username", autocapitalize: "none",
    spellcheck: "false", required: true });
  const password = h("input", { type: "password", name: "password", autocomplete: "current-password",
    required: true });
  const form = onSubmit(h("form", {},
    field("Username or email", username),
    field("Password", password),
    check("Stay signed in on this computer", stay),
    err,
    h("button", { class: "btn primary block", type: "submit", text: "Sign in" })), err, async () => {
    mode = stay.checked ? "stay" : "session";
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
    h("h1", { text: "Sign in" }),
    status.setup_complete ? null : h("div", { class: "notice",
      text: "Setup isn't finished. Run wiretrack-setup on the server to create the admin account." }),
    message ? h("div", { class: "notice", role: "alert", text: message }) : null,
    form,
    sso && passwordShown ? h("p", { class: "muted small center-text", text: "or" }) : null,
    sso, reveal,
    h("p", { class: "muted small login-foot", text: `WireTrack ${status.version || ""} on ${location.host}. Use this ` +
      "same address in the phone app." }),
  );
  if (passwordShown) username.focus();
}

function renderMfa(challenge) {
  const err = formError();
  let recovery = false;
  const code = codeInput();
  const label = h("span", { text: "Code from your authenticator app" });
  const toggle = h("button", { type: "button", class: "btn text", text: "Use a recovery code instead",
    onclick: () => {
      recovery = !recovery;
      label.textContent = recovery ? "Recovery code" : "Code from your authenticator app";
      toggle.textContent = recovery ? "Use my authenticator app" : "Use a recovery code instead";
      code.inputMode = recovery ? "text" : "numeric";
      // So a password manager doesn't put the app's code in here
      code.id = code.name = recovery ? "recovery-code" : "totpcode";
      code.autocomplete = recovery ? "off" : "one-time-code";
      code.maxLength = recovery ? 40 : 7;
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
    form);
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
  history.replaceState(null, "", "/");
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
  access = t.access_token;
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
  else hooks.ready();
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
  const code = codeInput();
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

// Pages and dialogs --------------------------------------------------------------------------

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

/** A small picture from the shared set, the same ones the phone app uses. */
function icon(name, label) {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("class", "icon");
  if (label) {
    svg.setAttribute("role", "img");
    svg.setAttribute("aria-label", label);
  } else {
    svg.setAttribute("aria-hidden", "true");
  }
  const use = document.createElementNS(ns, "use");
  use.setAttribute("href", `/assets/icons.svg#${name}`);
  svg.append(use);
  return svg;
}

/** Picks up where the browser left off: its cookie, or the way back from single sign-on. */
async function start() {
  if (location.pathname === "/auth/callback") return finishSso();
  try {
    access = (await api("POST", "/api/auth/refresh", {}, { auth: false })).access_token;
  } catch (e) {
    return renderLogin(e.status === 0 ? e.message : null);
  }
  return loadMe();
}

/** Draws the current page again after a change; app.js sets what that means. */
const page = { reload() {} };
const reload = () => page.reload();

function pageHead(title, ...actions) {
  return h("div", { class: "page-head" }, h("h1", { text: title }), actions);
}

export {
  $app, ApiError, act, api, append, can, check, clear, closeDialogs, confirmAsk, copy, field, fmtBytes, fmtDate,
  formError, h, hooks, humanize, icon, initials, later, me, onSubmit, openDialog, page, pageGen, pageHead, passwordForm,
  perms, reload, renderLogin, selectEl, showError, showSecret, signOut, start, stopPage, toast, totpSetup,
};
