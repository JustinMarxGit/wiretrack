/* The desktop app's frame: the sections on the left, search, timer and inbox on top, open tickets as tabs, and which
 * page belongs to which address. The five sections have the same names, order and pictures as on the phone. */

import { $app, act, api, can, clear, hooks, h, icon, initials, me, page, pageHead, perms, reload, showError, signOut, start,
  stopPage, toast } from "./core.js";
import { LISTS, newTicket, normal, pageTickets, savedViews } from "./tickets.js";
import { PALETTES, S, ago, applyLook, dot, duration, empty, forgetPictures, look, menu, popover, savePref, statusDef } from "./ui.js";
import { pageAccount, pageAudit, pagePeople, pageRoles, pageServer, pageSignIn, pageWorkflow } from "./admin.js";
import { pageInventory, pageItem } from "./inventory.js";
import { pagePlan } from "./plan.js";
import { pageSite, pageSites } from "./sites.js";
import { pageTicket } from "./ticket.js";
import { pageTime } from "./time.js";

const SECTIONS = [
  { key: "tickets", name: "Tickets", icon: "confirmation_number", perm: "tickets.view", open: pageTickets },
  { key: "plan", name: "Plan", icon: "event_note", open: pagePlan },
  { key: "sites", name: "Sites", icon: "location_on", perm: "sites.view", open: pageSites },
  { key: "inventory", name: "Inventory", icon: "inventory_2", perm: "inventory.view", open: pageInventory },
  { key: "time", name: "Time", icon: "access_time", perm: "time.track", open: pageTime },
];
/** One ticket, site or item belongs to a section but has its own address. */
const RECORDS = { ticket: ["tickets", pageTicket], site: ["sites", pageSite], item: ["inventory", pageItem] };

const SETTINGS = [
  { key: "account", name: "My account", open: pageAccount },
  { key: "look", name: "Look", open: pageLook },
  { key: "people", name: "People", perms: ["users.manage"], open: pagePeople },
  { key: "roles", name: "Roles", perms: ["roles.manage"], open: pageRoles },
  { key: "sign-in", name: "Sign-in", perms: ["sso.manage"], open: pageSignIn },
  { key: "workflow", name: "Queues and rules", perms: ["settings.manage"], open: pageWorkflow },
  { key: "server", name: "Server", perms: ["settings.manage", "backups.manage"], open: pageServer },
  { key: "audit", name: "Audit log", perms: ["audit.view"], open: pageAudit },
];
const allowed = (s) => (!s.perm || can(s.perm)) && (!s.perms || s.perms.some((p) => perms.has(p)));

let ui = null; // the frame's parts, while someone is signed in
let polling = 0;

// Open tickets, kept for this browser tab ------------------------------------------------------------------------

const KEY = "wt.tabs";
let open = [];
function loadTabs() {
  try {
    const saved = JSON.parse(sessionStorage.getItem(KEY) || "null");
    open = saved && saved.user === me.id ? saved.tabs : [];
  } catch { open = []; }
}
function saveTabs() {
  try { sessionStorage.setItem(KEY, JSON.stringify({ user: me.id, tabs: open })); } catch { /* only for this page then */ }
}
function openedTicket(t) {
  const at = open.findIndex((x) => x.id === t.id);
  if (at >= 0) open[at] = t; else open = [...open, t].slice(-12);
  saveTabs();
  drawTabs();
}
function closeTab(id) {
  const at = open.findIndex((x) => x.id === id);
  if (at < 0) return;
  open.splice(at, 1);
  saveTabs();
  if (location.hash === `#/ticket/${id}`) {
    const next = open[at] || open[at - 1];
    location.hash = next ? `#/ticket/${next.id}` : "#/tickets";
  } else drawTabs();
}
function drawTabs() {
  if (!ui) return;
  ui.tabs.hidden = !open.length;
  clear(ui.tabs, open.map((t) => {
    const on = location.hash === `#/ticket/${t.id}`;
    const el = h("div", { class: on ? "on" : null },
      h("a", { href: `#/ticket/${t.id}`, "aria-current": on ? "page" : null, title: `${t.number} ${t.title}`, text: t.title }),
      h("button", { class: "icon-btn", type: "button", title: "Close", "aria-label": `Close ${t.number}`, onclick: () => closeTab(t.id) }, icon("close")));
    el.addEventListener("auxclick", (ev) => { if (ev.button === 1) { ev.preventDefault(); closeTab(t.id); } });
    if (on) requestAnimationFrame(() => el.scrollIntoView({ inline: "nearest", block: "nearest" }));
    return el;
  }));
}

