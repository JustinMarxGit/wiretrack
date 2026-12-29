/* The ticket list: filters that live in the address (so Back, bookmarks and saved views all work), and changing
 * several tickets at once. Also the form for a new ticket. */

import { api, can, clear, field, formError, h, icon, later, me, onSubmit, openDialog, pageGen, showError, toast }
  from "./core.js";
import { S, choose, chooser, due, ago, empty, openRow, peopleOptions, plural, priority, priorityLabel, priorityOptions,
  queueOptions, savePref, siteOptions, status, statusDef, statusOptions, tagOptions } from "./ui.js";

const PAGE = 100;

/** The lists everyone has, in the same order and words as on the phone. */
export const LISTS = [
  { key: "mine", name: "My tickets", query: "assignee=me", count: "mine" },
  { key: "unassigned", name: "Unassigned", query: "assignee=none", count: "unassigned" },
  { key: "today", name: "Due today", query: "due=today", count: "today" },
  { key: "overdue", name: "Overdue", query: "due=overdue", count: "overdue" },
];
const FILTERS = ["q", "status", "assignee", "queue", "priority", "site", "due", "tag"];

/** The same filters always make the same text, so a list can be recognised by it. */
export function normal(query) {
  const q = new URLSearchParams(query);
  const out = new URLSearchParams();
  for (const k of FILTERS) if (q.get(k)) out.set(k, q.get(k));
  return out.toString();
}
const queryOf = (view) => normal(new URLSearchParams(view.filters || {}));
export const savedViews = () => (S.prefs.ticket_views || []).filter((v) => v && v.name)
  .map((v) => ({ name: v.name, query: queryOf(v) }));

const DUE = [["overdue", "Overdue"], ["today", "Today"], ["week", "Next 7 days"]];
const PEOPLE_EXTRA = [{ value: "me", label: "Me" }, { value: "none", label: "Nobody" },
  { value: "sent", label: "Sent to me" }, { value: "following", label: "I follow" }];

function apiQuery(q, offset) {
  const out = new URLSearchParams({ limit: PAGE, offset, sort: q.get("sort") || "updated" });
  const st = q.get("status");
  if (!st && !q.get("due")) out.set("open", "true");
  else if (st === "closed") out.set("open", "false");
  else if (st && st !== "any") out.set("status", st);
  const who = q.get("assignee");
  if (who === "sent") out.set("sent_to_me", "true");
  else if (who === "following") out.set("following", "true");
  else if (who) out.set("assignee", who);
  if (q.get("site")) out.set("site_id", q.get("site"));
  for (const k of ["queue", "priority", "due", "tag", "q"]) if (q.get(k)) out.set(k, q.get(k));
  return out;
}

const COLUMNS = [
  { key: "number", label: "Number", sort: "number" },
  { key: "title", label: "Title", fixed: true },
  { key: "status", label: "Status" },
  { key: "site", label: "Site" },
  { key: "assignee", label: "Assigned to" },
  { key: "queue", label: "Queue", wide: true },
  { key: "due", label: "Due", sort: "due" },
  { key: "updated", label: "Changed", sort: "updated", wide: true },
  { key: "priority", label: "Priority", sort: "priority", off: true },
  { key: "tags", label: "Tags", off: true },
  { key: "opened", label: "Opened", sort: "created", off: true },
  { key: "by", label: "Opened by", off: true },
];
const shownColumns = () => {
  const own = S.prefs.ticket_columns;
  return COLUMNS.filter((c) => c.fixed || (Array.isArray(own) ? own.includes(c.key) : !c.off));
};

function cell(t, key) {
  switch (key) {
    case "number": return h("td", { class: "fit muted num", text: t.number });
    case "title": return h("td", { class: "main" }, priority(t.priority, { words: false }),
      h("a", { href: `#/ticket/${t.id}`, text: t.title }),
      shownColumns().some((c) => c.key === "tags") ? null : t.tags.map((x) => h("span", { class: "tag", text: `#${x}` })));
    case "status": return h("td", { class: "fit" }, status(t.status));
    case "site": return h("td", { class: "clip", title: t.site && t.site.name, text: t.site ? t.site.name : "" });
    case "assignee": return h("td", { class: t.assignee ? "clip" : "clip muted", text: t.assignee ? t.assignee.name : "Nobody" });
    case "queue": return h("td", { class: "clip wide extra", text: t.queue ? t.queue.name : "" });
    case "due": return h("td", { class: "fit" }, due(t));
    case "updated": return h("td", { class: "fit muted wide extra", text: ago(t.updated_at) });
    case "priority": return h("td", { class: "extra" }, priority(t.priority) || h("span", { class: "muted", text: "Normal" }));
    case "tags": return h("td", { class: "extra muted", text: t.tags.map((x) => `#${x}`).join(" ") });
    case "opened": return h("td", { class: "fit muted extra", text: ago(t.created_at) });
    case "by": return h("td", { class: "extra", text: t.created_by });
    default: return h("td", {});
  }
}

