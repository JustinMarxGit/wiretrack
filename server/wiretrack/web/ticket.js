/* One ticket: what happened on the left, its details on the right, each changed where it's shown. */

import { act, api, can, clear, confirmAsk, copy, field, formError, h, icon, initials, later, me, onSubmit, openDialog,
  pageGen, showError, toast } from "./core.js";
import { S, ago, choose, clock, dayName, dot, due, duration, empty, isoDay, mediaUrl, menu, openFile, peopleOptions, pickFiles,
  picture, plural, priority, priorityLabel, priorityOptions, qty, queueOptions, siteOptions, status, statusBlocked, statusDef,
  statusNeedsNote, statusOptions, tabset, tagOptions, ticketOptions, upload, when } from "./ui.js";
import { sendDialog } from "./tickets.js";
import { entryDialog } from "./time.js";
import { todoDialog } from "./plan.js";
import { itemStatus, partDialog } from "./inventory.js";

const drafts = new Map(); // notes being written, kept while looking at another ticket
let tab = "activity";
let tabOf = null; // the ticket that tab was picked on

const EVENT_ICON = { created: "add_box", status: "task_alt", priority: "keyboard_double_arrow_up", assigned: "person_outline",
  sent: "send", site: "location_on", due: "event", tags: "label", edited: "edit", absorbed: "call_merge",
  absorbed_into: "call_merge", separated: "call_merge", separated_out: "call_merge", linked: "link", unlinked: "link",
  part: "inventory_2", time: "access_time", recurring: "refresh", queue: "move_to_inbox", rule: "schedule" };

/** The same sentences as on the phone (eventText in TicketCollab.kt). */
function eventText(e) {
  const d = e.details || {};
  switch (e.action) {
    case "created": return "opened the ticket";
    case "status": return `set the status to ${d.label || d.to}`;
    case "priority": return `set the priority to ${priorityLabel(d.to).toLowerCase()}`;
    case "assigned": return d.to ? `assigned it to ${d.to}` : "took it off everyone";
    case "sent": return `sent it to ${d.to}`;
    case "site": return d.to ? `moved it to ${d.to}` : "removed the site";
    case "due": return d.date ? `set it due ${dayName(d.date)}${d.time ? ` ${d.time}` : ""}` : "removed the due date";
    case "tags": return `set the tags: ${(d.tags || []).join(", ") || "none"}`;
    case "edited": return "changed the title or description";
    case "absorbed": return `absorbed ${d.number} ${d.title || ""}`.trim();
    case "absorbed_into": return `absorbed this into ${d.number}`;
    case "separated": return `separated it from ${d.number} again`;
    case "separated_out": return `separated ${d.number} out again`;
    case "linked": return d.kind === "follow_up" ? `marked it as a follow-up of ${d.number}`
      : d.kind === "followed_up_by" ? `marked ${d.number} as a follow-up of this` : `linked it to ${d.number}`;
    case "unlinked": return `unlinked ${d.number}`;
    case "part": return `${d.how === "installed" ? "installed" : "added"} ${d.amount} ${d.name}${d.spot ? ` at ${d.spot}` : ""}`;
    case "time": return d.running ? (d.who === e.actor ? "started the timer" : `started the timer for ${d.who}`)
      : `logged ${d.minutes === null || d.minutes === undefined ? "time" : duration(d.minutes)}${d.who === e.actor ? "" : ` for ${d.who}`}`;
    case "recurring": return `made by the recurring ticket "${d.name}"`;
    case "queue": return d.to ? `put it in the ${d.to} queue` : "took it out of its queue";
    case "rule": {
      const hrs = Number(d.hours);
      return `noticed it had waited ${!hrs ? "too long" : hrs >= 24 && hrs % 24 === 0 ? plural(hrs / 24, "day")
        : plural(Math.floor(hrs), "hour")}${d.name ? ` (rule: ${d.name})` : ""}`;
    }
    default: return e.action.replace(/_/g, " ");
  }
}

const starts = (p, text) => [p.username, ...p.name.split(" ")].some((w) => w.toLowerCase().startsWith(text.toLowerCase()));

export function askNote(title, text) {
  return new Promise((resolve) => {
    let note = null;
    const err = formError();
    const body = h("textarea", { required: true, maxlength: "20000" });
    const d = openDialog(title, onSubmit(h("form", {}, field(text, body), err,
      h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
      note = body.value.trim();
      if (!note) throw new Error("Write a short note first.");
      d.close();
    }));
    d.dlg.addEventListener("close", () => resolve(note));
    body.focus();
  });
}

