/* What the desktop pages have in common: the things they all look up (statuses, people, the look), how a status, a
 * date or a length of time is written, menus to pick from, and photos behind the sign-in.
 */

import { api, clear, h, icon, showError, toast } from "./core.js";

export const S = {
  meta: { statuses: [], priorities: [], queues: [], workflow: { statuses: {}, bypass: true } },
  people: [], counts: null, sites: null, timer: null, unread: 0,
  prefs: {}, defaultLook: {}, version: "",
};

// Words and dates ------------------------------------------------------------------------------

export const PRIORITIES = [["urgent", "Urgent"], ["high", "High"], ["normal", "Normal"], ["low", "Low"]];
export const priorityLabel = (k) => (PRIORITIES.find((p) => p[0] === k) || [k, k])[1];

const pad = (n) => String(n).padStart(2, "0");
export const isoDay = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
/** "2026-12-29" as a local day; new Date() would read it as UTC and land on the day before. */
export const parseDay = (s) => { const [y, m, d] = s.split("-").map(Number); return new Date(y, m - 1, d); };
export const addDays = (d, n) => new Date(d.getFullYear(), d.getMonth(), d.getDate() + n);
export const monday = (d) => addDays(d, -((d.getDay() + 6) % 7));
export const clock = (v) => { const d = new Date(v); return `${pad(d.getHours())}:${pad(d.getMinutes())}`; };
const fmt = (d, options) => d.toLocaleDateString(undefined, options);

export function dayName(iso, { long = false } = {}) {
  const d = typeof iso === "string" ? parseDay(iso) : iso;
  const today = parseDay(isoDay(new Date()));
  const off = Math.round((d - today) / 864e5);
  if (off === 0) return "Today";
  if (off === 1) return "Tomorrow";
  if (off === -1) return "Yesterday";
  const year = d.getFullYear() === today.getFullYear() ? {} : { year: "numeric" };
  return fmt(d, { weekday: long ? "long" : "short", day: "numeric", month: long ? "long" : "short", ...year });
}

export const dueText = (t) => t.due_date ? dayName(t.due_date) + (t.due_time ? ` ${t.due_time}` : "") : "";

export function ago(value) {
  const d = new Date(value);
  const min = Math.floor((Date.now() - d) / 6e4);
  if (min < 1) return "Just now";
  if (min < 60) return `${min} min ago`;
  if (isoDay(d) === isoDay(new Date())) return clock(d);
  const name = dayName(isoDay(d));
  return name === "Yesterday" ? `Yesterday ${clock(d)}` : name;
}

export function when(value) {
  const d = new Date(value);
  return `${dayName(isoDay(d))} ${clock(d)}`;
}

/** The same way the phone writes it: 45m, 2h, 1h 30m. */
export function duration(minutes) {
  const m = Math.max(0, Math.round(minutes));
  if (m < 60) return `${m}m`;
  return m % 60 ? `${Math.floor(m / 60)}h ${m % 60}m` : `${m / 60}h`;
}