/** The table on its own, also used on a site's page. */
export function ticketTable(tickets, { columns = shownColumns(), sort, onSort, selected, onSelect } = {}) {
  const boxes = [];
  const all = selected ? h("input", { type: "checkbox", "aria-label": "Select all tickets shown" }) : null;
  const head = h("tr", {}, all ? h("th", { class: "tick" }, all) : null, columns.map((c) => {
    const active = sort && sort === c.sort;
    const text = c.sort && onSort ? h("button", { type: "button", title: `Sort by ${c.label.toLowerCase()}`,
      onclick: () => onSort(c.sort) }, c.label, active ? icon("arrow_drop_down") : null) : c.label;
    return h("th", { scope: "col", class: c.wide ? "wide" : null,
      "aria-sort": active ? (c.sort === "due" ? "ascending" : "descending") : null }, text);
  }));
  const body = tickets.map((t) => {
    const tr = h("tr", {});
    if (selected) {
      const box = h("input", { type: "checkbox", checked: selected.has(t.id), "aria-label": `Select ${t.number}` });
      const mark = () => { box.checked = selected.has(t.id); tr.classList.toggle("chosen", box.checked); };
      boxes.push(mark);
      box.addEventListener("click", (ev) => {
        if (box.checked) selected.set(t.id, t); else selected.delete(t.id);
        // Shift ticks everything between the last one and this one
        const at = tickets.indexOf(t);
        if (ev.shiftKey && onSelect.last !== undefined) {
          const [a, b] = [Math.min(at, onSelect.last), Math.max(at, onSelect.last)];
          for (const x of tickets.slice(a, b + 1)) if (box.checked) selected.set(x.id, x); else selected.delete(x.id);
        }
        onSelect.last = at;
        refresh();
        onSelect();
      });
      mark();
      tr.append(h("td", { class: "tick" }, box));
    }
    tr.append(...columns.map((c) => cell(t, c.key)));
    return openRow(tr, `#/ticket/${t.id}`);
  });
  const refresh = () => {
    boxes.forEach((mark) => mark());
    if (!all) return;
    const n = tickets.filter((t) => selected.has(t.id)).length;
    all.checked = n > 0 && n === tickets.length;
    all.indeterminate = n > 0 && n < tickets.length;
  };
  if (all) {
    all.addEventListener("change", () => {
      for (const t of tickets) if (all.checked) selected.set(t.id, t); else selected.delete(t.id);
      refresh();
      onSelect();
    });
    refresh();
  }
  return h("table", { class: "rows stack" }, h("thead", {}, head), h("tbody", {}, body));
}

/** A filter: says what it's set to, opens a list to pick from, and has "Any" at the top to clear it. */
export function filterButton(label, text, open) {
  const btn = h("button", { class: text ? "filter on" : "filter", type: "button", "aria-haspopup": "true" },
    h("span", { class: "t", text: text ? `${label}: ${text}` : label }), icon("arrow_drop_down"));
  btn.addEventListener("click", () => Promise.resolve(open(btn)).catch(showError));
  return btn;
}

