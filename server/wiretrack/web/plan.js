/* The plan: your own to-dos in the order you'll do them, and a month with those and the tickets that are due. */

import { api, can, clear, confirmAsk, field, formError, h, icon, onSubmit, openDialog, pageGen, pageHead, reload, showError, toast }
  from "./core.js";
import { addDays, chooser, dayName, empty, isoDay, monday, parseDay, siteOptions, ticketOptions } from "./ui.js";

const LENGTHS = [[15, "15 minutes"], [30, "30 minutes"], [60, "1 hour"], [90, "1½ hours"], [120, "2 hours"], [180, "3 hours"],
  [240, "4 hours"], [480, "A whole day"]];

export function todoDialog(todo, { day = null, ticket = null } = {}) {
  const t = todo || { title: ticket ? ticket.title : "", note: "", day: day || (ticket ? isoDay(new Date()) : null), start_time: null,
    duration_min: null, site_id: null, ticket_id: ticket ? ticket.id : null, done: false };
  const err = formError();
  const title = h("input", { type: "text", required: true, maxlength: "200", value: t.title });
  const note = h("textarea", { rows: "3", maxlength: "5000", value: t.note });
  const date = h("input", { type: "date", value: t.day || "" });
  const time = h("input", { type: "time", value: t.start_time || "" });
  const lengths = LENGTHS.map(([value, label]) => ({ value, label }));
  if (t.duration_min && !LENGTHS.some((l) => l[0] === t.duration_min)) lengths.push({ value: t.duration_min, label: `${t.duration_min} minutes` });
  const long = chooser("Takes", { options: lengths, value: t.duration_min, none: "Not set" });
  const where = can("sites.view") ? chooser("Site", { options: siteOptions, value: t.site_id, none: t.ticket_id ? "The ticket's site" : "No site" }) : null;
  const job = can("tickets.view") ? chooser("Ticket", { value: t.ticket_id, none: "No ticket", options: async () => {
    const list = await ticketOptions();
    const name = ticket ? ticket.title : t.ticket_title;
    return t.ticket_id && !list.some((o) => o.value === t.ticket_id) ? [{ value: t.ticket_id, label: name }, ...list] : list;
  } }) : null;
  const d = openDialog(todo ? "Change to-do" : "New to-do", onSubmit(h("form", {}, field("What", title), field("Note (optional)", note),
    h("div", { class: "two" }, field("Day", date), field("At", time)), long.el, job ? job.el : null, where ? where.el : null, err,
    h("div", { class: "actions end" },
      todo ? h("button", { class: "btn text danger", type: "button", text: "Delete", onclick: async () => {
        if (!await confirmAsk("Delete this to-do?", t.title, "Delete", { danger: true })) return;
        try { await api("DELETE", `/api/todos/${todo.id}`); d.close(); reload(); } catch (e) { showError(e); }
      } }) : null,
      h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
    await api(todo ? "PUT" : "POST", todo ? `/api/todos/${todo.id}` : "/api/todos", { title: title.value.trim(), note: note.value.trim(),
      day: date.value || null, start_time: time.value || null, duration_min: long.value, site_id: where ? where.value : t.site_id,
      ticket_id: job ? job.value : t.ticket_id, done: t.done });
    d.close();
    if (location.hash.startsWith("#/plan")) reload();
    else toast("It's in your plan.");
  }));
  title.focus();
}

export async function pagePlan(main, params) {
  const gen = pageGen;
  const month = params.get("month") ? parseDay(`${params.get("month")}-01`) : new Date();
  const first = monday(new Date(month.getFullYear(), month.getMonth(), 1));
  const weeks = Math.ceil((addDays(new Date(month.getFullYear(), month.getMonth() + 1, 1), -1) - first) / (7 * 864e5) + 0.01);
  const last = addDays(first, weeks * 7 - 1);
  const [todos, cal] = await Promise.all([api("GET", "/api/todos"), api("GET", `/api/calendar?start=${isoDay(first)}&end=${isoDay(last)}`)]);
  if (gen !== pageGen) return;
  const today = isoDay(new Date());

  // The list: late ones first, then day by day, then what has no day yet
  const groups = new Map();
  for (const t of todos) {
    if (t.done && t.day !== today) continue;
    const key = !t.day ? "later" : t.day < today ? "late" : t.day;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(t);
  }
  const order = [...groups.keys()].sort((a, b) => (a === "late" ? -1 : b === "late" ? 1 : a === "later" ? 1 : b === "later" ? -1 : a < b ? -1 : 1));
  const list = h("div", {}, order.map((key) => [
    h("h2", { class: key === "late" ? "late" : null, text: key === "late" ? "Still open from earlier" : key === "later" ? "No day yet" : dayName(key, { long: true }) }),
    group(groups.get(key), key)]),
  groups.size ? null : empty("Nothing planned", "Write down what you'll do and when. Tickets due for you show in the calendar by themselves."));

  const byDay = {};
  for (const t of cal.due) (byDay[t.due_date] = byDay[t.due_date] || []).push(h("a", { class: t.overdue ? "ev ticket late" : "ev ticket",
    href: `#/ticket/${t.id}`, title: `Ticket ${t.number} is due${t.site ? ` at ${t.site}` : ""}`, text: `${t.due_time ? `${t.due_time} ` : ""}${t.title}` }));
  for (const t of cal.todos) (byDay[t.day] = byDay[t.day] || []).push(h("button", { class: t.done ? "ev done" : "ev", type: "button",
    title: [t.title, t.site].filter(Boolean).join(", "), text: `${t.start_time ? `${t.start_time} ` : ""}${t.title}`, onclick: () => todoDialog(t) }));
  const to = (n) => { const d = new Date(month.getFullYear(), month.getMonth() + n, 1); location.hash = `#/plan?month=${isoDay(d).slice(0, 7)}`; };
  const weekdays = Array.from({ length: 7 }, (_, i) => addDays(first, i).toLocaleDateString(undefined, { weekday: "short" }));
  const grid = h("div", { class: "month" }, weekdays.map((w) => h("div", { class: "wd", text: w })),
    Array.from({ length: weeks * 7 }, (_, i) => {
      const d = addDays(first, i);
      const iso = isoDay(d);
      return h("div", { class: `day${d.getMonth() !== month.getMonth() ? " other" : ""}${iso === today ? " today" : ""}` },
        h("button", { class: "n", type: "button", "aria-label": `New to-do on ${dayName(iso, { long: true })}`, title: "New to-do", text: d.getDate(),
          onclick: () => todoDialog(null, { day: iso }) }), byDay[iso]);
    }));

  clear(main, pageHead("Plan", h("button", { class: "btn primary", type: "button", onclick: () => todoDialog(null, { day: today }) }, icon("add"), "New to-do")),
    h("div", { class: "plan" }, list, h("div", {},
      h("div", { class: "filterbar" }, h("h2", { text: month.toLocaleDateString(undefined, { month: "long", year: "numeric" }) }), h("span", { class: "spacer" }),
        isoDay(month).slice(0, 7) !== today.slice(0, 7) ? h("button", { class: "btn text small", type: "button", text: "This month",
          onclick: () => { location.hash = "#/plan"; } }) : null,
        h("button", { class: "icon-btn", type: "button", "aria-label": "Month before", onclick: () => to(-1) }, icon("chevron_left")),
        h("button", { class: "icon-btn", type: "button", "aria-label": "Month after", onclick: () => to(1) }, icon("chevron_right"))), grid)));
}

function group(items, key) {
  const movable = key !== "late" && items.length > 1;
  let held = null;
  const rows = items.map((t) => {
    const box = h("input", { type: "checkbox", checked: t.done, "aria-label": `Done: ${t.title}` });
    box.addEventListener("change", async () => {
      try { await api("POST", `/api/todos/${t.id}/done`, { done: box.checked }); reload(); } catch (e) { box.checked = !box.checked; showError(e); }
    });
    const sub = [t.start_time, key === "late" ? dayName(t.day) : null, t.ticket_number, t.site].filter(Boolean).join(", ");
    const row = h("div", { class: t.done ? "todo done" : "todo", draggable: movable ? "true" : null }, box,
      h("button", { class: "what", type: "button", onclick: () => todoDialog(t) }, h("span", { class: "title", text: t.title }),
        sub ? h("span", { class: "muted small", text: sub }) : null),
      t.ticket_id ? h("a", { class: "icon-btn", href: `#/ticket/${t.ticket_id}`, title: `Open ${t.ticket_number}`, "aria-label": `Open ${t.ticket_number}` }, icon("confirmation_number")) : null,
      movable ? h("button", { class: "icon-btn grip", type: "button", title: "Drag, or use the up and down keys, to change the order",
        "aria-label": `Move ${t.title}. Use the up and down keys.`, onkeydown: (ev) => {
          const by = ev.key === "ArrowUp" ? -1 : ev.key === "ArrowDown" ? 1 : 0;
          if (!by) return;
          ev.preventDefault();
          move(items.indexOf(t), items.indexOf(t) + by);
        } }, icon("drag_indicator")) : null);
    row.addEventListener("dragstart", (ev) => { held = t; ev.dataTransfer.effectAllowed = "move"; ev.dataTransfer.setData("text/plain", t.title); });
    row.addEventListener("dragover", (ev) => { if (held && held !== t) { ev.preventDefault(); row.classList.add("over"); } });
    row.addEventListener("dragleave", () => row.classList.remove("over"));
    row.addEventListener("dragend", () => { held = null; });
    row.addEventListener("drop", (ev) => { ev.preventDefault(); row.classList.remove("over"); if (held) move(items.indexOf(held), items.indexOf(t)); });
    return row;
  });
  async function move(from, to) {
    if (to < 0 || to >= items.length || from === to) return;
    const next = [...items];
    next.splice(to, 0, next.splice(from, 1)[0]);
    try { await api("POST", "/api/todos/reorder", { ids: next.map((x) => x.id) }); reload(); } catch (e) { showError(e); }
  }
  return h("div", {}, rows);
}
