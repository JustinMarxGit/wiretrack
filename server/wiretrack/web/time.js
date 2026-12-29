/* Time: the week as a sheet (a line for each job, a column for each day), and totals over any period. */

import { api, can, clear, confirmAsk, field, formError, h, icon, me, onSubmit, openDialog, pageGen, pageHead, reload,
  selectEl, showError, toast } from "./core.js";
import { S, addDays, choose, chooser, clock, dayName, duration, empty, isoDay, monday, parseDay, peopleOptions,
  siteOptions, tabset, ticketOptions } from "./ui.js";

const at = (day, time) => { const d = parseDay(day); const [h2, m] = time.split(":").map(Number); d.setHours(h2, m); return d; };

/** Adds or changes a time entry. With ticket, site, day, start or end filled in when given. */
export function entryDialog(e, { ticket = null, site = null, day = null, start = null, end = null, user = null, source = "manual",
  done = reload } = {}) {
  const err = formError();
  const from = e ? new Date(e.started_at) : start;
  const to = e ? (e.ended_at ? new Date(e.ended_at) : null) : end;
  const date = h("input", { type: "date", required: true, value: isoDay(from || (day ? parseDay(day) : new Date())) });
  const begin = h("input", { type: "time", required: true, value: from ? clock(from) : "" });
  const finish = h("input", { type: "time", required: !(e && e.running), value: to ? clock(to) : "" });
  const note = h("textarea", { rows: "2", maxlength: "2000", value: e ? e.note : "" });
  const job = chooser("Ticket", { value: e ? e.ticket_id : ticket && ticket.id, none: "No ticket", options: async () => {
    const list = await ticketOptions("");
    const now = e && e.ticket_id ? { value: e.ticket_id, label: e.ticket_title, sub: e.ticket_number }
      : ticket ? { value: ticket.id, label: ticket.title, sub: ticket.number } : null;
    return now && !list.some((o) => o.value === now.value) ? [now, ...list] : list;
  }, onChange: (v) => { if (where) where.el.hidden = !!v; } });
  const where = can("sites.view") ? chooser("Site", { options: siteOptions, none: "No site",
    value: e ? (e.ticket_id ? null : e.site_id) : site }) : null;
  if (where) where.el.hidden = !!job.value; // a ticket's time is at the ticket's site
  const total = h("p", { class: "muted" });
  const length = () => {
    if (!begin.value || !finish.value || !date.value) return null;
    const a = at(date.value, begin.value);
    let b = at(date.value, finish.value);
    if (b <= a) b = addDays(b, 1), b.setHours(...finish.value.split(":").map(Number)); // past midnight
    return [a, b];
  };
  const sum = () => {
    const l = length();
    total.textContent = l ? `${duration((l[1] - l[0]) / 6e4)}${isoDay(l[0]) !== isoDay(l[1]) ? ", ending the next day" : ""}` : "";
  };
  [date, begin, finish].forEach((x) => x.addEventListener("input", sum));
  const form = h("form", {}, job.el, where ? where.el : null, field("Day", date),
    h("div", { class: "two" }, field("From", begin), field("To", finish, e && e.running ? "Empty keeps the timer running" : null)),
    total, field("What was done (optional)", note), err,
    h("div", { class: "actions end" },
      e ? h("button", { class: "btn text danger", type: "button", text: "Delete", onclick: async () => {
        if (!await confirmAsk("Delete this time?", "It can't be undone.", "Delete", { danger: true })) return;
        try {
          await api("DELETE", `/api/time/${e.id}`);
          d.close();
          window.dispatchEvent(new Event("wt:timer"));
          await done();
        } catch (x) { showError(x); }
      } }) : null,
      h("button", { class: "btn primary", type: "submit", text: "Save" })));
  const d = openDialog(e ? "Change time" : "Log time", onSubmit(form, err, async () => {
    const l = length();
    const a = l ? l[0] : at(date.value, begin.value);
    await api(e ? "PUT" : "POST", e ? `/api/time/${e.id}` : "/api/time", { ticket_id: job.value,
      site_id: where ? (job.value ? null : where.value) : e && !e.ticket_id ? e.site_id : null, started_at: a.toISOString(),
      ended_at: l ? l[1].toISOString() : null, note: note.value.trim(), source: e ? e.source : source,
      ...(user && user !== me.id && !e ? { user_id: user } : {}) });
    d.close();
    window.dispatchEvent(new Event("wt:timer"));
    await done();
  }));
  sum();
  (begin.value ? finish : begin).focus();
}