export async function pageTicket(main, id) {
  const gen = pageGen;
  let t = await api("GET", `/api/tickets/${encodeURIComponent(id)}`);
  if (gen !== pageGen) return;
  const base = `/api/tickets/${t.id}`;
  const editable = can("tickets.edit");
  if (tabOf !== t.id) { tab = "activity"; tabOf = t.id; }
  window.dispatchEvent(new CustomEvent("wt:opened", { detail: { id: t.id, number: t.number, title: t.title } }));
  api("POST", "/api/inbox/read", { ticket_id: t.id }).then((r) => { if (r.read) window.dispatchEvent(new Event("wt:counts")); },
    () => {});

  let times = null;
  let parts = null;
  let summary = null;
  const headBox = h("header", {});
  const topBox = h("div", {});
  const composeBox = h("div", {});
  const tabsBox = h("div", {});
  const listBox = h("div", {});
  const side = h("aside", { "aria-label": "Details" });
  clear(main, h("div", { class: "record" }, headBox, h("div", { class: "work" }, topBox, composeBox, tabsBox, listBox), side));

  /** Everything again from the server; what's being typed in the note box stays. */
  async function refresh() {
    const got = await api("GET", base);
    if (gen !== pageGen) return;
    const retitled = got.title !== t.title;
    t = got;
    if (retitled) window.dispatchEvent(new CustomEvent("wt:opened", { detail: { id: t.id, number: t.number, title: t.title } }));
    draw();
    loadExtras();
  }
  async function change(body, words) {
    try {
      await api("PATCH", base, body);
      if (words) toast(words);
      window.dispatchEvent(new Event("wt:counts"));
      await refresh();
      return true;
    } catch (e) {
      showError(e);
      return false;
    }
  }
  async function setStatus(key) {
    const body = { status: key };
    if (statusNeedsNote(key)) {
      const note = await askNote(`Set to ${statusDef(key).label}`, "This status needs a note");
      if (!note) return;
      body.note = note;
    }
    await change(body);
  }

  // The top: number, title, and what you do most
  function drawHead() {
    const running = S.timer && S.timer.ticket_id === t.id;
    clear(headBox,
      h("div", { class: "what" }, h("div", { class: "no" }, t.number, status(t.status),
        t.priority === "high" || t.priority === "urgent" ? priority(t.priority) : null),
      h("h1", { text: t.title })),
      h("div", { class: "do" },
        can("time.track") ? h("button", { class: running ? "btn primary" : "btn", type: "button", onclick: (ev) => act(ev.currentTarget, async () => {
          await api("POST", running ? "/api/time/timer/stop" : "/api/time/timer/start", running ? undefined : { ticket_id: t.id });
          window.dispatchEvent(new Event("wt:timer"));
          await refresh();
        }) }, icon(running ? "stop" : "play_arrow"), running ? "Stop timer" : "Start timer") : null,
        h("button", { class: "btn", type: "button", title: "Open the job report as a PDF",
          onclick: () => openFile(`${base}/report.pdf`).catch(showError) }, icon("picture_as_pdf"), "Job report"),
        h("button", { class: "icon-btn", type: "button", "aria-label": "More", title: "More", "aria-haspopup": "true",
          onclick: (ev) => more(ev.currentTarget) }, icon("more_vert"))));
  }
  function more(btn) {
    menu(btn, [
      editable && { label: "Edit title and description", icon: "edit", run: edit },
      editable && { label: "Send to someone", icon: "send", run: () => sendDialog(`Send ${t.number}`, async (user, message) => {
        await api("POST", `${base}/send`, { user_id: user, message });
        toast("Sent.");
        await refresh();
      }) },
      { label: t.following ? "Stop following" : "Follow", icon: "notifications",
        sub: t.following ? null : "Be told when something changes", run: follow },
      { label: "Put it in my plan", icon: "event_note", run: () => todoDialog(null, { ticket: t }) },
      editable && { label: "Edit the job report", icon: "edit_note", run: () => jobCard(t) },
      editable && { label: "Link another ticket", icon: "link", run: link },
      editable && t.site && !t.absorbed_into && { label: "Absorb a ticket at this site", icon: "call_merge", run: absorb },
      { label: "Copy link", icon: "content_copy", run: () => copy(`${location.origin}/#/ticket/${t.id}`) },
      can("tickets.delete") && { label: "Delete ticket", icon: "delete", danger: true, run: remove },
    ]);
  }
  async function follow() {
    try {
      await api(t.following ? "DELETE" : "POST", `${base}/follow`);
      await refresh();
    } catch (e) { showError(e); }
  }
  function edit() {
    const err = formError();
    const title = h("input", { type: "text", maxlength: "200", required: true, value: t.title });
    const text = h("textarea", { maxlength: "20000", rows: "9", value: t.description });
    const d = openDialog(`Edit ${t.number}`, onSubmit(h("form", {}, field("Title", title), field("What needs doing", text), err,
      h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
      await api("PATCH", base, { title: title.value.trim(), description: text.value });
      d.close();
      await refresh();
    }));
  }
  async function link() {
    const options = (await ticketOptions("").catch((e) => { showError(e); return []; })).filter((o) => o.value !== t.id);
    const anchor = headBox.querySelector(".icon-btn");
    choose(anchor, { options, placeholder: "Find a ticket", onPick: (other, o) => menu(anchor, [
      { label: "Just related", icon: "link", sub: o.label, run: () => doLink(other, "related") },
      { label: "This is a follow-up of it", icon: "refresh", sub: o.label, run: () => doLink(other, "follow_up") }]) });
  }
  async function doLink(other, kind) {
    try { await api("POST", `${base}/links`, { to_id: other, kind }); await refresh(); } catch (e) { showError(e); }
  }
  async function absorb() {
    try {
      const options = (await ticketOptions(`open=true&site_id=${t.site.id}`)).filter((o) => o.value !== t.id);
      if (!options.length) { toast(`No other open tickets at ${t.site.name}.`); return; }
      choose(headBox.querySelector(".icon-btn"), { options, placeholder: "Find a ticket", onPick: async (other, o) => {
        if (!await confirmAsk("Absorb this ticket?", `${o.label} closes and is listed in this one. Everything on it stays, ` +
          "and it can be separated again.", "Absorb")) return;
        try { await api("POST", `${base}/absorb`, { ticket_ids: [other] }); await refresh(); } catch (e) { showError(e); }
      } });
    } catch (e) { showError(e); }
  }
  function remove() {
    const err = formError();
    const typed = h("input", { type: "text", autocomplete: "off", required: true });
    const d = openDialog(`Delete ${t.number}?`, onSubmit(h("form", {},
      h("p", { text: "Its notes, photos and history go too. Time that was logged stays. This can't be undone." }),
      field(`Type ${t.number} to delete it`, typed), err,
      h("div", { class: "actions end" }, h("button", { class: "btn danger", type: "submit", text: "Delete ticket" }))), err, async () => {
      await api("DELETE", `${base}?confirm=${encodeURIComponent(typed.value.trim())}`);
      d.close();
      toast(`${t.number} deleted.`);
      window.dispatchEvent(new CustomEvent("wt:closed", { detail: t.id }));
      location.hash = "#/tickets";
    }));
  }

  function drawTop() {
    clear(topBox,
      t.absorbed_into ? h("div", { class: "notice line" }, h("span", { class: "grow" }, "Absorbed into ",
        h("a", { href: `#/ticket/${t.absorbed_into.id}`, text: `${t.absorbed_into.number} ${t.absorbed_into.title}` })),
      editable ? h("button", { class: "btn small", type: "button", text: "Separate again", onclick: (ev) => act(ev.currentTarget, async () => {
        await api("POST", `${base}/separate`);
        await refresh();
      }) }) : null) : null,
      t.description ? h("p", { class: "prose", text: t.description }) : null);
  }

  // Writing a note ------------------------------------------------------------------------------------
  function drawCompose() {
    if (!editable) return;
    const text = h("textarea", { placeholder: "Write a note. @name tells someone about it.", "aria-label": "New note",
      maxlength: "20000", value: drafts.get(t.id) || "" });
    const names = h("div", { class: "mentions", hidden: true });
    const chosen = h("div", { class: "files", hidden: true });
    let files = [];
    const drawFiles = () => {
      chosen.hidden = !files.length;
      clear(chosen, `${plural(files.length, "file")} to add: ${files.map((f) => f.name).join(", ")} `,
        h("button", { class: "btn text small", type: "button", text: "Remove", onclick: () => { files = []; drawFiles(); } }));
    };
    const grow = () => { text.style.height = "auto"; text.style.height = `${Math.min(text.scrollHeight + 2, 420)}px`; };
    const mention = () => {
      const m = /(^|\s)@([\w.-]*)$/.exec(text.value.slice(0, text.selectionStart));
      const found = m ? S.people.filter((p) => `${p.username} ${p.name}`.toLowerCase().includes(m[2].toLowerCase()))
        .sort((a, b) => starts(b, m[2]) - starts(a, m[2])).slice(0, 6) : [];
      names.hidden = !found.length;
      clear(names, found.map((p) => h("button", { class: "btn small", type: "button", text: p.name, onclick: () => {
        const at = text.selectionStart;
        const start = text.value.slice(0, at).replace(/@[\w.-]*$/, `@${p.username} `);
        text.value = start + text.value.slice(at);
        text.focus();
        text.setSelectionRange(start.length, start.length);
        names.hidden = true;
        drafts.set(t.id, text.value);
      } })));
    };
    text.addEventListener("input", () => { drafts.set(t.id, text.value); grow(); mention(); });
    text.addEventListener("paste", (ev) => {
      const pics = [...ev.clipboardData.files];
      if (pics.length) { ev.preventDefault(); files.push(...pics); drawFiles(); }
    });
    const send = h("button", { class: "btn primary small", type: "button", text: "Add note", onclick: () => act(send, async () => {
      const body = text.value.trim();
      if (!body && !files.length) { text.focus(); return; }
      if (body) {
        await api("POST", `${base}/notes`, { body });
        text.value = "";
        drafts.delete(t.id);
      }
      while (files.length) { await upload(`${base}/media`, [files[0]]); files.shift(); }
      drawFiles();
      grow();
      await refresh();
    }) });
    text.addEventListener("keydown", (ev) => { if (ev.key === "Enter" && (ev.ctrlKey || ev.metaKey)) send.click(); });
    const box = h("div", { class: "compose" }, text, names, chosen, h("div", { class: "bar" },
      h("button", { class: "btn text small", type: "button", onclick: async () => {
        files.push(...await pickFiles({ accept: "image/*,video/*" }));
        drawFiles();
      } }, icon("photo_camera"), "Photos"),
      can("time.track") ? h("button", { class: "btn text small", type: "button", onclick: () => entryDialog(null, { ticket: t, done: refresh }) },
        icon("more_time"), "Log time") : null,
      can("inventory.edit") ? h("button", { class: "btn text small", type: "button", onclick: () => partDialog(t, refresh) },
        icon("inventory_2"), "Add part") : null,
      h("span", { class: "push" }), send));
    box.addEventListener("dragover", (ev) => ev.preventDefault());
    box.addEventListener("drop", (ev) => { ev.preventDefault(); files.push(...ev.dataTransfer.files); drawFiles(); });
    clear(composeBox, box);
    requestAnimationFrame(grow);
  }

  // The tabs ---------------------------------------------------------------------------------------------
  function drawTabs() {
    const minutes = times && times.reduce((n, e) => n + e.minutes, 0);
    clear(tabsBox, tabset([["activity", "Activity"], ["notes", "Notes", t.notes_list.length],
      ["photos", "Photos", t.media_list.length], can("time.track") && ["time", "Time", minutes ? duration(minutes) : 0],
      can("inventory.view") && ["parts", "Parts", parts && parts.length]], tab, (k) => { tab = k; drawTabs(); }));
    clear(listBox, tab === "photos" ? drawPhotos() : tab === "time" ? drawTime() : tab === "parts" ? drawParts() : drawLog());
  }

  function drawLog() {
    const notes = t.notes_list.map((n) => ({ at: n.created_at, el: noteRow(n) }));
    const changes = tab === "notes" ? [] : t.history.map((e) => ({ at: e.created_at, el: h("li", { class: "change" },
      icon(EVENT_ICON[e.action] || "history"),
      h("span", {}, h("span", { class: "who", text: e.actor || "WireTrack" }), ` ${eventText(e)}`,
        e.details && e.details.message ? h("span", { text: `: ${e.details.message}` }) : null),
      h("time", { datetime: e.created_at, title: new Date(e.created_at).toLocaleString(), text: ago(e.created_at) })) }));
    const all = [...notes, ...changes].sort((a, b) => (a.at < b.at ? 1 : -1));
    return all.length ? h("ol", { class: "log" }, all.map((x) => x.el))
      : empty("No notes yet", "What you write here is for the team; it goes on the job report too.");
  }
  function noteRow(n) {
    const own = n.author_id === me.id || can("tickets.delete");
    return h("li", {}, h("span", { class: "avatar", "aria-hidden": "true", text: initials(n.author) }),
      h("span", { class: "who", text: n.author || "Someone who left" }),
      h("time", { datetime: n.created_at, title: new Date(n.created_at).toLocaleString(),
        text: ago(n.created_at) + (n.edited_at ? ", edited" : "") }),
      own && editable ? h("button", { class: "icon-btn", type: "button", "aria-label": "Edit or delete this note", "aria-haspopup": "true",
        onclick: (ev) => menu(ev.currentTarget, [{ label: "Edit", icon: "edit", run: () => editNote(n) },
          { label: "Delete", icon: "delete", danger: true, run: async () => {
            if (!await confirmAsk("Delete this note?", "It goes for everyone.", "Delete", { danger: true })) return;
            try { await api("DELETE", `/api/notes/${n.id}`); await refresh(); } catch (e) { showError(e); }
          } }]) }, icon("more_horiz")) : h("span", {}),
      h("div", { class: "prose" }, n.part ? h("span", { class: "muted", text: `${n.part.installed ? "Installed" : "Part"}: ${n.part.amount} ` +
        `${n.part.name}${n.part.spot ? ` at ${n.part.spot}` : ""}\n` }) : null, n.body));
  }
  function editNote(n) {
    const err = formError();
    const body = h("textarea", { rows: "8", required: true, maxlength: "20000", value: n.body });
    const d = openDialog("Edit note", onSubmit(h("form", {}, h("div", { class: "field" }, body), err,
      h("div", { class: "actions end" }, h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
      await api("PATCH", `/api/notes/${n.id}`, { body: body.value });
      d.close();
      await refresh();
    }));
  }
  function drawPhotos() {
    return t.media_list.length ? shots(t.media_list, editable ? refresh : null)
      : empty("No photos yet", editable ? "Add some with the note box above, or drop them on it." : "None were added.");
  }
  function drawTime() {
    if (!times) return h("p", { class: "loading", text: "Loading…" });
    if (!times.length) return empty("No time logged yet", "Start the timer above, or log time by hand.");
    return h("ul", { class: "list" }, times.map((e) => {
      const mine = e.user_id === me.id || can("time.edit_all");
      const inside = [h("span", { class: "grow" }, h("span", { class: "title", text: e.user }),
        h("span", { class: "sub", text: `${dayName(isoDay(new Date(e.started_at)))}, ${clock(e.started_at)} to ` +
          `${e.running ? "now" : clock(e.ended_at)}${e.note ? `. ${e.note}` : ""}` })),
      h("b", { class: "num", text: duration(e.minutes) })];
      return h("li", {}, mine ? h("button", { class: "row", type: "button", onclick: () => entryDialog(e, { done: refresh }) }, inside)
        : h("div", { class: "row" }, inside));
    }));
  }
  function drawParts() {
    if (!parts) return h("p", { class: "loading", text: "Loading…" });
    if (!parts.length) return empty("No parts yet", "Parts you take from the inventory for this job are listed here.");
    return h("ul", { class: "list" }, parts.map((p) => h("li", {}, h("a", { class: "row", href: `#/item/${p.id}` },
      p.photo ? picture(p.photo, p.photo_rev, { class: "thumb" }) : null,
      h("span", { class: "grow" }, h("span", { class: "title", text: p.name }),
        h("span", { class: "sub", text: [itemStatus(p.status), p.install_location, p.serial].filter(Boolean).join(", ") })),
      h("b", { class: "num", text: qty(p) })))));
  }

  // The details -------------------------------------------------------------------------------------------
  function prop(label, value, open) {
    const v = open && editable ? h("button", { class: "v", type: "button", "aria-haspopup": "true", "aria-label": `Change ${label.toLowerCase()}`,
      onclick: (ev) => Promise.resolve(open(ev.currentTarget)).catch(showError) },
    h("span", { class: "value" }, value), icon("expand_more")) : h("div", { class: "v" }, value);
    const mark = v.querySelector(":scope > .icon");
    if (mark) mark.classList.add("more");
    return h("div", { class: "prop" }, h("span", { class: "k", text: label }), v);
  }
  const none = (text) => h("span", { class: "muted", text });

  function drawSide() {
    const clearing = (label) => ({ value: null, label });
    clear(side,
      prop("Status", status(t.status), (b) => choose(b, { value: t.status, options: statusOptions().map((o) => {
        const why = statusBlocked(t, o.value, me.role.id);
        return { ...o, disabled: !!why, sub: why };
      }), onPick: setStatus })),
      prop("Assigned to", t.assignee ? t.assignee.name : none("Nobody"), (b) => choose(b, { value: t.assignee && t.assignee.id,
        options: [clearing("Nobody"), ...peopleOptions().sort((x, y) => (y.value === me.id) - (x.value === me.id))
          .map((o) => ({ ...o, disabled: o.value !== me.id && !can("tickets.assign") }))],
        onPick: (v) => change(v ? { assignee_id: v } : { clear_assignee: true }) })),
      prop("Priority", priority(t.priority) || "Normal", (b) => choose(b, { value: t.priority, options: priorityOptions(),
        onPick: (v) => change({ priority: v }) })),
      prop("Due", due(t) || none("No date"), dueDialog),
      prop("Site", t.site ? t.site.name : none("No site"), async (b) => choose(b, { value: t.site && t.site.id,
        options: [clearing("No site"), ...await siteOptions()], onPick: (v) => change(v ? { site_id: v } : { clear_site: true }) })),
      S.meta.queues.length ? prop("Queue", t.queue ? h("span", { class: "status" }, dot(t.queue.color), t.queue.name) : none("None"),
        (b) => choose(b, { value: t.queue && t.queue.id, options: [clearing("None"), ...queueOptions()],
          onPick: (v) => change(v ? { queue_id: v } : { clear_queue: true }) })) : null,
      prop("Tags", t.tags.length ? t.tags.map((x) => `#${x}`).join(" ") : none("None"), async (b) => choose(b, { multi: true, value: t.tags,
        options: await tagOptions(), create: (x) => `Add "${x}"`, placeholder: "Find or add a tag",
        onPick: (v) => change({ tags: v }) })),
      prop("Opened", `${when(t.created_at)}${t.created_by ? ` by ${t.created_by}` : ""}`),
      t.closed_at ? prop("Closed", when(t.closed_at)) : null,
      prop("Followers", t.followers.length ? t.followers.join(", ") : none("Nobody")),
      t.site && can("sites.view") ? siteBox() : null,
      summary && summary.todo.length ? [h("h2", { text: "Still to do" }),
        h("ul", { class: "list" }, summary.todo.map((x) => h("li", { class: "row", text: x })))] : null,
      t.links.length || t.absorbed.length ? [h("h2", { text: "Other tickets" }), h("ul", { class: "list" },
        t.links.map((l) => other(l.ticket, { related: "Related", follow_up_of: "This is a follow-up of it", followed_up_by: "Its follow-up" }[l.kind], l.id)),
        t.absorbed.map((x) => other(x, "Absorbed into this one")))] : null);
  }
  function siteBox() {
    const box = h("div", {});
    api("GET", `/api/sites/${t.site.id}`).then((s) => {
      const lines = [s.customer_name, s.address].filter(Boolean).join("\n");
      if (!lines && !s.customer_phone) return;
      clear(box, h("h2", { text: "At the site" }), lines ? h("p", { class: "prose", text: lines }) : null,
        s.customer_phone ? h("p", {}, h("a", { href: `tel:${s.customer_phone.replace(/[^\d+]/g, "")}`, text: s.customer_phone })) : null,
        h("a", { href: `#/site/${s.id}`, text: "Open site" }));
    }, () => {});
    return box;
  }
  const other = (x, words, linkId) => h("li", { class: "row" }, h("span", { class: "grow" },
    h("a", { href: `#/ticket/${x.id}`, text: x.title }),
    h("span", { class: "sub", text: `${words}, ${statusDef(x.status).label.toLowerCase()}` })),
  linkId && editable ? h("button", { class: "icon-btn", type: "button", title: "Unlink", "aria-label": `Unlink ${x.number}`,
    onclick: (ev) => act(ev.currentTarget, async () => { await api("DELETE", `/api/ticket-links/${linkId}`); await refresh(); }) },
  icon("close")) : null);

  function dueDialog() {
    const err = formError();
    const date = h("input", { type: "date", value: t.due_date || "" });
    const time = h("input", { type: "time", value: t.due_time || "" });
    const d = openDialog("Due", onSubmit(h("form", {}, h("div", { class: "two" }, field("Day", date), field("Time (optional)", time)), err,
      h("div", { class: "actions end" },
        t.due_date ? h("button", { class: "btn text", type: "button", text: "Remove date", onclick: async () => {
          if (await change({ clear_due_date: true })) d.close();
        } }) : null,
        h("button", { class: "btn primary", type: "submit", text: "Save" }))), err, async () => {
      if (!date.value) throw new Error("Pick a day.");
      await api("PATCH", base, { due_date: date.value, ...(time.value ? { due_time: time.value } : { clear_due_time: true }) });
      d.close();
      await refresh();
    }));
  }

  function draw() { drawHead(); drawTop(); drawTabs(); drawSide(); }
  let extras = 0;
  async function loadExtras() {
    const mine = ++extras;
    const [a, b, c] = await Promise.all([
      can("time.track") ? api("GET", `/api/time?ticket_id=${t.id}`).catch(() => []) : [],
      can("inventory.view") ? api("GET", `${base}/parts`).catch(() => []) : [],
      api("GET", `${base}/summary`).catch(() => null)]);
    if (gen !== pageGen || mine !== extras) return;
    [times, parts, summary] = [a, b, c];
    drawTabs();
    drawSide();
  }
  draw();
  drawCompose();
  await loadExtras();
  const tick = () => later(async () => {
    if (!document.hidden && !document.querySelector(".pop, dialog")) {
      try { if ((await api("GET", base)).rev !== t.rev) await refresh(); } catch { /* next time */ }
    }
    tick();
  }, 30000);
  if (gen === pageGen) tick();
}

// Photos ------------------------------------------------------------------------------------------------------

/** The grid of photos and videos of a ticket or an item. changed: called after one is turned or removed (null: look only). */
export function shots(list, changed) {
  return h("div", { class: "shots" }, list.map((m, i) => h("button", { class: "shot", type: "button",
    "aria-label": `${m.kind === "video" ? "Video" : "Photo"} ${i + 1} of ${list.length}`, onclick: () => viewer(list, i, changed) },
  m.has_thumb ? picture(m.id, m.rev) : null, m.kind === "video" ? icon("play_circle") : m.has_thumb ? null : icon("image"))));
}

function viewer(list, i, changed) {
  const box = h("div", {});
  const d = openDialog("Photo", box);
  d.dlg.classList.add("photo");
  const show = async (n) => {
    i = (n + list.length) % list.length;
    const m = list[i];
    const at = i;
    d.dlg.querySelector("h2").textContent = `${m.kind === "video" ? "Video" : "Photo"} ${i + 1} of ${list.length}`;
    const spot = h("div", {}, h("p", { class: "loading", text: "Loading…" }));
    clear(box, spot, m.caption ? h("p", { class: "gap-top", text: m.caption }) : null, h("div", { class: "actions" },
      list.length > 1 ? [h("button", { class: "btn small", type: "button", onclick: () => show(i - 1) }, icon("chevron_left"), "Previous"),
        h("button", { class: "btn small", type: "button", onclick: () => show(i + 1) }, "Next", icon("chevron_right"))] : null,
      h("button", { class: "btn text small", type: "button", onclick: () => openFile(`/api/media/${m.id}/file`, { save: true,
        name: `${m.id.slice(0, 8)}.${(m.content_type.split("/")[1] || "bin").replace("jpeg", "jpg")}` }).catch(showError) }, icon("download"), "Save"),
      changed && m.kind === "photo" ? h("button", { class: "btn text small", type: "button", onclick: async () => {
        try { list[i] = { ...m, ...await api("POST", `/api/media/${m.id}/rotate`, { degrees: 90 }) }; show(i); changed(); } catch (e) { showError(e); }
      } }, icon("rotate_right"), "Turn") : null,
      changed ? h("button", { class: "btn text small danger", type: "button", onclick: async () => {
        if (!await confirmAsk("Delete this photo?", "It goes for everyone.", "Delete", { danger: true })) return;
        try { await api("DELETE", `/api/media/${m.id}`); d.close(); changed(); } catch (e) { showError(e); }
      } }, icon("delete"), "Delete") : null));
    try {
      const url = await mediaUrl(m.id, "file", m.rev);
      if (at !== i) return;
      clear(spot, m.kind === "video" ? h("video", { src: url, controls: true }) : h("img", { src: url, alt: m.caption || "" }));
    } catch (e) { clear(spot, h("div", { class: "notice error", text: e.message })); }
  };
  d.dlg.addEventListener("keydown", (ev) => {
    if (ev.key === "ArrowLeft") show(i - 1);
    if (ev.key === "ArrowRight") show(i + 1);
  });
  show(i);
}

// What goes on the job report ------------------------------------------------------------------------------------

const SECTIONS = [["status", "Status"], ["dates", "Dates"], ["electrician", "Who did the work"], ["site", "Site"], ["customer", "Customer"],
  ["notes", "Work notes"], ["parts", "Parts and materials"], ["time", "Time"], ["absorbed", "Absorbed tickets"], ["photos", "Photos"]];

async function jobCard(t) {
  let data;
  try { data = await api("GET", `/api/tickets/${t.id}/jobcard`); } catch (e) { showError(e); return; }
  const c = data.card;
  const err = formError();
  const title = h("input", { type: "text", maxlength: "200", value: c.title });
  const area = (v, rows = "3") => h("textarea", { rows, maxlength: "20000", value: v });
  const [description, work, advice] = [area(c.description), area(c.summary), area(c.recommendations)];
  const shown = SECTIONS.filter(([k]) => k in c.show).map(([k, label]) => [k, label, h("input", { type: "checkbox", checked: c.show[k] !== false })]);
  const notes = data.notes.map((n) => [n, h("input", { type: "checkbox", checked: !c.hidden_notes.includes(n.id) }),
    area(c.note_text[n.id] || n.body, "2")]);
  const parts = data.parts.map((p) => [p, h("input", { type: "checkbox", checked: !c.hidden_parts.includes(p.id) })]);
  const photos = data.photos.map((p) => [p, h("input", { type: "checkbox", checked: !c.photos || c.photos.includes(p.id) })]);
  const tick = (box, label) => h("label", { class: "check" }, box, h("span", {}, label));
  const form = h("form", {}, h("p", { class: "muted", text: "Only the report changes; the ticket stays as it is." }),
    field("Title on the report", title), field("Description", description), field("Work carried out (optional)", work),
    field("Recommendations and follow-up (optional)", advice),
    h("h3", { text: "What's on it" }), h("div", { class: "pick-grid" }, shown.map(([, label, box]) => tick(box, label))),
    notes.length ? [h("h3", { text: "Work notes" }), notes.map(([n, box, text]) => h("div", { class: "field" },
      tick(box, `${n.author}, ${when(n.created_at)}`), text))] : null,
    parts.length ? [h("h3", { text: "Parts and materials" }), parts.map(([p, box]) => tick(box, p.label))] : null,
    photos.length ? [h("h3", { text: "Photos" }), h("div", { class: "pick-grid" }, photos.map(([p, box]) =>
      h("label", { class: "pick" }, box, picture(p.id, p.rev, { class: "thumb" }))))] : null,
    err, h("div", { class: "actions end" },
      data.edited ? h("button", { class: "btn text", type: "button", text: "Start over from the ticket", onclick: async () => {
        try { await api("DELETE", `/api/tickets/${t.id}/jobcard`); d.close(); jobCard(t); } catch (e) { showError(e); }
      } }) : null,
      h("button", { class: "btn primary", type: "submit", text: "Save and open the PDF" })));
  const d = openDialog(`Job report ${t.number}`, onSubmit(form, err, async () => {
    const changed = {};
    for (const [n, , text] of notes) if (text.value.trim() !== n.body.trim()) changed[n.id] = text.value.trim();
    await api("PUT", `/api/tickets/${t.id}/jobcard`, { title: title.value.trim(), description: description.value.trim(),
      summary: work.value.trim(), recommendations: advice.value.trim(),
      show: Object.fromEntries(shown.map(([k, , box]) => [k, box.checked])),
      hidden_notes: notes.filter(([, box]) => !box.checked).map(([n]) => n.id), note_text: changed,
      photos: photos.every(([, box]) => box.checked) ? null : photos.filter(([, box]) => box.checked).map(([p]) => p.id),
      hidden_parts: parts.filter(([, box]) => !box.checked).map(([p]) => p.id) });
    d.close();
    await openFile(`/api/tickets/${t.id}/report.pdf`);
  }));
}