// The left side ------------------------------------------------------------------------------------------------------

function drawRail() {
  if (!ui) return;
  const { section, query } = where();
  const here = section === "tickets" && location.hash.startsWith("#/tickets") ? normal(query) : null;
  const c = S.counts || { queues: {} };
  const line = (name, q, n, { late = false, color } = {}) => h("a", { href: `#/tickets?${q}`, class: color === undefined ? null : "has-dot",
    "aria-current": here === normal(q) ? "page" : null }, color === undefined ? null : dot(color),
  h("span", { class: "label", text: name }), n ? h("span", { class: late ? "count late" : "count", text: n }) : null);
  clear(ui.nav, SECTIONS.filter(allowed).map((s) => {
    const inside = section === s.key;
    // Not when one of the lists under it is the page: then that one is marked
    const current = inside && (s.key !== "tickets" || !here);
    return [h("a", { href: `#/${s.key}`, "aria-current": current ? "page" : null }, icon(s.icon), h("span", { class: "label", text: s.name }),
      s.key === "tickets" && c.open ? h("span", { class: "count", text: c.open }) : null),
    s.key === "tickets" && inside ? h("div", { class: "lists" },
      LISTS.map((l) => line(l.name, l.query, c[l.count], { late: l.key === "overdue" })),
      [...S.meta.queues].sort((a, b) => b.mine - a.mine || a.name.localeCompare(b.name)).map((q) => line(q.name, `queue=${q.id}`, c.queues[q.id], { color: q.color })),
      savedViews().map((v) => line(v.name, v.query, 0))) : null];
  }));
  clear(ui.foot, h("a", { href: "#/settings", "aria-current": section === "settings" ? "page" : null }, icon("settings"), h("span", { class: "label", text: "Settings" })),
    h("button", { class: "railbtn", type: "button", "aria-haspopup": "true", onclick: (ev) => accountMenu(ev.currentTarget) },
      h("span", { class: "avatar", "aria-hidden": "true", text: initials(me.display_name || me.username) }), h("span", { class: "label", text: me.display_name || me.username })));
}
const accountMenu = (btn) => menu(btn, [
  { label: "My account", icon: "person", run: () => { location.hash = "#/settings/account"; } },
  { label: "Look", icon: "palette", run: () => { location.hash = "#/settings/look"; } },
  { label: "Settings", icon: "settings", run: () => { location.hash = "#/settings"; } },
  { label: "Sign out", icon: "logout", run: signOut }]);

// The top --------------------------------------------------------------------------------------------------------------