export async function pageTime(main, params) {
  const draw = () => (params.get("show") === "totals" ? totals(main, params) : week(main, params));
  await draw();
}
const go = (params, changes) => {
  const next = new URLSearchParams(params);
  for (const [k, v] of Object.entries(changes)) if (v) next.set(k, v); else next.delete(k);
  location.hash = `#/time${String(next) ? `?${next}` : ""}`;
};
function switcher(params) {
  return tabset([["", "Week"], ["totals", "Totals"]], params.get("show") || "",
    (k) => go(new URLSearchParams(params.get("who") ? { who: params.get("who") } : {}), { show: k }));
}
function personButton(params) {
  if (!can("time.view_all")) return null;
  const who = params.get("who") || me.id;
  const name = (S.people.find((p) => p.id === who) || { name: "Me" }).name;
  return h("button", { class: "filter", type: "button", "aria-haspopup": "true", onclick: (ev) => choose(ev.currentTarget, { value: who,
    options: peopleOptions(), onPick: (v) => go(params, { who: v === me.id ? null : v }) }) },
  h("span", { class: "t", text: who === me.id ? "My time" : name }), icon("arrow_drop_down"));
}

async function week(main, params) {
  const gen = pageGen;
  const first = monday(params.get("week") ? parseDay(params.get("week")) : new Date());
  const days = Array.from({ length: 7 }, (_, i) => isoDay(addDays(first, i)));
  const who = params.get("who") || me.id;
  const editable = who === me.id || can("time.edit_all");
  const [entries, ...hints] = await Promise.all([
    api("GET", `/api/time?user_id=${who}&start=${days[0]}&end=${days[6]}`),
    // Visits the phone noticed and nobody logged yet, for the days so far
    ...(who === me.id ? days.filter((d) => d <= isoDay(new Date())).slice(-7) : [])
      .map((d) => api("GET", `/api/time/suggestions?day=${d}`).catch(() => []))]);
  if (gen !== pageGen) return;
  const lines = new Map();
  for (const e of entries) {
    const key = e.ticket_id || (e.site_id ? `site:${e.site_id}` : "none");
    if (!lines.has(key)) {
      lines.set(key, { title: e.ticket_title || e.site || "Other work", sub: e.ticket_id ? [e.ticket_number, e.site].filter(Boolean).join(", ") : null,
        href: e.ticket_id ? `#/ticket/${e.ticket_id}` : null, ticket: e.ticket_id ? { id: e.ticket_id, title: e.ticket_title, number: e.ticket_number } : null,
        site: e.ticket_id ? null : e.site_id, days: {} });
    }
    const d = isoDay(new Date(e.started_at));
    (lines.get(key).days[d] = lines.get(key).days[d] || []).push(e);
  }
  const sum = (list) => (list || []).reduce((n, e) => n + e.minutes, 0);
  const perDay = days.map((d) => entries.filter((e) => isoDay(new Date(e.started_at)) === d));
  const today = isoDay(new Date());
  const names = days.map((d) => parseDay(d).toLocaleDateString(undefined, { weekday: "short", day: "numeric" }));
  const open = (btn, list, line, day) => {
    if (!list || !list.length) {
      if (editable) entryDialog(null, { day, ticket: line.ticket, site: line.site, user: who });
    } else if (list.length === 1 && editable) entryDialog(list[0]);
    else {
      choose(btn, { options: list.map((e) => ({ value: e.id, label: `${clock(e.started_at)} to ${e.running ? "now" : clock(e.ended_at)}, ${duration(e.minutes)}`,
        sub: e.note || null, disabled: !editable })), onPick: (id) => entryDialog(list.find((e) => e.id === id)) });
    }
  };
  const table = h("table", { class: "rows sheet" },
    h("thead", {}, h("tr", {}, h("th", { scope: "col", text: "Job" }),
      days.map((d, i) => h("th", { scope: "col", class: d === today ? "cell now" : "cell", text: names[i] })),
      h("th", { scope: "col", class: "cell", text: "Total" }))),
    h("tbody", {}, [...lines.values()].map((l) => h("tr", {},
      h("td", { class: "main" }, l.href ? h("a", { href: l.href, text: l.title }) : h("b", { text: l.title }),
        l.sub ? h("div", { class: "muted small", text: l.sub }) : null),
      days.map((d, i) => h("td", { class: "cell" }, h("button", { type: "button", "aria-label": `${l.title}, ${names[i]}: ` +
        `${l.days[d] ? duration(sum(l.days[d])) : "nothing"}`, onclick: (ev) => open(ev.currentTarget, l.days[d], l, d) },
      l.days[d] ? duration(sum(l.days[d])) : h("span", { class: "muted", text: "–" })))),
      h("td", { class: "cell" }, h("b", { class: "num", text: duration(Object.values(l.days).reduce((n, x) => n + sum(x), 0)) }))))),
    h("tfoot", {}, h("tr", {}, h("td", { text: "Total" }), perDay.map((l) => h("td", { class: "cell num", text: l.length ? duration(sum(l)) : "" })),
      h("td", { class: "cell num", text: duration(sum(entries)) }))));
  const suggestions = hints.flat();
  const move = (n) => go(params, { week: n === 0 ? null : isoDay(addDays(first, n * 7)) });
  clear(main, pageHead("Time", personButton(params),
    editable ? h("button", { class: "btn primary", type: "button", onclick: () => entryDialog(null, { user: who }) }, icon("add"), "Log time") : null),
  switcher(params),
  h("div", { class: "filterbar gap-top" },
    h("button", { class: "icon-btn", type: "button", "aria-label": "Week before", onclick: () => move(-1) }, icon("chevron_left")),
    h("b", { text: `${parseDay(days[0]).toLocaleDateString(undefined, { day: "numeric", month: "long" })} – ${parseDay(days[6]).toLocaleDateString(undefined, { day: "numeric", month: "long", year: "numeric" })}` }),
    h("button", { class: "icon-btn", type: "button", "aria-label": "Week after", onclick: () => move(1) }, icon("chevron_right")),
    isoDay(monday(new Date())) !== days[0] ? h("button", { class: "btn text small", type: "button", text: "This week", onclick: () => move(0) }) : null),
  suggestions.map((s) => h("div", { class: "notice line plain" }, h("span", { class: "grow" }, "You were at ", h("b", { text: s.site }),
    ` ${dayName(isoDay(new Date(s.start)))} from ${clock(s.start)} to ${clock(s.end)}.`),
  h("button", { class: "btn small", type: "button", text: `Log ${duration(s.minutes)}`, onclick: () => entryDialog(null, { site: s.site_id,
    ticket: s.tickets.length === 1 ? s.tickets[0] : null, start: new Date(s.start), end: new Date(s.end), source: "suggested" }) }))),
  lines.size ? h("div", { class: "sideways" }, table) : empty("Nothing logged this week", "Start the timer on a ticket, or log time by hand."));
}

