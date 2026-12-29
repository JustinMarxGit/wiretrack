/* The inventory: what's in stock and where, what's installed at which site, and everything about one item. */

import { act, api, can, clear, confirmAsk, copy, field, fmtBytes, formError, h, icon, later, onSubmit, openDialog, pageGen, pageHead, reload,
  showError, toast } from "./core.js";
import { ago, choose, chooser, empty, menu, openFile, openRow, pickFiles, picture, plural, qty, siteOptions, tabset, ticketOptions, upload, when }
  from "./ui.js";
import { filterButton } from "./tickets.js";
import { shots } from "./ticket.js";

const PAGE = 200;
let meta = null;
async function loadMeta(fresh = false) {
  if (!meta || fresh) meta = await api("GET", "/api/inventory/meta");
  return meta;
}
const STATUS = { in_stock: "In stock", allocated: "On a ticket", installed: "Installed", removed: "Removed", faulty: "Faulty", returned: "Returned" };
export const itemStatus = (k) => STATUS[k] || k;
const where = (i) => i.status === "in_stock" ? (i.stock_place && i.stock_place.name) || "" : i.site ? i.site.name : i.ticket ? i.ticket.number : "";
const kind = (i) => [i.manufacturer, i.model].filter(Boolean).join(" ");

const COLS = {
  name: ["Item", (i) => h("td", { class: "main" }, h("div", { class: "withthumb" }, i.photo ? picture(i.photo, i.photo_rev, { class: "thumb" }) : null,
    h("div", {}, h("a", { href: `#/item/${i.id}`, text: i.name }), kind(i) ? h("div", { class: "muted small", text: kind(i) }) : null)))],
  category: ["Category", (i) => h("td", { class: "extra", text: i.category ? i.category.name : "" })],
  status: ["Status", (i) => h("td", { class: i.status === "faulty" ? "fit late" : "fit", text: itemStatus(i.status) })],
  where: ["Where", (i) => h("td", { text: where(i) })],
  spot: ["Spot", (i) => h("td", { text: i.install_location })],
  serial: ["Serial", (i) => h("td", { class: "extra" }, i.serial ? h("span", { class: "mono", text: i.serial }) : null)],
  quantity: ["Amount", (i) => h("td", { class: "end fit num" }, i.serial ? "" : qty(i), i.is_low ? h("div", { class: "late small", text: "Low stock" }) : null)],
};
export function itemTable(items, cols) {
  return h("table", { class: "rows stack" }, h("thead", {}, h("tr", {}, cols.map((c) => h("th", { scope: "col", class: c === "quantity" ? "end" : null, text: COLS[c][0] })))),
    h("tbody", {}, items.map((i) => openRow(h("tr", {}, cols.map((c) => COLS[c][1](i))), `#/item/${i.id}`))));
}

/** Categories as a list with the ones inside others under them: "Cable", "Cable / Twin and earth". */
function categoryOptions() {
  const byId = new Map(meta.categories.map((c) => [c.id, c]));
  const path = (c) => (c.parent_id && byId.has(c.parent_id) ? `${path(byId.get(c.parent_id))} / ${c.name}` : c.name);
  return meta.categories.map((c) => ({ value: c.id, label: path(c) })).sort((a, b) => a.label.localeCompare(b.label));
}
const placeOptions = () => meta.stock_places.map((p) => ({ value: p.id, label: p.name }));