function drawTimer() {
  if (!ui) return;
  const t = S.timer;
  ui.earth.hidden = !t;
  ui.timer.hidden = !t;
  if (!t) return;
  const minutes = Math.max(0, (Date.now() - new Date(t.started_at)) / 6e4);
  const what = t.ticket_title || t.site || "Timer running";
  clear(ui.timer, h("a", { href: t.ticket_id ? `#/ticket/${t.ticket_id}` : "#/time", title: `Running since ${new Date(t.started_at).toLocaleTimeString()}` },
    h("b", { text: duration(Math.floor(minutes)) }), h("span", { text: what })),
  h("button", { class: "btn small", type: "button", "aria-label": "Stop the timer", onclick: (ev) => act(ev.currentTarget, async () => {
    const r = await api("POST", "/api/time/timer/stop");
    toast(r.stopped ? `Logged ${duration(r.stopped.minutes)}.` : "The timer was stopped already.");
    await loadTimer();
    reload();
  }) }, icon("stop"), h("span", { class: "word", text: "Stop" })));
}
async function loadTimer() {
  if (!can("time.track")) return;
  S.timer = (await api("GET", "/api/time/timer")).running;
  drawTimer();
}
async function loadCounts() {
  const [counts, inbox] = await Promise.all([can("tickets.view") ? api("GET", "/api/tickets/counts") : null, api("GET", "/api/inbox/count")]);
  S.counts = counts;
  S.unread = inbox.unread;
  if (!ui) return;
  drawRail();
  ui.pip.hidden = !S.unread;
  ui.pip.textContent = S.unread > 99 ? "99+" : S.unread;
  ui.bell.setAttribute("aria-label", S.unread ? `Inbox, ${S.unread} unread` : "Inbox");
}

async function openInbox(btn) {
  const box = h("div", {}, h("p", { class: "loading", text: "Loading…" }));
  const p = popover(btn, box, { panel: true, label: "Inbox" });
  try {
    const list = await api("GET", "/api/inbox?limit=50");
    clear(box, h("header", {}, h("h2", { text: "Inbox" }), list.some((n) => !n.read) ? h("button", { class: "btn text small", type: "button", text: "Mark all read",
      onclick: (ev) => act(ev.currentTarget, async () => { await api("POST", "/api/inbox/read", { all: true }); p.close(); await loadCounts(); }) }) : null),
    list.length ? list.map((n) => {
      const inside = [dot(), h("span", { class: "grow" }, h("span", { class: "title", text: n.title }), n.body ? h("span", { class: "sub muted", text: ` ${n.body.slice(0, 160)}` }) : null,
        h("span", { class: "muted small", text: ` ${ago(n.created_at)}` }))];
      return n.ticket_id ? h("a", { class: n.read ? "line" : "line unread", href: `#/ticket/${n.ticket_id}`, onclick: () => p.close() }, inside) : h("div", { class: n.read ? "line" : "line unread" }, inside);
    }) : empty("Nothing here yet", "Tickets sent to you, mentions and changes on tickets you follow show up here."));
    p.place();
  } catch (e) { p.close(); showError(e); }
}