async function totals(main, params) {
  const gen = pageGen;
  const now = new Date();
  const start = params.get("start") || isoDay(new Date(now.getFullYear(), now.getMonth(), 1));
  const end = params.get("end") || isoDay(now);
  const group = params.get("group") || "ticket";
  const everyone = can("time.view_all") && params.get("who") !== "me";
  const query = `start=${start}&end=${end}${everyone ? "" : `&user_id=${me.id}`}`;
  const r = await api("GET", `/api/time/report?${query}&group=${group}`);
  if (gen !== pageGen) return;
  const from = h("input", { type: "date", value: start, "aria-label": "From" });
  const to = h("input", { type: "date", value: end, "aria-label": "To" });
  [from, to].forEach((x) => x.addEventListener("change", () => { if (from.value && to.value) go(params, { start: from.value, end: to.value }); }));
  const by = selectEl([["ticket", "By ticket"], ["site", "By site"], ["user", "By person"], ["day", "By day"]], group, { "aria-label": "Group" });
  by.addEventListener("change", () => go(params, { group: by.value }));
  const whose = can("time.view_all") ? selectEl([["", "Everyone"], ["me", "Only me"]], params.get("who") === "me" ? "me" : "", { "aria-label": "Whose time" }) : null;
  if (whose) whose.addEventListener("change", () => go(params, { who: whose.value }));
  const most = Math.max(1, ...r.groups.map((g) => g.minutes));
  clear(main, pageHead("Time", h("button", { class: "btn", type: "button", onclick: () => csv(query, start, end).catch(showError) },
    icon("download"), "Save as CSV")), switcher(params),
  h("div", { class: "filters gap-top" }, from, to, by, whose),
  r.groups.length ? h("table", { class: "rows" }, h("thead", {}, h("tr", {}, h("th", { text: "" }), h("th", { class: "end", text: "Entries" }), h("th", { class: "end", text: "Time" }))),
    h("tbody", {}, r.groups.map((g) => {
      const bar = h("div", {});
      bar.style.width = `${(g.minutes / most) * 100}%`;
      const label = group === "day" ? dayName(g.key, { long: true }) : g.label;
      return h("tr", {}, h("td", { class: "main" }, group === "ticket" && g.key ? h("a", { href: `#/ticket/${g.key}`, text: label }) : h("b", { text: label }),
        h("div", { class: "meter" }, bar)), h("td", { class: "end num", text: g.entries }), h("td", { class: "end num", text: duration(g.minutes) }));
    }), h("tr", {}, h("td", { class: "main" }, h("b", { text: "Total" })), h("td", {}), h("td", { class: "end" }, h("b", { class: "num", text: duration(r.total_minutes) })))))
    : empty("No time in this period", "Pick other dates."));
}