export async function pageInventory(main, params) {
  const gen = pageGen;
  await loadMeta(true);
  const sites = params.get("site") ? await siteOptions().catch(() => []) : [];
  if (gen !== pageGen) return;
  const go = (changes) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(changes)) if (v) next.set(k, v); else next.delete(k);
    location.hash = `#/inventory${String(next) ? `?${next}` : ""}`;
  };
  const name = (list, v) => (list.find((o) => o.value === v) || { label: "?" }).label;
  const any = { value: null, label: "Any" };
  const p = (k) => params.get(k);
  const search = h("input", { type: "search", placeholder: "Name, serial, part number", "aria-label": "Search the inventory", value: p("q") || "" });
  search.addEventListener("change", () => go({ q: search.value.trim() }));
  const statuses = Object.entries(STATUS).map(([value, label]) => ({ value, label }));
  const box = h("div", { class: "scroll" }, h("p", { class: "loading", text: "Loading…" }));
  const tally = h("span", { class: "tally" });
  main.classList.add("fixed");
  clear(main, h("div", { class: "page-head" }, h("h1", {}, "Inventory", tally),
    can("categories.edit") ? h("button", { class: "btn", type: "button", text: "Categories and places", onclick: () => listsDialog() }) : null,
    can("inventory.edit") ? h("button", { class: "btn primary", type: "button", onclick: () => itemDialog(null) }, icon("add"), "New item") : null),
  h("div", { class: "filterbar" }, search,
    filterButton("Status", p("status") && name(statuses, p("status")), (b) => choose(b, { value: p("status"), options: [any, ...statuses], onPick: (v) => go({ status: v }) })),
    filterButton("Category", p("category") && name(categoryOptions(), p("category")), (b) => choose(b, { value: p("category"), options: [any, ...categoryOptions()], onPick: (v) => go({ category: v }) })),
    filterButton("Kept in", p("place") && name(placeOptions(), p("place")), (b) => choose(b, { value: p("place"), options: [any, ...placeOptions()], onPick: (v) => go({ place: v }) })),
    can("sites.view") ? filterButton("Site", p("site") && name(sites, p("site")), async (b) => choose(b, { value: p("site"), options: [any, ...await siteOptions()], onPick: (v) => go({ site: v }) })) : null,
    h("button", { class: p("low") ? "filter on" : "filter", type: "button", "aria-pressed": String(!!p("low")), onclick: () => go({ low: p("low") ? null : "1" }) }, h("span", { class: "t", text: "Low stock " })),
    String(params) ? h("button", { class: "btn text small", type: "button", text: "Clear", onclick: () => { location.hash = "#/inventory"; } }) : null), box);
  const query = new URLSearchParams({ limit: PAGE, sort: "name" });
  for (const [from, to] of [["q", "q"], ["status", "status"], ["category", "category_id"], ["place", "stock_place_id"], ["site", "site_id"]]) if (p(from)) query.set(to, p(from));
  if (p("low")) query.set("low", "true");
  const items = [];
  const more = async () => {
    query.set("offset", items.length);
    const got = await api("GET", `/api/items?${query}`);
    if (gen !== pageGen) return;
    items.push(...got);
    tally.textContent = items.length ? `${items.length}${got.length === PAGE ? "+" : ""}` : "";
    clear(box, items.length ? itemTable(items, ["name", "category", "status", "where", "serial", "quantity"])
      : String(params) ? empty("Nothing matches", "Try fewer filters.") : empty("The inventory is empty", "Add what you keep in stock and what you install. The phone can scan barcodes."),
    got.length === PAGE ? h("div", { class: "actions" }, h("button", { class: "btn", type: "button", text: "Show more", onclick: (ev) => act(ev.currentTarget, more) })) : null);
  };
  await more();
}

// One item ------------------------------------------------------------------------------------------------------

function historyLine(e) {
  const d = e.details || {};
  const amount = d.quantity !== undefined ? `${Number(d.quantity)} ${d.unit || ""}`.trim() : null;
  const more = amount ? ` (${amount})` : "";
  const text = {
    created: () => `Added to the inventory${more}`, allocated: () => `Allocated to ${d.ticket}${more}`,
    installed: () => `Installed${[d.site, d.spot].some(Boolean) ? ` at ${[d.site, d.spot].filter(Boolean).join(", ")}` : ""}${d.ticket ? ` for ${d.ticket}` : ""}`,
    moved: () => `Moved to ${d.to}${more}`, status: () => `Marked ${String(d.status).toLowerCase()}`, split: () => `${amount} taken off (${d.left} left)`,
    split_from: () => `Split off another entry${more}`, edited: () => "Details changed", config_saved: () => `Configuration "${d.name}" saved (version ${d.version})`,
    login_added: () => `Login "${d.label}" added`, document_added: () => `Document "${d.title}" added`, checklist_started: () => `Checklist "${d.name}" started`,
    checklist_done: () => `Checklist "${d.name}" finished`, site_deleted: () => `Its site ${d.site} was deleted`,
  }[e.action];
  return (text ? text() : e.action.replace(/_/g, " ").replace(/^\w/, (c) => c.toUpperCase())) + (d.note ? `: ${d.note}` : "");
}