/** Search over everything: results while typing, Enter opens the first. */
function searchBox() {
  const input = h("input", { type: "search", placeholder: "Search tickets, sites and items", "aria-label": "Search everything", autocomplete: "off" });
  const box = h("div", { class: "find" }, icon("search"), input);
  let pop = null;
  let list = null;
  let run = 0;
  const close = () => { if (pop) { pop.close(); pop = null; } };
  const links = () => (list ? [...list.querySelectorAll("a")] : []);
  const look2 = async () => {
    const text = input.value.trim();
    const mine = ++run;
    if (text.length < 2) { close(); return; }
    const q = encodeURIComponent(text);
    const none = () => [];
    const [tickets, sites, items] = await Promise.all([can("tickets.view") ? api("GET", `/api/tickets?limit=6&q=${q}`).catch(none) : [],
      can("sites.view") ? api("GET", `/api/sites?q=${q}`).catch(none) : [], can("inventory.view") ? api("GET", `/api/items?limit=6&q=${q}`).catch(none) : []]);
    if (mine !== run || document.activeElement !== input) return;
    const row = (href, title, sub, color) => h("a", { class: "opt", href, onclick: () => { input.value = ""; close(); } }, color === undefined ? null : dot(color),
      h("span", { class: "grow" }, title, sub ? h("span", { class: "sub", text: sub }) : null));
    const part = (name, rows) => rows.length ? [h("div", { class: "group", text: name }), rows] : null;
    if (!list) list = h("div", {});
    clear(list, part("Tickets", tickets.map((t) => row(`#/ticket/${t.id}`, t.title, [t.number, t.site && t.site.name].filter(Boolean).join(", "), statusDef(t.status).color))),
      part("Sites", sites.slice(0, 5).map((s) => row(`#/site/${s.id}`, s.name, s.address.replace(/\n+/g, ", ")))),
      part("Inventory", items.map((i) => row(`#/item/${i.id}`, i.name, i.serial ? `Serial ${i.serial}` : [i.manufacturer, i.model].filter(Boolean).join(" ")))),
      tickets.length === 6 ? row(`#/tickets?status=any&q=${q}`, `All tickets with "${text}"`) : null,
      !tickets.length && !sites.length && !items.length ? h("p", { class: "muted small", text: "Nothing found." }) : null);
    if (!pop) {
      pop = popover(box, list, { onClose: () => { pop = null; list = null; } });
      pop.el.style.width = `${box.offsetWidth}px`;
      pop.el.style.maxWidth = "none";
    }
    pop.place();
  };
  let wait = 0;
  input.addEventListener("input", () => { clearTimeout(wait); wait = setTimeout(() => look2().catch(showError), 180); });
  box.addEventListener("keydown", (ev) => {
    if (ev.key === "Escape") { input.value = ""; close(); }
  });
  input.addEventListener("keydown", async (ev) => {
    if (ev.key === "ArrowDown" && links()[0]) { ev.preventDefault(); links()[0].focus(); }
    if (ev.key === "Enter") {
      clearTimeout(wait);
      await look2().catch(showError);
      if (links()[0]) links()[0].click();
    }
  });
  document.addEventListener("keydown", (ev) => {
    if (ev.defaultPrevented || !list || !list.contains(document.activeElement) || !["ArrowDown", "ArrowUp"].includes(ev.key)) return;
    ev.preventDefault();
    const all = links();
    const at = all.indexOf(document.activeElement) + (ev.key === "ArrowDown" ? 1 : -1);
    if (at < 0) input.focus(); else if (all[at]) all[at].focus();
  });
  return { box, input };
}

// Which page ------------------------------------------------------------------------------------------------------------------