export const plural = (n, one, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;
export const qty = (item) => `${Number(item.quantity.toFixed(3))} ${item.unit}`;

// Status, priority, due -------------------------------------------------------------------------

export function dot(color) {
  const el = h("span", { class: "dot", "aria-hidden": "true" });
  if (color) el.style.setProperty("--dot", color);
  return el;
}

export const statusDef = (key) => S.meta.statuses.find((x) => x.key === key) || { key, label: key, color: "", closed: false };
export function status(key) {
  const st = statusDef(key);
  return h("span", { class: "status" }, dot(st.color), h("span", { text: st.label }));
}

/** Only what stands out is marked: normal priority shows nothing. */
export function priority(key, { words = true } = {}) {
  if (key === "normal") return null;
  const name = key === "low" ? "keyboard_double_arrow_down" : "keyboard_double_arrow_up";
  return h("span", { class: `prio ${key}`, title: words ? null : `${priorityLabel(key)} priority` },
    icon(name, words ? null : `${priorityLabel(key)} priority`), words ? priorityLabel(key) : null);
}

export const due = (t) => t.due_date
  ? h("span", { class: t.overdue ? "late" : null, title: t.overdue ? "Overdue" : null, text: dueText(t) }) : null;

/** Why someone can't set this status, or null; the server has the last word. */
export function statusBlocked(t, key, roleId) {
  const wf = S.meta.workflow;
  if (wf.bypass || key === t.status) return null;
  const next = (wf.statuses[t.status] || {}).next || [];
  if (next.length && !next.includes(key)) return `Not from ${statusDef(t.status).label}`;
  const limits = wf.statuses[key] || {};
  const roles = limits.roles || [];
  const queues = limits.queues || [];
  if (!roles.length && !queues.length) return null;
  if (roles.includes(roleId) || S.meta.queues.some((q) => q.mine && queues.includes(q.id))) return null;
  const names = S.meta.queues.filter((q) => queues.includes(q.id)).map((q) => q.name);
  return names.length ? `Only ${names.join(" or ")}` : "Not for your role";
}
export const statusNeedsNote = (key) => !S.meta.workflow.bypass
  && ((S.meta.workflow.statuses[key] || {}).requires || []).includes("note");

// Menus --------------------------------------------------------------------------------------------

/** A panel under a button. Clicking elsewhere or Esc closes it, and the keyboard goes back to the button. */
export function popover(anchor, content, { panel = false, label = null, onClose } = {}) {
  const pop = h("div", { class: panel ? "pop panel" : "pop", popover: "auto", role: panel ? "dialog" : null,
    "aria-label": label }, content);
  // Inside an open dialog the rest of the page can't be used, so the menu has to live in it
  (anchor.closest("dialog") || document.body).append(pop);
  pop.addEventListener("toggle", (ev) => {
    if (ev.newState !== "closed") return;
    pop.remove();
    anchor.setAttribute("aria-expanded", "false");
    if (onClose) onClose();
  });
  pop.showPopover();
  anchor.setAttribute("aria-expanded", "true");
  const place = () => {
    const a = anchor.getBoundingClientRect();
    const p = pop.getBoundingClientRect();
    const below = a.bottom + 4 + p.height <= innerHeight - 8 || a.top < innerHeight - a.bottom;
    const top = below ? a.bottom + 4 : a.top - 4 - p.height;
    const left = a.left + p.width <= innerWidth - 8 ? a.left : a.right - p.width;
    pop.style.top = `${Math.max(8, Math.min(top, innerHeight - p.height - 8))}px`;
    pop.style.left = `${Math.max(8, left)}px`;
  };
  place();
  return { el: pop, close: () => { if (pop.isConnected) pop.hidePopover(); }, place };
}

function arrowKeys(box) {
  box.addEventListener("keydown", (ev) => {
    if (ev.key !== "ArrowDown" && ev.key !== "ArrowUp") return;
    const all = [...box.querySelectorAll("input[type=search], .opt:not([disabled])")];
    const at = all.indexOf(document.activeElement);
    const next = all[(at + (ev.key === "ArrowDown" ? 1 : -1) + all.length) % all.length];
    ev.preventDefault();
    if (next) next.focus();
  });
}

/** A menu of things to do. Items: {label, icon, danger, disabled, sub, run} or null for one that isn't there. */
export function menu(anchor, items) {
  const box = h("div", {});
  arrowKeys(box);
  const p = popover(anchor, box);
  clear(box, items.filter(Boolean).map((it) => h("button", { class: it.danger ? "opt danger" : "opt", type: "button",
    disabled: !!it.disabled, onclick: () => { p.close(); it.run(); } },
  it.icon ? icon(it.icon) : null,
  h("span", { class: "grow" }, it.label, it.sub ? h("span", { class: "sub", text: it.sub }) : null))));
  p.place();
  const first = box.querySelector(".opt:not([disabled])");
  if (first) first.focus();
  return p;
}

/**
 * Picks from a list under a button: options are {value, label, sub, color, disabled, group}.
 * multi: ticks several, handed over when the list closes. create: also takes what was typed.
 */
export function choose(anchor, { options, value = null, multi = false, create = null, placeholder = "Search", onPick }) {
  const chosen = new Set(multi ? value || [] : value === null ? [] : [value]);
  const before = [...chosen].sort().join();
  const list = h("div", {});
  const find = options.length > 8 || create ? h("input", { type: "search", placeholder, "aria-label": placeholder }) : null;
  const box = h("div", {}, find, list);
  arrowKeys(box);
  let p = null;
  const pick = (o) => {
    if (!multi) { p.close(); onPick(o.value, o); return; }
    if (chosen.has(o.value)) chosen.delete(o.value); else chosen.add(o.value);
    draw(o.value);
  };
  function draw(focus) {
    const text = find ? find.value.trim().toLowerCase() : "";
    const shown = options.filter((o) => !text || `${o.label} ${o.sub || ""}`.toLowerCase().includes(text)).slice(0, 200);
    const extra = create && text && !options.some((o) => o.label.toLowerCase() === text)
      ? [{ value: find.value.trim(), label: create(find.value.trim()), fresh: true }] : [];
    if (multi) {
      for (const v of chosen) if (!options.some((o) => o.value === v)) options.push({ value: v, label: v });
    }
    let group = null;
    clear(list, [...shown, ...extra].map((o) => {
      const head = o.group && o.group !== group ? h("div", { class: "group", text: o.group }) : null;
      group = o.group || group;
      const btn = h("button", { class: "opt", type: "button", disabled: !!o.disabled, "data-v": String(o.value),
        "aria-pressed": String(chosen.has(o.value)),
        onclick: () => { if (o.fresh && multi) { options.push({ value: o.value, label: o.value }); find.value = ""; } pick(o); } },
      o.color !== undefined ? dot(o.color) : null,
      h("span", { class: "grow" }, o.label, o.sub ? h("span", { class: "sub", text: o.sub }) : null),
      chosen.has(o.value) ? icon("check") : null);
      return [head, btn];
    }), shown.length || extra.length ? null : h("p", { class: "muted small", text: "Nothing found." }));
    if (focus !== undefined) {
      const again = [...list.querySelectorAll(".opt")].find((x) => x.dataset.v === String(focus));
      if (again) again.focus();
    }
    if (p) p.place();
  }
  draw();
  p = popover(anchor, box, { onClose: () => {
    if (multi && [...chosen].sort().join() !== before) onPick([...chosen]);
  } });
  if (find) {
    find.addEventListener("input", () => draw());
    find.addEventListener("keydown", (ev) => {
      if (ev.key !== "Enter") return;
      ev.preventDefault();
      const first = list.querySelector(".opt:not([disabled])");
      if (first) first.click();
    });
    find.focus();
  } else {
    (list.querySelector('.opt[aria-pressed="true"]') || list.querySelector(".opt:not([disabled])") || list).focus();
  }
  return p;
}

/** A form field that opens a list to pick from. Read what was picked from .value. */
export function chooser(label, { options, value = null, none = "None", multi = false, create, onChange, required = false }) {
  const text = h("span", { class: "value" });
  const btn = h("button", { class: "choose", type: "button", "aria-haspopup": "true" }, text, icon("arrow_drop_down"));
  const box = { value, el: null, set(v) { box.value = v; draw(); if (onChange) onChange(v); } };
  const name = (v, all) => (all.find((o) => o.value === v) || { label: String(v) }).label;
  async function draw() {
    const all = await (typeof options === "function" ? options() : options);
    const empty = multi ? !box.value || !box.value.length : box.value === null;
    text.textContent = empty ? none : multi ? box.value.map((v) => name(v, all)).join(", ") : name(box.value, all);
    text.classList.toggle("muted", empty);
  }
  btn.addEventListener("click", async () => {
    try {
      const all = await (typeof options === "function" ? options() : options);
      const list = multi || required ? all : [{ value: null, label: none }, ...all];
      choose(btn, { options: [...list], value: box.value, multi, create, onPick: (v) => box.set(v) });
    } catch (e) { showError(e); }
  });
  box.el = h("div", { class: "field" }, h("span", { class: "field-label", text: label }), btn);
  btn.setAttribute("aria-label", label);
  draw().catch(showError);
  return box;
}

// Lists to choose from -------------------------------------------------------------------------------

export const peopleOptions = () => S.people.map((p) => ({ value: p.id, label: p.name }));
export const queueOptions = () => S.meta.queues.map((q) => ({ value: q.id, label: q.name, color: q.color }));
export const priorityOptions = () => PRIORITIES.map(([value, label]) => ({ value, label }));
export const statusOptions = () => S.meta.statuses.map((x) => ({ value: x.key, label: x.label, color: x.color }));
export async function siteOptions() {
  if (!S.sites) S.sites = await api("GET", "/api/sites");
  return S.sites.map((x) => ({ value: x.id, label: x.name, sub: x.address.split("\n")[0] || null }));
}
export async function ticketOptions(filter = "open=true") {
  const list = await api("GET", `/api/tickets?limit=300&${filter}`);
  return list.map((t) => ({ value: t.id, label: t.title, sub: [t.number, t.site && t.site.name].filter(Boolean).join(", ") }));
}
export const tagOptions = async () => (await api("GET", "/api/tickets/tags")).map((t) => ({ value: t, label: t }));

// Photos and files, which need the sign-in ------------------------------------------------------------

const pictures = new Map();
export function mediaUrl(id, what, rev = 0) {
  const key = `${id}/${what}?r=${rev}`;
  if (!pictures.has(key)) {
    const p = api("GET", `/api/media/${key}`, undefined, { blob: true }).then((b) => URL.createObjectURL(b));
    p.catch(() => pictures.delete(key));
    pictures.set(key, p);
    if (pictures.size > 300) {
      const [old, url] = pictures.entries().next().value;
      pictures.delete(old);
      url.then((u) => URL.revokeObjectURL(u), () => {});
    }
  }
  return pictures.get(key);
}
export function forgetPictures() {
  for (const p of pictures.values()) p.then((u) => URL.revokeObjectURL(u), () => {});
  pictures.clear();
}

export function picture(id, rev, attrs = {}) {
  const img = h("img", { alt: "", ...attrs });
  mediaUrl(id, "thumb", rev).then((u) => { img.src = u; }, () => { img.alt = "Photo not reachable"; });
  return img;
}

/** Opens a PDF or picture in a new tab, or saves anything else. */
export async function openFile(path, { name, save = false } = {}) {
  // The tab opens on the click itself; once the file has arrived a browser would block it as a pop-up
  const tab = save ? null : window.open("", "_blank");
  try {
    const blob = await api("GET", path, undefined, { blob: true });
    const url = URL.createObjectURL(blob);
    if (tab) {
      tab.opener = null;
      tab.location.replace(url);
    } else {
      const a = h("a", { href: url, download: name || "file" });
      document.body.append(a);
      a.click();
      a.remove();
    }
    setTimeout(() => URL.revokeObjectURL(url), 6e5);
  } catch (e) {
    if (tab) tab.close();
    throw e;
  }
}

export function pickFiles({ accept = "", multiple = true } = {}) {
  return new Promise((resolve) => {
    const input = h("input", { type: "file", accept, multiple });
    input.addEventListener("change", () => resolve([...input.files]));
    input.addEventListener("cancel", () => resolve([]));
    input.click();
  });
}

export async function upload(path, files, fields = {}) {
  let done = 0;
  for (const f of files) {
    if (files.length > 1) toast(`Uploading ${done + 1} of ${files.length}…`);
    const form = new FormData();
    form.append("file", f, f.name);
    for (const [k, v] of Object.entries(fields)) form.append(k, v);
    await api("POST", path, form);
    done++;
  }
  return done;
}

// Tables ------------------------------------------------------------------------------------------------

/** A row that opens something: clicking anywhere on it follows its link, the way the keyboard does. */
export function openRow(tr, href) {
  tr.dataset.open = "";
  tr.addEventListener("click", (ev) => {
    if (ev.target.closest("a, button, input, label") || String(getSelection())) return;
    if (ev.ctrlKey || ev.metaKey) window.open(href, "_blank"); else location.hash = href;
  });
  return tr;
}

export function empty(title, text, ...more) {
  return h("div", { class: "empty" }, h("b", { text: title }), text, more.length ? h("div", { class: "actions" }, more) : null);
}

export function tabset(tabs, current, onPick, ...extra) {
  return h("div", { class: "switch", role: "tablist" }, tabs.filter(Boolean).map(([key, label, n]) =>
    h("button", { type: "button", role: "tab", "aria-selected": String(key === current), onclick: () => onPick(key) },
      label, n ? h("span", { class: "n", text: n }) : null)), extra);
}

// The look and other personal choices, shared with the phone app ------------------------------------------

export const PALETTES = [["earth", "Earth wire", "#0B6B46"], ["amber", "Amber", "#8A5A00"], ["ocean", "Ocean", "#1565C0"],
  ["forest", "Forest", "#2E7D32"], ["slate", "Slate", "#455A64"], ["berry", "Berry", "#8E244D"],
  ["contrast", "Black and white", "#000000"]];

const rgb = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
const hex = (c) => `#${c.map((v) => pad(Math.round(v).toString(16))).join("")}`;
const mix = (a, b, t) => a.map((v, i) => v + (b[i] - v) * t);
function light(c) {
  const [r, g, b] = c.map((v) => { v /= 255; return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}
const contrast = (a, b) => {
  const [x, y] = [light(a), light(b)].sort((p, q) => q - p);
  return (x + 0.05) / (y + 0.05);
};
/** Moves a colour towards black or white until text in it can be read on the background. */
function readable(c, on, towards) {
  for (let t = 0; t <= 1; t += 0.05) {
    const m = mix(c, towards, t);
    if (contrast(m, on) >= 5) return m;
  }
  return towards;
}

export const look = () => ({ theme: "auto", palette: "earth", primary: "#0B6B46", textScale: 1, ...S.defaultLook,
  ...(S.prefs.look || {}) });

export function applyLook() {
  const l = look();
  const root = document.documentElement;
  if (l.theme === "light" || l.theme === "dark") root.dataset.theme = l.theme; else delete root.dataset.theme;
  root.style.setProperty("--text-scale", Math.min(1.5, Math.max(0.85, l.textScale || 1)));
  const names = ["--accent-light", "--accent-dark", "--on-accent-light", "--on-accent-dark", "--shell-light", "--shell-dark"];
  const seed = l.palette === "custom" ? l.primary : (PALETTES.find((p) => p[0] === l.palette) || PALETTES[0])[2];
  if (seed === PALETTES[0][2] || !/^#[0-9a-f]{6}$/i.test(seed)) {
    names.forEach((n) => root.style.removeProperty(n)); // the colours in app.css
    return;
  }
  const white = [255, 255, 255];
  const black = [0, 0, 0];
  const onLight = readable(rgb(seed), white, black);
  const onDark = readable(rgb(seed), [16, 22, 20], white);
  const values = [onLight, onDark, white, mix(onDark, black, 0.82), mix(readable(rgb(seed), white, black), black, 0.5),
    mix(rgb(seed), black, 0.8)];
  names.forEach((n, i) => root.style.setProperty(n, hex(values[i])));
}

/** Changes one personal choice. The server keeps them as one piece and the phone writes to it too, so what's there
 * is fetched first and only this changes. */
export async function savePref(key, value) {
  const now = (await api("GET", "/api/me/prefs")).prefs;
  const next = { ...now };
  if (value === null) delete next[key]; else next[key] = value;
  S.prefs = (await api("PUT", "/api/me/prefs", { prefs: next })).prefs;
}