export async function pageItem(main, id) {
  const gen = pageGen;
  await loadMeta();
  let item = await api("GET", `/api/items/${encodeURIComponent(id)}`);
  if (gen !== pageGen) return;
  const base = `/api/items/${item.id}`;
  const edit = can("inventory.edit");
  let tab = "history";
  const box = h("div", { class: "record" });
  clear(main, box);
  const refresh = async () => { const got = await api("GET", base); if (gen === pageGen) { item = got; draw(); } };
  const addTo = async (path, options, fields) => {
    const files = await pickFiles(options);
    if (!files.length) return;
    await upload(path, files, fields);
    await refresh();
  };

  function draw() {
    const cat = item.category && meta.categories.find((c) => c.id === item.category.id);
    const fields = (cat ? cat.fields : []).filter((f) => item.fields[f.key] !== undefined && item.fields[f.key] !== "");
    const fact = (k, v) => v ? h("div", { class: "prop" }, h("span", { class: "k", text: k }), h("div", { class: "v" }, v)) : null;
    const tabs = [["history", "History"], ["photos", "Photos", item.media_list.length], ["documents", "Documents", item.documents.length],
      item.logins && ["logins", "Logins", item.logins.length], item.configs && ["configs", "Configurations", item.configs.length],
      item.checklists.length && ["checklists", "Checklists", item.checklists.length]];
    clear(box, h("header", {}, h("div", { class: "what" }, h("div", { class: "no", text: [itemStatus(item.status), item.serial ? null : qty(item)].filter(Boolean).join(", ") }), h("h1", { text: item.name })),
      h("div", { class: "do" },
        edit ? h("button", { class: "btn primary", type: "button", "aria-haspopup": "true", onclick: (ev) => menu(ev.currentTarget, [
          { label: "Put it on a ticket", icon: "confirmation_number", run: () => moveDialog(item, "allocate", refresh) },
          { label: "Install it", icon: "location_on", run: () => moveDialog(item, "install", refresh) },
          { label: "Move it to stock", icon: "inventory_2", run: () => moveDialog(item, "move", refresh) },
          { label: "Mark as faulty, removed or returned", icon: "warning_amber", run: () => moveDialog(item, "status", refresh) }]) }, "Move or use", icon("arrow_drop_down")) : null,
        edit ? h("button", { class: "btn", type: "button", onclick: () => itemDialog(item, refresh) }, icon("edit"), "Edit") : null,
        can("inventory.delete") ? h("button", { class: "icon-btn", type: "button", "aria-label": "More", "aria-haspopup": "true", onclick: (ev) => menu(ev.currentTarget, [
          { label: "Delete item", icon: "delete", danger: true, run: async () => {
            if (!await confirmAsk(`Delete ${item.name}?`, "Its photos, documents, logins and history go too. This can't be undone.", "Delete item", { danger: true })) return;
            try { await api("DELETE", base); toast("Item deleted."); location.hash = "#/inventory"; } catch (e) { showError(e); }
          } }]) }, icon("more_vert")) : null)),
    h("div", { class: "work" }, item.notes ? h("p", { class: "prose", text: item.notes }) : null,
      tabset(tabs, tab, (k) => { tab = k; draw(); }), ({ history: drawHistory, photos: drawPhotos, documents: drawDocuments, logins: drawLogins,
        configs: drawConfigs, checklists: drawChecklists })[tab]()),
    h("aside", { "aria-label": "Details" }, item.is_low ? h("div", { class: "notice", text: `Low stock: at or under ${item.low_stock} ${item.unit}.` }) : null,
      fact("Kept in", item.status === "in_stock" && item.stock_place ? item.stock_place.name : null),
      fact("Site", item.site ? h("a", { href: `#/site/${item.site.id}`, text: item.site.name }) : null), fact("Spot", item.install_location),
      fact("Ticket", item.ticket ? h("a", { href: `#/ticket/${item.ticket.id}`, text: `${item.ticket.number} ${item.ticket.title}` }) : null),
      fact("Installed", item.installed_at ? when(item.installed_at) : null), fact("Category", item.category && item.category.name),
      fact("Maker", item.manufacturer), fact("Model", item.model), fact("Part no.", item.part_number),
      fact("Serial", item.serial ? h("span", { class: "mono", text: item.serial }) : null),
      fields.map((f) => fact(f.label, f.type === "yes_no" ? (String(item.fields[f.key]) === "true" ? "Yes" : "No") : `${item.fields[f.key]}${f.unit ? ` ${f.unit}` : ""}`)),
      fact("Tags", item.tags.map((x) => `#${x}`).join(" "))));
  }
  const adder = (label, ic, fn) => edit ? h("div", { class: "actions" }, h("button", { class: "btn small", type: "button", onclick: (ev) => act(ev.currentTarget, fn) }, icon(ic), label)) : null;
  const drawHistory = () => h("ol", { class: "log" }, item.history.map((e) => h("li", { class: "change" }, icon("history"), h("span", {}, h("span", { class: "who", text: historyLine(e) }), e.by ? ` by ${e.by}` : ""),
    h("time", { datetime: e.at, title: new Date(e.at).toLocaleString(), text: ago(e.at) }))));
  const drawPhotos = () => [adder("Add photos", "photo_camera", () => addTo(`${base}/media`, { accept: "image/*,video/*" })),
    item.media_list.length ? shots(item.media_list, edit ? refresh : null) : empty("No photos yet", "The first one is shown beside the item in lists.")];
  const drawDocuments = () => [adder("Add documents", "attach_file", () => addTo(`${base}/documents`, {})),
    item.documents.length ? h("ul", { class: "list" }, item.documents.map((x) => {
      const shown = x.content_type === "application/pdf" || x.content_type.startsWith("image/");
      return h("li", { class: "row" }, icon(x.content_type === "application/pdf" ? "picture_as_pdf" : "description"), h("span", { class: "grow" },
        h("a", { href: "#", text: x.title, onclick: (ev) => { ev.preventDefault(); openFile(`/api/documents/${x.id}/file`, { save: !shown, name: x.filename }).catch(showError); } }),
        h("span", { class: "sub", text: [x.filename, fmtBytes(x.size), x.shared ? "for every item of this model" : null].filter(Boolean).join(", ") })),
      edit ? h("button", { class: "icon-btn", type: "button", "aria-label": `Delete ${x.title}`, title: "Delete", onclick: async () => {
        if (!await confirmAsk("Delete this document?", x.title, "Delete", { danger: true })) return;
        try { await api("DELETE", `/api/documents/${x.id}`); await refresh(); } catch (e) { showError(e); }
      } }, icon("delete")) : null);
    })) : empty("No documents yet", "Manuals, certificates, datasheets.")];
  const drawLogins = () => [adder("Add login", "key", async () => loginDialog(base, null, refresh)),
    item.logins.length ? h("ul", { class: "list" }, item.logins.map((x) => {
      const secret = h("span", { class: "mono", text: x.has_secret ? "••••••••" : "" });
      let shown = null;
      const hide = () => { shown = null; secret.textContent = "••••••••"; eye.replaceChildren(icon("visibility")); eye.setAttribute("aria-label", "Show password"); };
      const get = async () => shown || (await api("POST", `/api/logins/${x.id}/reveal`)).secret;
      const eye = h("button", { class: "icon-btn", type: "button", "aria-label": "Show password", title: "Show or hide. Each time it's shown is written in the audit log.",
        onclick: (ev) => act(ev.currentTarget, async () => {
          if (shown !== null) { hide(); return; }
          shown = await get();
          secret.textContent = shown;
          eye.replaceChildren(icon("visibility_off"));
          eye.setAttribute("aria-label", "Hide password");
          later(() => { if (shown !== null) hide(); }, 30000); // not left on the screen
        }) }, icon("visibility"));
      return h("li", { class: "row" }, h("span", { class: "grow" }, h("span", { class: "title", text: x.label }), h("span", { class: "sub", text: [x.address, x.note].filter(Boolean).join(", ") }),
        h("span", {}, x.username, x.username && x.has_secret ? "  " : "", secret)),
      x.username ? h("button", { class: "btn text small", type: "button", text: "Copy name", onclick: () => copy(x.username) }) : null,
      x.has_secret ? [h("button", { class: "btn text small", type: "button", text: "Copy password", onclick: (ev) => act(ev.currentTarget, async () => copy(await get())) }), eye] : null,
      edit ? h("button", { class: "icon-btn", type: "button", "aria-label": `Edit ${x.label}`, title: "Edit", onclick: () => loginDialog(base, x, refresh) }, icon("edit")) : null);
    })) : empty("No logins yet", "Passwords are stored encrypted, and each time one is shown is written down.")];
  const drawConfigs = () => [adder("Save a configuration", "upload_file", async () => configDialog(base, refresh)),
    item.configs.length ? h("ul", { class: "list" }, item.configs.map((x) => h("li", { class: "row" }, icon("dns"), h("span", { class: "grow" }, h("span", { class: "title", text: x.name }),
      h("span", { class: "sub", text: [`Version ${x.version}`, when(x.created_at), x.by, x.note].filter(Boolean).join(", ") })),
    h("button", { class: "btn small", type: "button", text: x.versions > 1 ? `All ${x.versions} versions` : "Open", onclick: () => versions(x.name).catch(showError) }))))
      : empty("No configurations yet", "Keep a copy of a router's or inverter's settings. Every version is kept.")];
  async function versions(name) {
    const list = await api("GET", `${base}/configs/${encodeURIComponent(name)}`);
    const d = openDialog(name, list.map((x, n) => h("details", { open: n === 0 }, h("summary", { text: `Version ${x.version}, ${when(x.created_at)}${x.by ? ` by ${x.by}` : ""}${x.note ? `: ${x.note}` : ""}` }),
      x.kind === "text" ? h("pre", { class: "details", text: x.body }) : h("p", { class: "muted", text: `${x.filename}, ${fmtBytes(x.size)}` }),
      h("div", { class: "actions" }, h("button", { class: "btn small", type: "button", onclick: () => openFile(`/api/configs/${x.id}/download`, { save: true, name: x.filename || `${x.name}-v${x.version}.txt` }).catch(showError) }, icon("download"), "Save"),
        x.kind === "text" ? h("button", { class: "btn text small", type: "button", text: "Copy", onclick: () => copy(x.body) }) : null))));
    d.dlg.classList.add("wide");
  }
  const drawChecklists = () => [h("p", { class: "muted small gap-top", text: "Checklists are filled in on the phone." }), h("ul", { class: "list" }, item.checklists.map((x) => h("li", { class: "row" },
    icon(x.status === "done" ? "task_alt" : "checklist"), h("span", { class: "grow" }, h("span", { class: "title", text: x.name }),
      h("span", { class: "sub", text: x.status === "done" ? `Finished${x.completed_at ? ` ${when(x.completed_at)}` : ""}` : `${x.answered} of ${x.total} answered` })))))];
  draw();
}