export async function pageTickets(main, params) {
  const gen = pageGen;
  const q = params;
  const here = normal(q);
  const go = (changes) => {
    const next = new URLSearchParams(q);
    for (const [k, v] of Object.entries(changes)) if (v) next.set(k, v); else next.delete(k);
    location.hash = `#/tickets${String(next) ? `?${next}` : ""}`;
  };
  const list = LISTS.find((l) => normal(l.query) === here);
  const view = savedViews().find((v) => v.query === here);
  const queue = q.get("queue") && here === normal(`queue=${q.get("queue")}`)
    ? S.meta.queues.find((x) => x.id === q.get("queue")) : null;
  const title = list ? list.name : view ? view.name : queue ? queue.name : here ? "Tickets" : "All open tickets";

  const selected = new Map();
  const tally = h("span", { class: "tally" });
  const bar = h("div", {});
  const box = h("div", { class: "scroll" }, h("p", { class: "loading", text: "Loading…" }));
  const headline = h("div", { class: "page-head" }, h("h1", {}, title, tally),
    can("tickets.create") ? h("button", { class: "btn primary", type: "button", onclick: () => newTicket() },
      icon("add"), "New ticket") : null);
  main.classList.add("fixed");
  clear(main, headline, bar, box);

  let tickets = [];
  let more = false;
  const siteName = q.get("site") ? ((await siteOptions().catch(() => [])).find((x) => x.value === q.get("site")) || {}).label
    : null;
  if (gen !== pageGen) return;

  function filters() {
    const st = q.get("status");
    const stText = !st ? null : st === "closed" ? "Closed" : st === "any" ? "Open and closed"
      : st.split(",").map((k) => statusDef(k).label).join(", ");
    const who = q.get("assignee");
    const whoText = who && ([...PEOPLE_EXTRA, ...peopleOptions()].find((o) => o.value === who) || { label: "?" }).label;
    const qu = q.get("queue");
    const quText = qu && (qu === "mine" ? "My queues" : qu === "none" ? "None"
      : (S.meta.queues.find((x) => x.id === qu) || { name: "?" }).name);
    const pr = q.get("priority");
    const any = (label = "Any") => ({ value: null, label });
    const search = h("input", { type: "search", value: q.get("q") || "", placeholder: "Search this list",
      "aria-label": "Search this list" });
    search.addEventListener("change", () => go({ q: search.value.trim() }));
    return h("div", { class: "filterbar" }, search,
      filterButton("Status", stText, (b) => choose(b, { value: st, options: [any("Open"), { value: "closed", label: "Closed" },
        { value: "any", label: "Open and closed" }, ...statusOptions().map((o) => ({ ...o, group: "Only" }))],
      onPick: (v) => go({ status: v }) })),
      filterButton("Assigned to", whoText, (b) => choose(b, { value: who, options: [any(), ...PEOPLE_EXTRA, ...peopleOptions()],
        onPick: (v) => go({ assignee: v }) })),
      S.meta.queues.length ? filterButton("Queue", quText, (b) => choose(b, { value: qu, options: [any(),
        { value: "mine", label: "My queues" }, { value: "none", label: "Not in a queue" }, ...queueOptions()],
      onPick: (v) => go({ queue: v }) })) : null,
      filterButton("Priority", pr && pr.split(",").map(priorityLabel).join(", "), (b) => choose(b, { multi: true,
        value: pr ? pr.split(",") : [], options: priorityOptions(), onPick: (v) => go({ priority: v.join(",") }) })),
      can("sites.view") ? filterButton("Site", siteName, async (b) => choose(b, { value: q.get("site"),
        options: [any(), ...await siteOptions()], onPick: (v) => go({ site: v }) })) : null,
      filterButton("Due", q.get("due") && (DUE.find((d) => d[0] === q.get("due")) || [])[1], (b) => choose(b, {
        value: q.get("due"), options: [any(), ...DUE.map(([value, label]) => ({ value, label }))], onPick: (v) => go({ due: v }) })),
      filterButton("Tag", q.get("tag"), async (b) => choose(b, { value: q.get("tag"), options: [any(), ...await tagOptions()],
        onPick: (v) => go({ tag: v }) })),
      here && !list && !queue && !view ? [h("button", { class: "btn text small", type: "button", text: "Clear",
        onclick: () => { location.hash = "#/tickets"; } }),
      h("button", { class: "btn text small", type: "button", text: "Save this view", onclick: () => saveView(q) })] : null,
      view ? h("button", { class: "btn text small", type: "button", text: "Remove view", onclick: () => removeView(view) }) : null,
      h("span", { class: "spacer" }),
      h("button", { class: "icon-btn", type: "button", title: "Columns", "aria-label": "Columns",
        onclick: (ev) => choose(ev.currentTarget, { multi: true, value: shownColumns().map((c) => c.key),
          options: COLUMNS.filter((c) => !c.fixed).map((c) => ({ value: c.key, label: c.label })),
          onPick: async (v) => { try { await savePref("ticket_columns", v); draw(); } catch (e) { showError(e); } } }) },
      icon("view_column")));
  }

  function drawBar() { clear(bar, selected.size ? bulkBar(selected, () => load(true), drawBar) : filters()); }

  function draw() {
    tally.textContent = tickets.length ? (more ? `${tickets.length}+` : tickets.length) : "";
    drawBar();
    const onSelect = () => drawBar();
    clear(box, tickets.length ? ticketTable(tickets, { sort: q.get("sort") || "updated",
      onSort: (s) => go({ sort: s === "updated" ? null : s }), selected: can("tickets.edit") ? selected : null, onSelect })
      : here ? empty("No tickets here", "Nothing matches these filters.")
        : empty("No open tickets", "Everything is done. New tickets show up here."),
    more ? h("div", { class: "actions" }, h("button", { class: "btn", type: "button", text: "Show more", onclick: (ev) => {
      ev.currentTarget.disabled = true;
      load(false);
    } })) : null);
  }

  let loading = 0;
  async function load(again) {
    const mine = ++loading;
    if (again === true) selected.clear();
    try {
      const count = again === false ? 0 : Math.max(PAGE, Math.min(500, tickets.length));
      const query = apiQuery(q, again === false ? tickets.length : 0);
      if (count > PAGE) query.set("limit", count);
      const got = await api("GET", `/api/tickets?${query}`);
      if (gen !== pageGen || mine !== loading) return;
      tickets = again === false ? [...tickets, ...got] : got;
      more = got.length === Number(query.get("limit"));
      draw();
    } catch (e) {
      if (gen !== pageGen || e.handled) return;
      if (!tickets.length) clear(box, h("div", { class: "notice error", text: e.message }),
        h("button", { class: "btn", type: "button", text: "Try again", onclick: () => load() }));
      else showError(e);
    }
  }
  drawBar();
  await load();
  const tick = () => later(async () => {
    // Not while something is ticked or being typed: the list would change under the person's hands
    if (!document.hidden && !selected.size && !document.querySelector(".pop, dialog") && !bar.contains(document.activeElement)) await load();
    tick();
  }, 45000);
  if (gen === pageGen) tick();
}

