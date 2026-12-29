/* Sites: where the work is, who the customer is, and everything that happened there. */

import { api, can, clear, field, formError, h, icon, onSubmit, openDialog, pageGen, pageHead, reload, showError, toast }
  from "./core.js";
import { S, duration, empty, menu, openRow, plural, statusDef, tabset } from "./ui.js";
import { newTicket, ticketTable } from "./tickets.js";
import { itemTable } from "./inventory.js";

export async function pageSites(main, params) {
  const gen = pageGen;
  const search = h("input", { type: "search", placeholder: "Search sites", "aria-label": "Search sites", value: params.get("q") || "" });
  const box = h("div", {});
  const old = params.get("archived") === "1";
  clear(main, pageHead("Sites", can("sites.edit") ? h("button", { class: "btn primary", type: "button", onclick: () => siteDialog(null) }, icon("add"), "New site") : null),
    h("div", { class: "filterbar" }, search, h("button", { class: old ? "filter on" : "filter", type: "button", "aria-pressed": String(old),
      onclick: () => { location.hash = old ? "#/sites" : "#/sites?archived=1"; } }, h("span", { class: "t", text: "Show archived " }))), box);
  const all = await api("GET", `/api/sites?archived=${old}`);
  if (gen !== pageGen) return;
  const draw = () => {
    const text = search.value.trim().toLowerCase();
    const shown = all.filter((s) => !text || `${s.name} ${s.address} ${s.customer_name} ${s.customer_phone}`.toLowerCase().includes(text));
    clear(box, shown.length ? h("table", { class: "rows stack" }, h("thead", {}, h("tr", {}, ["Site", "Customer", "Phone", "Address"].map((x) => h("th", { scope: "col", text: x })),
      h("th", { scope: "col", class: "end", text: "Open tickets" }))),
    h("tbody", {}, shown.map((s) => openRow(h("tr", {}, h("td", { class: "main" }, h("a", { href: `#/site/${s.id}`, text: s.name }), s.archived ? h("span", { class: "tag", text: "Archived" }) : null),
      h("td", { text: s.customer_name }), h("td", { class: "fit num", text: s.customer_phone }), h("td", { class: "muted", text: s.address.replace(/\n+/g, ", ") }),
      h("td", { class: "end num" }, s.tickets_open || h("span", { class: "muted", text: "–" }))), `#/site/${s.id}`))))
      : all.length ? empty("No site matches", "Try part of the name, address or customer.")
        : empty("No sites yet", "A site is a place you work at. Tickets, items and time can belong to one."));
  };
  search.addEventListener("input", draw);
  draw();
}

function siteDialog(site) {
  const s = site || { name: "", address: "", customer_name: "", customer_phone: "", notes: "", latitude: null, longitude: null, radius_m: 100, archived: false };
  const err = formError();
  const text = (v, max) => h("input", { type: "text", maxlength: max, value: v });
  const name = h("input", { type: "text", maxlength: "200", required: true, value: s.name });
  const customer = text(s.customer_name, "200");
  const phone = h("input", { type: "tel", maxlength: "50", value: s.customer_phone });
  const address = h("textarea", { rows: "3", maxlength: "2000", value: s.address });
  const notes = h("textarea", { rows: "4", maxlength: "10000", value: s.notes });
  const spot = text(s.latitude !== null ? `${s.latitude}, ${s.longitude}` : "", "60");
  const radius = h("input", { type: "number", min: "10", max: "5000", value: s.radius_m });
  const archived = h("input", { type: "checkbox", checked: s.archived });
  const d = openDialog(site ? "Edit site" : "New site", onSubmit(h("form", {}, field("Name", name),
    h("div", { class: "two" }, field("Customer", customer), field("Phone", phone)), field("Address", address), field("Notes", notes, "Gate codes, where the board is, who to ask for."),
    h("div", { class: "two" }, field("Position (optional)", spot, "Latitude, longitude. On the phone you can take it on the spot."),
      field("Counts as here within (metres)", radius)),
    site ? h("label", { class: "check" }, archived, h("span", {}, "Archived", h("span", { class: "hint", text: "Kept, but left out of lists." }))) : null, err,
    h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
    const parts = spot.value.trim() ? spot.value.split(/[,;\s]+/).map(Number) : [null, null];
    if (parts.length !== 2 || parts.some((x) => Number.isNaN(x))) throw new Error("Write the position like -26.2041, 28.0473.");
    const saved = await api(site ? "PUT" : "POST", site ? `/api/sites/${site.id}` : "/api/sites", { name: name.value.trim(), customer_name: customer.value.trim(),
      customer_phone: phone.value.trim(), address: address.value.trim(), notes: notes.value.trim(), latitude: parts[0], longitude: parts[1],
      radius_m: Number(radius.value) || 100, archived: archived.checked });
    S.sites = null;
    d.close();
    if (site) reload(); else location.hash = `#/site/${saved.id}`;
  }));
  name.focus();
}