function loginDialog(base, x, done) {
  const err = formError();
  const text = (v, max) => h("input", { type: "text", maxlength: max, value: v, autocomplete: "off", spellcheck: "false" });
  const label = h("input", { type: "text", maxlength: "100", required: true, value: x ? x.label : "" });
  const [user, address, note] = [text(x ? x.username : "", "200"), text(x ? x.address : "", "300"), text(x ? x.note : "", "500")];
  const secret = h("input", { type: "password", maxlength: "500", autocomplete: "new-password" });
  const d = openDialog(x ? "Edit login" : "New login", onSubmit(h("form", {}, field("What it's for", label), field("Username", user),
    field("Password", secret, x && x.has_secret ? "Leave empty to keep the one that's stored." : null), field("Address", address), field("Note", note), err,
    h("div", { class: "actions end" }, x ? h("button", { class: "btn text danger", type: "button", text: "Delete", onclick: async () => {
      if (!await confirmAsk("Delete this login?", x.label, "Delete", { danger: true })) return;
      try { await api("DELETE", `/api/logins/${x.id}`); d.close(); await done(); } catch (e) { showError(e); }
    } }) : null, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
    await api(x ? "PUT" : "POST", x ? `/api/logins/${x.id}` : `${base}/logins`, { label: label.value.trim(), username: user.value.trim(), address: address.value.trim(),
      note: note.value.trim(), secret: secret.value || (x ? null : "") });
    d.close();
    await done();
  }));
  label.focus();
}

function configDialog(base, done) {
  const err = formError();
  const name = h("input", { type: "text", maxlength: "100", required: true });
  const body = h("textarea", { rows: "8", class: "mono", spellcheck: "false" });
  const file = h("input", { type: "file" });
  const note = h("input", { type: "text", maxlength: "300" });
  const d = openDialog("Save a configuration", onSubmit(h("form", {}, field("Name", name, "The same name again makes a new version."), field("Paste it here", body), field("Or pick a file", file),
    field("Note (optional)", note), err, h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
    if (file.files.length) await upload(`${base}/configs/file`, [file.files[0]], { name: name.value.trim(), note: note.value.trim() });
    else if (body.value) await api("POST", `${base}/configs`, { name: name.value.trim(), body: body.value, note: note.value.trim() });
    else throw new Error("Paste the configuration or pick a file.");
    d.close();
    await done();
  }));
  name.focus();
}

// Adding, changing, moving -------------------------------------------------------------------------------------------

async function itemDialog(item, done) {
  try { await loadMeta(true); } catch (e) { showError(e); return; }
  const i = item || { name: "", category: null, manufacturer: "", model: "", part_number: "", serial: "", quantity: 1, unit: "pcs", status: "in_stock", stock_place: null,
    site: null, install_location: "", low_stock: null, notes: "", fields: {}, tags: [] };
  const err = formError();
  const text = (v, attrs = {}) => h("input", { type: "text", maxlength: "100", value: v || "", ...attrs });
  const name = text(i.name, { maxlength: "200", required: true });
  const [maker, model, part, serial, spot] = [text(i.manufacturer, { list: "makers" }), text(i.model), text(i.part_number), text(i.serial), text(i.install_location, { maxlength: "200" })];
  const amount = h("input", { type: "number", min: "0.001", step: "any", value: i.quantity, required: true });
  const unit = text(i.unit, { list: "units", required: true, maxlength: "20" });
  const low = h("input", { type: "number", min: "0", step: "any", value: i.low_stock ?? "" });
  const notes = h("textarea", { rows: "3", value: i.notes });
  const place = chooser("Kept in", { options: placeOptions(), value: i.stock_place && i.stock_place.id, none: "Not set" });
  const site = can("sites.view") ? chooser("Site", { options: siteOptions, value: i.site && i.site.id, none: "No site" }) : null;
  const tags = chooser("Tags", { options: meta.tags.map((t) => ({ value: t, label: t })), multi: true, value: i.tags, none: "No tags", create: (t) => `Add "${t}"` });
  const extra = h("div", {});
  let inputs = [];
  const drawFields = (id) => {
    const cat = meta.categories.find((c) => c.id === id);
    inputs = (cat ? cat.fields : []).map((f) => {
      const v = i.fields[f.key];
      const el = f.type === "choice" || f.type === "yes_no" ? h("select", {}, ["", ...(f.type === "choice" ? f.options : ["true", "false"])].map((o) => h("option", { value: o,
        text: o === "" ? "Not set" : f.type !== "yes_no" ? o : o === "true" ? "Yes" : "No", selected: String(v ?? "") === o })))
        : h("input", { type: f.type === "number" ? "number" : f.type === "date" ? "date" : "text", step: "any", value: v ?? "" });
      return [f, el];
    });
    clear(extra, inputs.length ? h("div", { class: "two" }, inputs.map(([f, el]) => field(f.unit ? `${f.label} (${f.unit})` : f.label, el))) : null);
  };
  const category = chooser("Category", { options: categoryOptions(), value: i.category && i.category.id, none: "None", onChange: drawFields });
  drawFields(category.value);
  const form = h("form", {}, field("Name", name), category.el, h("div", { class: "two" }, field("Maker", maker), field("Model", model), field("Part number", part), field("Serial number", serial),
    field("Amount", amount, "One device with a serial number is always 1."), field("Unit", unit), place.el, field("Warn at or under", low)),
  extra, item && item.status !== "in_stock" ? h("div", { class: "two" }, site ? site.el : null, field("Spot", spot)) : null, tags.el, field("Notes", notes),
  h("datalist", { id: "makers" }, meta.manufacturers.map((m) => h("option", { value: m }))), h("datalist", { id: "units" }, meta.units.map((u) => h("option", { value: u }))), err,
  h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" })));
  const d = openDialog(item ? "Edit item" : "New item", onSubmit(form, err, async () => {
    const fields = { ...i.fields };
    for (const [f, el] of inputs) {
      fields[f.key] = el.value === "" ? null : f.type === "number" ? Number(el.value) : el.value; // as the phone saves them
    }
    const saved = await api(item ? "PUT" : "POST", item ? `/api/items/${item.id}` : "/api/items", { name: name.value.trim(), category_id: category.value, manufacturer: maker.value.trim(),
      model: model.value.trim(), part_number: part.value.trim(), serial: serial.value.trim() || null, quantity: Number(amount.value), unit: unit.value.trim(), status: i.status,
      stock_place_id: place.value, site_id: site ? site.value : i.site && i.site.id, install_location: spot.value.trim(), low_stock: low.value === "" ? null : Number(low.value),
      notes: notes.value, fields, tags: tags.value, ...(item ? { quantity_was: item.quantity } : {}) });
    d.close();
    if (item) await done(); else location.hash = `#/item/${saved.id}`;
  }));
  name.focus();
}

/** Onto a ticket, installed, back to stock, or marked faulty: all of it or part of it. */
function moveDialog(item, action, done) {
  const err = formError();
  const whole = item.serial || item.quantity === 1;
  const amount = h("input", { type: "number", min: "0.001", max: item.quantity, step: "any", value: item.quantity, required: true });
  const note = h("input", { type: "text", maxlength: "500" });
  const ticket = chooser("Ticket", { options: () => ticketOptions(), value: item.ticket && item.ticket.id, none: action === "install" ? "No ticket" : "Pick a ticket", required: action === "allocate" });
  const site = can("sites.view") ? chooser("Site", { options: siteOptions, value: item.site && item.site.id, none: "The ticket's site" }) : null;
  const spot = h("input", { type: "text", maxlength: "200", value: item.install_location });
  const place = chooser("Stock place", { options: placeOptions(), none: "Pick a place", required: true });
  const mark = chooser("Mark as", { options: ["faulty", "removed", "returned", "in_stock"].map((value) => ({ value, label: STATUS[value] })), value: "faulty", required: true });
  const title = { allocate: "Put it on a ticket", install: "Install it", move: "Move it to stock", status: "Mark it" }[action];
  const d = openDialog(title, onSubmit(h("form", {}, h("p", { class: "muted", text: `${item.name}${item.serial ? "" : `, ${qty(item)}`}` }),
    whole ? null : field(`How much (${item.unit})`, amount, "Taking part of it leaves the rest where it is."),
    action === "allocate" ? ticket.el : null, action === "install" ? [ticket.el, site ? site.el : null, field("Spot (optional)", spot, "Like: distribution board, slot 4")] : null,
    action === "move" ? place.el : null, action === "status" ? mark.el : null, field("Note (optional)", note), err,
    h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
    if (action === "allocate" && !ticket.value) throw new Error("Pick the ticket first.");
    if (action === "move" && !place.value) throw new Error("Pick the stock place first.");
    const body = { action, quantity: whole ? null : Number(amount.value), note: note.value.trim() };
    if (action === "allocate" || action === "install") body.ticket_id = ticket.value;
    if (action === "install") Object.assign(body, { site_id: site ? site.value : null, install_location: spot.value.trim() });
    if (action === "move") body.stock_place_id = place.value;
    if (action === "status") body.status = mark.value;
    const r = await api("POST", `/api/items/${item.id}/action`, body);
    d.close();
    if (r.item.id !== item.id && location.hash === `#/item/${item.id}`) toast(`${qty(r.item)} moved. The rest is still here.`);
    await done();
  }));
}

/** From a ticket: pick something from stock for it. */
export async function partDialog(t, done) {
  let items;
  try { [items] = await Promise.all([api("GET", "/api/items?status=in_stock&limit=1000&sort=name"), loadMeta()]); } catch (e) { showError(e); return; }
  const err = formError();
  let item = null;
  const amount = h("input", { type: "number", min: "0.001", step: "any", value: "1" });
  const left = h("span", { class: "hint" });
  const how = h("input", { type: "checkbox", checked: false });
  const spot = h("input", { type: "text", maxlength: "200" });
  const spotField = field("Spot (optional)", spot);
  const note = h("textarea", { rows: "2", maxlength: "500" });
  spotField.hidden = true;
  how.addEventListener("change", () => { spotField.hidden = !how.checked; });
  const amountField = h("label", { class: "field", hidden: true }, h("span", { text: "How much" }), amount, left);
  const part = chooser("Item", { none: "Pick from stock", required: true, options: items.map((i) => ({ value: i.id, label: i.name,
    sub: [i.serial ? `Serial ${i.serial}` : qty(i), i.stock_place && i.stock_place.name].filter(Boolean).join(", ") })), onChange: (v) => {
    item = items.find((i) => i.id === v);
    amountField.hidden = !item || !!item.serial;
    if (item) { amount.max = item.quantity; amount.value = Math.min(1, item.quantity); left.textContent = `${qty(item)} in stock`; }
  } });
  const d = openDialog(`Add a part to ${t.number}`, onSubmit(h("form", {}, items.length ? null : h("div", { class: "notice", text: "Nothing is in stock." }), part.el, amountField,
    h("label", { class: "check" }, how, h("span", {}, "It's installed already", h("span", { class: "hint", text: "Otherwise it's set aside for this ticket." }))), spotField, field("Note (optional)", note), err,
    h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Add part" }))), err, async () => {
    if (!item) throw new Error("Pick an item first.");
    await api("POST", `/api/items/${item.id}/action`, { action: how.checked ? "install" : "allocate", ticket_id: t.id, quantity: item.serial ? null : Number(amount.value),
      ...(how.checked ? { install_location: spot.value.trim() } : {}), note: note.value.trim() });
    d.close();
    await done();
  }));
}

/** Categories and stock places: names here; the extra fields of a category and its checklists are set on the phone. */
function listsDialog() {
  const box = h("div", {});
  const d = openDialog("Categories and places", box);
  d.dlg.addEventListener("close", () => { if (location.hash.startsWith("#/inventory")) reload(); });
  const again = async () => { await loadMeta(true); draw(); };
  const ask = (title, value, save, remove, more = null) => {
    const err = formError();
    const name = h("input", { type: "text", maxlength: "100", required: true, value });
    const q = openDialog(title, onSubmit(h("form", {}, field("Name", name), more, err, h("div", { class: "actions end" },
      remove ? h("button", { class: "btn text danger", type: "button", text: "Delete", onclick: async () => {
        if (!await confirmAsk(`Delete ${value}?`, "Items in it move up to the category above, or have none.", "Delete", { danger: true })) return;
        try { await remove(); q.close(); await again(); } catch (e) { showError(e); }
      } }) : null, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => { await save(name.value.trim()); q.close(); await again(); }));
    name.focus();
  };
  const category = (c) => {
    const parent = chooser("Inside", { options: categoryOptions().filter((o) => !c || o.value !== c.id), value: c ? c.parent_id : null, none: "Nothing, on its own" });
    ask(c ? "Edit category" : "New category", c ? c.name : "", (name) => api(c ? "PUT" : "POST", c ? `/api/categories/${c.id}` : "/api/categories",
      { name, parent_id: parent.value, fields: c ? c.fields : [], checklists: c ? c.checklists : [] }), c ? () => api("DELETE", `/api/categories/${c.id}`) : null, parent.el);
  };
  const place = (p) => {
    const kinds = chooser("Kind", { options: [{ value: "store", label: "Store room" }, { value: "vehicle", label: "Vehicle" }, { value: "other", label: "Other" }], value: p ? p.kind : "store", required: true });
    ask(p ? "Edit stock place" : "New stock place", p ? p.name : "", (name) => api(p ? "PUT" : "POST", p ? `/api/stock-places/${p.id}` : "/api/stock-places",
      { name, kind: kinds.value, archived: false }), null, kinds.el);
  };
  const row = (label, sub, fn) => h("li", {}, h("button", { class: "row", type: "button", onclick: fn }, h("span", { class: "grow" }, h("span", { class: "title", text: label }), sub ? h("span", { class: "sub", text: sub }) : null), icon("chevron_right")));
  function draw() {
    const count = (id) => (meta.categories.find((c) => c.id === id) || { items: 0 }).items;
    clear(box, h("div", { class: "page-head" }, h("h2", { text: "Categories" }), h("button", { class: "btn small", type: "button", onclick: () => category(null) }, icon("add"), "Category")),
      h("ul", { class: "list" }, categoryOptions().map((o) => row(o.label, count(o.value) ? plural(count(o.value), "item") : null, () => category(meta.categories.find((c) => c.id === o.value))))),
      h("div", { class: "page-head gap-top" }, h("h2", { text: "Stock places" }), h("button", { class: "btn small", type: "button", onclick: () => place(null) }, icon("add"), "Place")),
      h("ul", { class: "list" }, meta.stock_places.map((p) => row(p.name, { store: null, vehicle: "Vehicle", other: null }[p.kind], () => place(p)))));
  }
  draw();
}