function saveView(q) {
  const err = formError();
  const name = h("input", { type: "text", maxlength: "40", required: true });
  const d = openDialog("Save this view", onSubmit(h("form", {},
    field("Name", name, "It appears under Tickets on the left, and in the list menu on your phone."), err,
    h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
    const label = name.value.trim();
    const filters = Object.fromEntries(new URLSearchParams(normal(q)));
    await savePref("ticket_views", [...(S.prefs.ticket_views || []).filter((v) => v.name.toLowerCase() !== label.toLowerCase()),
      { name: label, filters }]);
    d.close();
    window.dispatchEvent(new Event("wt:views"));
  }));
  name.focus();
}
async function removeView(view) {
  try {
    await savePref("ticket_views", (S.prefs.ticket_views || []).filter((v) => v.name !== view.name));
    window.dispatchEvent(new Event("wt:views"));
    location.hash = "#/tickets";
  } catch (e) { showError(e); }
}

// Several at once -----------------------------------------------------------------------------------------

function bulkBar(selected, done, changed) {
  const ids = [...selected.keys()];
  const chosen = [...selected.values()];
  const run = async (body, what) => {
    try {
      const r = await api("POST", "/api/tickets/bulk", { ids, ...body });
      const failed = r.results.filter((x) => !x.ok);
      if (failed.length) {
        toast(`${plural(r.changed, "ticket")} changed. ${failed.length} couldn't be: ${failed[0].message}`, true);
      } else toast(`${plural(r.changed, "ticket")} ${what}.`);
      done();
    } catch (e) { showError(e); }
  };
  const oneSite = chosen.length > 1 && chosen.every((t) => t.site && t.site.id === (chosen[0].site || {}).id);
  const btn = (label, ic, fn) => h("button", { class: "btn small", type: "button",
    onclick: (ev) => Promise.resolve(fn(ev.currentTarget)).catch(showError) }, icon(ic), label);
  return h("div", { class: "filterbar bulk", role: "toolbar", "aria-label": "Change the selected tickets" },
    h("b", { text: `${selected.size} selected` }),
    btn("Status", "task_alt", (b) => choose(b, { options: statusOptions(),
      onPick: (v, o) => run({ status: v }, `set to ${o.label}`) })),
    btn("Send to", "send", () => sendDialog(`Send ${plural(ids.length, "ticket")}`,
      (user, message) => run({ assignee_id: user, message }, "sent"))),
    btn("Priority", "keyboard_double_arrow_up", (b) => choose(b, { options: priorityOptions(),
      onPick: (v, o) => run({ priority: v }, `set to ${o.label.toLowerCase()} priority`) })),
    btn("Tag", "label", async (b) => choose(b, { options: await tagOptions(), placeholder: "Find or add a tag",
      create: (t) => `Add "${t}"`, onPick: (v) => run({ add_tags: [v.replace(/^#/, "")] }, "tagged") })),
    oneSite && can("tickets.create") ? btn("Merge", "call_merge", () => mergeDialog(ids, chosen)) : null,
    h("span", { class: "spacer" }),
    h("button", { class: "btn text small", type: "button", text: "Cancel", onclick: () => { selected.clear(); changed(); done(); } }));
}

export function sendDialog(title, send) {
  const err = formError();
  const who = chooser("To", { options: can("tickets.assign") ? peopleOptions()
    : peopleOptions().filter((p) => p.value === me.id), none: "Pick someone", required: true });
  const message = h("textarea", { maxlength: "2000" });
  const d = openDialog(title, onSubmit(h("form", {}, who.el, field("Message (optional)", message,
    "They're told straight away, on their phone and here."), err,
  h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Send" }))), err, async () => {
    if (!who.value) throw new Error("Pick who it goes to.");
    await send(who.value, message.value.trim());
    d.close();
  }));
}

function mergeDialog(ids, chosen) {
  const err = formError();
  const title = h("input", { type: "text", maxlength: "200", value: chosen[0].title, required: true });
  const d = openDialog(`Merge ${ids.length} tickets`, onSubmit(h("form", {},
    h("p", { text: `A new ticket is made at ${chosen[0].site.name}. These tickets close and are listed in it, unchanged.` }),
    field("Title of the new ticket", title), err,
    h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Merge" }))), err, async () => {
    const t = await api("POST", "/api/tickets/merge", { ticket_ids: ids, title: title.value.trim() });
    d.close();
    location.hash = `#/ticket/${t.id}`;
  }));
}

// A new ticket ----------------------------------------------------------------------------------------------

export async function newTicket({ site = null, day = null } = {}) {
  const err = formError();
  const title = h("input", { type: "text", maxlength: "200", required: true });
  const description = h("textarea", { maxlength: "20000", rows: "5" });
  const where = can("sites.view") ? chooser("Site", { options: siteOptions, value: site, none: "No site" }) : null;
  const who = chooser("Assigned to", { options: can("tickets.assign") ? peopleOptions()
    : peopleOptions().filter((p) => p.value === me.id), none: "Nobody yet" });
  const prio = chooser("Priority", { options: priorityOptions(), value: "normal", required: true });
  const tags = chooser("Tags", { options: tagOptions, multi: true, value: [], none: "No tags", create: (t) => `Add "${t}"` });
  const date = h("input", { type: "date", value: day || "" });
  const time = h("input", { type: "time" });
  const templates = await api("GET", "/api/ticket-templates").catch(() => []);
  const start = templates.length ? h("button", { class: "btn small", type: "button", onclick: (ev) => choose(ev.currentTarget, {
    options: templates.map((t) => ({ value: t.id, label: t.name, sub: t.title })), onPick: (id) => {
      const t = templates.find((x) => x.id === id);
      title.value = t.title || t.name;
      description.value = t.description;
      prio.set(t.priority);
      tags.set(t.tags);
      title.focus();
    } }) }, "Start from a template", icon("arrow_drop_down")) : null;
  const form = h("form", {}, start ? h("div", { class: "field" }, start) : null,
    field("Title", title), field("What needs doing", description),
    h("div", { class: "two" }, where ? where.el : null, who.el, prio.el, tags.el,
      field("Due", date), field("At", time)),
    err, h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Open ticket" })));
  const d = openDialog("New ticket", onSubmit(form, err, async () => {
    if (time.value && !date.value) throw new Error("A time needs a day as well.");
    const t = await api("POST", "/api/tickets", { title: title.value.trim(), description: description.value.trim(),
      priority: prio.value, site_id: where ? where.value : null, assignee_id: who.value, tags: tags.value,
      status: (S.meta.statuses.find((x) => !x.closed) || { key: "open" }).key,
      due_date: date.value || null, due_time: time.value || null });
    d.close();
    toast(`Ticket ${t.number} opened.`);
    location.hash = `#/ticket/${t.id}`;
  }));
  // Esc or a stray click on × shouldn't throw away something half written
  d.dlg.addEventListener("cancel", (ev) => {
    if ((title.value || description.value) && !confirm("Throw away this ticket?")) ev.preventDefault();
  });
  title.focus();
}