/** Every entry as a line for a spreadsheet. */
async function csv(query, start, end) {
  const rows = await api("GET", `/api/time?${query}&limit=2000`);
  // A cell that starts with = + - or @ would run as a formula when the file is opened, so it gets a ' in front
  const safe = (v) => { const s = String(v ?? ""); return `"${(/^[=+\-@\t\r]/.test(s) ? `'${s}` : s).replace(/"/g, '""')}"`; };
  const lines = [["Date", "Person", "Ticket", "Title", "Site", "From", "To", "Hours", "Note"], ...rows.reverse().map((e) => {
    const d = new Date(e.started_at);
    return [isoDay(d), e.user, e.ticket_number, e.ticket_title, e.site, clock(d), e.ended_at ? clock(e.ended_at) : "",
      (e.minutes / 60).toFixed(2), e.note];
  })];
  const url = URL.createObjectURL(new Blob(["\ufeff", lines.map((l) => l.map(safe).join(",")).join("\r\n")], { type: "text/csv" }));
  h("a", { href: url, download: `time-${start}-to-${end}.csv` }).click();
  setTimeout(() => URL.revokeObjectURL(url), 6e4);
  if (rows.length === 2000) toast("Only the newest 2000 entries are in the file. Pick a shorter period for the rest.", true);
}