function where() {
  const [path, query = ""] = location.hash.replace(/^#\/?/, "").split("?");
  const [first, second] = path.split("/");
  if (RECORDS[first] && second) return { section: RECORDS[first][0], record: first, id: second, query };
  if (first === "settings") return { section: "settings", sub: second, query };
  return { section: first, query };
}

async function draw({ keep = false } = {}) {
  if (!ui) return;
  const w = where();
  const section = SECTIONS.find((s) => s.key === w.section);
  if (w.section !== "settings" && (!section || !allowed(section))) {
    const first = SECTIONS.find(allowed);
    history.replaceState(null, "", `#/${first.key}`);
    return draw();
  }
  stopPage();
  const spot = keep ? ui.main.scrollTop : 0;
  drawRail();
  drawTabs();
  // A new element for each page, so a slow answer for the last one has nothing left to draw in
  const main = h("main", { id: "main", tabindex: "-1" });
  const old = ui.main;
  if (!keep) clear(main, h("p", { class: "loading", text: "Loading…" }));
  else main.append(...old.childNodes);
  old.replaceWith(main);
  ui.main = main;
  document.title = `${w.section === "settings" ? "Settings" : section.name} · WireTrack`;
  try {
    const params = new URLSearchParams(w.query);
    if (w.record) {
      await RECORDS[w.record][1](main, w.id, params);
      const title = main.querySelector("h1");
      if (title && ui && ui.main === main) document.title = `${title.textContent} · WireTrack`;
    } else if (w.section === "settings") await pageSettings(main, w.sub);
    else await section.open(main, params);
    main.scrollTop = spot;
  } catch (e) {
    if (e.handled || !ui || ui.main !== main) return;
    clear(main, [404, 422].includes(e.status) && w.record ? empty(`This ${w.record} isn't there`, "It may have been deleted, or it isn't one you can see.",
      h("a", { class: "btn", href: `#/${w.section}`, text: `Go to ${section.name.toLowerCase()}` }))
      : [h("div", { class: "notice error", text: e.message }), h("button", { class: "btn", type: "button", text: "Try again", onclick: () => draw() })]);
    if ([404, 422].includes(e.status) && w.record === "ticket") { open = open.filter((t) => t.id !== w.id); saveTabs(); drawTabs(); }
    if (!e.status && e.status !== 0) console.error(e);
  }
}

async function pageSettings(main, key) {
  const list = SETTINGS.filter(allowed);
  const now = list.find((s) => s.key === key) || list[0];
  const pane = h("div", { class: "pane" }, h("p", { class: "loading", text: "Loading…" }));
  clear(main, h("div", { class: "settings" }, h("nav", { "aria-label": "Settings" }, list.map((s) =>
    h("a", { href: `#/settings/${s.key}`, "aria-current": s === now ? "page" : null, text: s.name }))), pane));
  try {
    await now.open(pane);
  } catch (e) {
    if (!e.handled) clear(pane, h("div", { class: "notice error", text: e.message }));
  }
}

async function pageLook(main) {
  const l = look();
  const set = async (changes) => {
    try {
      await savePref("look", { ...(S.prefs.look || {}), ...changes });
      applyLook();
      reload();
    } catch (e) { showError(e); }
  };
  const pick = (options, value, key) => h("div", { class: "swatches" }, options.map(([v, label, color]) => {
    const sw = color ? h("span", { class: "swatch" }) : null;
    if (sw) sw.style.background = color;
    return h("button", { type: "button", "aria-pressed": String(value === v), onclick: () => set({ [key]: v }) }, sw, label);
  }));
  const custom = h("input", { type: "color", value: l.primary, "aria-label": "Your own colour" });
  custom.addEventListener("change", () => set({ palette: "custom", primary: custom.value.toUpperCase() }));
  clear(main, pageHead("Look"), h("p", { class: "muted", text: "These go with your account, so the phone app uses them too." }),
    h("section", { class: "block" }, h("h2", { text: "Light or dark" }), pick([["auto", "Like this computer"], ["light", "Light"], ["dark", "Dark"]], l.theme, "theme")),
    h("section", { class: "block" }, h("h2", { text: "Colour" }), pick(PALETTES, l.palette, "palette"),
      h("label", { class: "check gap-top" }, custom, h("span", {}, "Your own colour", h("span", { class: "hint", text: l.palette === "custom" ? `In use: ${l.primary}` : "It's made lighter or darker where needed to stay readable." })))),
    h("section", { class: "block" }, h("h2", { text: "Text size" }), pick([[0.85, "Small"], [1, "Normal"], [1.15, "Large"], [1.3, "Larger"]], [0.85, 1, 1.15, 1.3].reduce((a, b) =>
      (Math.abs(b - l.textScale) < Math.abs(a - l.textScale) ? b : a)), "textScale")),
    S.prefs.look ? h("button", { class: "btn", type: "button", text: "Back to the standard look", onclick: async () => {
      try { await savePref("look", null); applyLook(); reload(); } catch (e) { showError(e); }
    } }) : null);
}

// Starting and stopping ----------------------------------------------------------------------------------------------------------

async function ready() {
  const [prefs, meta, people] = await Promise.all([api("GET", "/api/me/prefs"), api("GET", "/api/meta"), can("tickets.view") ? api("GET", "/api/people").catch(() => []) : []]);
  Object.assign(S, { prefs: prefs.prefs, defaultLook: prefs.default_look, meta, people, sites: null });
  applyLook();
  loadTabs();
  const find = searchBox();
  const nav = h("nav", { "aria-label": "Sections" });
  const foot = h("div", { class: "foot" });
  const pip = h("span", { class: "pip", hidden: true });
  const bell = h("button", { class: "icon-btn bell", type: "button", title: "Inbox", "aria-label": "Inbox", "aria-haspopup": "true", onclick: (ev) => openInbox(ev.currentTarget) }, icon("notifications"), pip);
  const timer = h("div", { class: "timer", hidden: true });
  const earth = h("div", { class: "earth", hidden: true });
  const main = h("main", { id: "main", tabindex: "-1" });
  const tabs = h("div", { class: "tabs", role: "navigation", "aria-label": "Open tickets", hidden: true });
  ui = { nav, foot, pip, bell, timer, earth, main, tabs, find: find.input };
  clear($app, h("div", { class: "shell" }, h("div", { class: "rail" }, h("div", { class: "brand" }, h("img", { src: "/assets/icon.svg", alt: "" }), "WireTrack"), nav, foot),
    h("div", { class: "stage" }, earth, h("div", { class: "topbar" }, find.box, h("span", { class: "push" }), timer, bell,
      h("button", { class: "icon-btn only-narrow", type: "button", "aria-label": "Account and settings", onclick: (ev) => accountMenu(ev.currentTarget) }, icon("person"))), tabs, main)));
  if (location.pathname !== "/") history.replaceState(null, "", location.pathname.startsWith("/admin") ? "/#/settings/people" : "/");
  clearInterval(polling);
  polling = setInterval(() => { if (!document.hidden && ui) { loadCounts().catch(() => {}); loadTimer().catch(() => {}); } }, 30000);
  loadCounts().catch(() => {});
  loadTimer().catch(() => {});
  await draw();
}

hooks.ready = () => ready().catch((e) => {
  if (!e.handled) clear($app, h("div", { class: "center-card" }, h("div", { class: "notice error", text: e.message }), h("button", { class: "btn", type: "button", text: "Try again", onclick: () => location.reload() })));
  if (!e.status) console.error(e);
});
hooks.gone = () => {
  clearInterval(polling);
  ui = null;
  forgetPictures();
  Object.assign(S, { counts: null, timer: null, unread: 0, sites: null, people: [], prefs: {} });
};
page.reload = () => draw({ keep: true });

window.addEventListener("hashchange", () => {
  document.querySelectorAll("dialog").forEach((d) => d.close());
  draw().then(() => { if (ui && document.activeElement === document.body) ui.main.focus({ preventScroll: true }); });
});
window.addEventListener("wt:opened", (ev) => openedTicket(ev.detail));
window.addEventListener("wt:closed", (ev) => { open = open.filter((t) => t.id !== ev.detail); saveTabs(); drawTabs(); });
window.addEventListener("wt:timer", () => loadTimer().catch(() => {}));
window.addEventListener("wt:counts", () => loadCounts().catch(() => {}));
window.addEventListener("wt:views", () => { drawRail(); reload(); });
document.addEventListener("visibilitychange", () => {
  if (!document.hidden && ui) { loadCounts().catch(() => {}); loadTimer().catch(() => {}); }
  // Someone changed the look on their phone meanwhile
  if (!document.hidden && ui) api("GET", "/api/me/prefs").then((r) => { S.prefs = r.prefs; S.defaultLook = r.default_look; applyLook(); }, () => {});
});
document.addEventListener("keydown", (ev) => {
  if (!ui || ev.ctrlKey || ev.metaKey || ev.altKey || document.querySelector("dialog, .pop")) return;
  if (ev.target.closest("input, textarea, select, [contenteditable]")) return;
  if (ev.key === "/") { ev.preventDefault(); ui.find.focus(); }
  if (ev.key === "n" && can("tickets.create")) { ev.preventDefault(); newTicket().catch(showError); }
});

start();