export async function pageSite(main, id, params) {
  const gen = pageGen;
  const s = await api("GET", `/api/sites/${encodeURIComponent(id)}`);
  const [tickets, items, time] = await Promise.all([
    can("tickets.view") ? api("GET", `/api/tickets?site_id=${s.id}&limit=300`).catch(() => []) : null,
    can("inventory.view") ? api("GET", `/api/items?site_id=${s.id}&limit=500`).catch(() => []) : null,
    can("time.track") ? api("GET", `/api/time?site_id=${s.id}&limit=2000`).catch(() => []) : []]);
  if (gen !== pageGen) return;
  const list = h("div", {});
  let tab = params.get("show") || (tickets ? "tickets" : "items");
  const minutes = time.reduce((n, e) => n + e.minutes, 0);
  const bar = h("div", {});
  const draw = () => {
    clear(bar, tabset([tickets && ["tickets", "Tickets", tickets.length], items && ["items", "Items", items.length]], tab, (k) => { tab = k; draw(); }));
    if (tab === "items") clear(list, items.length ? itemTable(items, ["name", "status", "spot", "serial", "quantity"]) : empty("Nothing installed here", "Items installed or set aside for this site are listed here."));
    else {
      const rank = (t) => (statusDef(t.status).closed ? 1 : 0);
      const cols = [["number", "Number"], ["title", "Title"], ["status", "Status"], ["assignee", "Assigned to"], ["due", "Due"]].map(([key, label]) => ({ key, label }));
      clear(list, tickets.length ? ticketTable([...tickets].sort((a, b) => rank(a) - rank(b)), { columns: cols }) : empty("No tickets here yet", "Tickets at this site are listed here, also closed ones."));
    }
  };
  const fact = (k, v) => v ? h("div", { class: "prop" }, h("span", { class: "k", text: k }), h("div", { class: "v" }, v)) : null;
  clear(main, h("div", { class: "record" },
    h("header", {}, h("div", { class: "what" }, h("div", { class: "no", text: s.archived ? "Site, archived" : "Site" }), h("h1", { text: s.name })),
      h("div", { class: "do" }, can("tickets.create") ? h("button", { class: "btn primary", type: "button", onclick: () => newTicket({ site: s.id }) }, icon("add"), "New ticket") : null,
        can("sites.edit") ? h("button", { class: "btn", type: "button", onclick: () => siteDialog(s) }, icon("edit"), "Edit") : null,
        can("sites.delete") ? h("button", { class: "icon-btn", type: "button", "aria-label": "More", "aria-haspopup": "true",
          onclick: (ev) => menu(ev.currentTarget, [{ label: "Delete site", icon: "delete", danger: true, run: () => deleteSite(s).catch(showError) }]) }, icon("more_vert")) : null)),
    h("div", { class: "work" }, bar, list),
    h("aside", { "aria-label": "Details" }, fact("Customer", s.customer_name),
      fact("Phone", s.customer_phone ? h("a", { href: `tel:${s.customer_phone.replace(/[^\d+]/g, "")}`, text: s.customer_phone }) : null),
      fact("Address", s.address ? h("span", { class: "prose", text: s.address }) : null),
      fact("Notes", s.notes ? h("span", { class: "prose", text: s.notes }) : null),
      fact("Time spent", minutes ? duration(minutes) : null),
      fact("Position", s.latitude !== null ? h("a", { href: `geo:${s.latitude},${s.longitude}`, class: "num", text: `${s.latitude.toFixed(5)}, ${s.longitude.toFixed(5)}` }) : null),
      !s.customer_name && !s.address && !s.notes ? h("p", { class: "muted", text: "No customer or address filled in yet." }) : null)));
  draw();
}

async function deleteSite(s) {
  const use = await api("GET", `/api/sites/${s.id}/usage`);
  const kept = [use.tickets && plural(use.tickets, "ticket"), use.items && plural(use.items, "item"), use.time_entries && plural(use.time_entries, "time entry", "time entries")].filter(Boolean);
  const err = formError();
  const typed = h("input", { type: "text", required: true, autocomplete: "off" });
  const d = openDialog(`Delete ${s.name}?`, onSubmit(h("form", {},
    h("p", { text: kept.length ? `${kept.join(", ")} stay, without a site. This can't be undone.` : "Nothing uses it. This can't be undone." }),
    h("p", { class: "muted", text: "Archiving it instead keeps everything together and only hides it from lists." }),
    field(`Type ${s.name} to delete it`, typed), err,
    h("div", { class: "actions end" }, h("button", { class: "btn danger", type: "submit", text: "Delete site" }))), err, async () => {
    await api("DELETE", `/api/sites/${s.id}?confirm=${encodeURIComponent(typed.value)}`);
    S.sites = null;
    d.close();
    toast(`${s.name} deleted.`);
    location.hash = "#/sites";
  }));
}
