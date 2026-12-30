"""What's new in each release, in plain language. The app shows it once after an update.

Newest first. Add an entry here for every release (with the VERSION bump); a test checks it.
"""

CHANGELOG = [
    {
        "version": "0.15.1",
        "title": "Password managers recognise the sign-in boxes",
        "items": [
            "The username, password and two-step code boxes now say what they are, so a password manager that "
            "supports it can fill them in, on the phone and in the browser.",
            "The code box is ready to type in as soon as it shows, and a code with a space (123 456) works.",
        ],
    },
    {
        "version": "0.15.0",
        "title": "WireTrack on the desktop, and a new look on the phone",
        "items": [
            "Open your server's address in a browser for the whole of WireTrack: tickets, plan, sites, inventory and "
            "time, in tables you can filter, with tickets in tabs. What was at /admin is under Settings there.",
            "The app is redesigned to match. Tickets, Plan, Sites, Inventory and Time are at the bottom; everything "
            "that was under More is behind your initials at the top right.",
            "Tap the name of the list at the top for My tickets, Unassigned, Due today, Overdue, your queues and "
            "your saved views, with how many are in each.",
            "In a ticket, Photo, Note and Start timer are under your thumb. Everything else is under More.",
            "A green and yellow stripe, like earth wire, shows while your timer runs.",
            "Saved ticket views and your look are the same on the phone and the desktop.",
        ],
    },
    {
        "version": "0.14.0",
        "title": "Nothing gets lost, and safer all round",
        "items": [
            "Work that waits for signal stays on the phone if you're signed out, and is sent once you sign in again: "
            "never under someone else's name, and never twice.",
            "If the server refuses a change, you can still read it, try it again or delete it (More → Working "
            "offline).",
            "Leaving a form with changes asks first, and the app comes back to the same screen after Android closed "
            "it, for example while you took a photo.",
            "Amounts can be typed with a comma (0,5), and an empty amount no longer means all of it. Deleting a "
            "ticket puts its parts back in stock.",
            "Documents you opened before also open without signal. Deleting to-dos, time and recurring tickets asks "
            "for a second tap.",
            "Buttons, colours and text boxes have names for screen readers.",
            "Safer: tighter limits on guessing passwords and codes, copied passwords stay out of Android's preview, "
            "and tickets you may not see can't be reached another way.",
            "Backups and server updates: a restore works completely or changes nothing, and an update that fails "
            "puts the old version and its database back.",
        ],
    },
    {
        "version": "0.13.0",
        "title": "The whole app, tidier",
        "items": [
            "Inventory items look like tickets: what it is and where at the top, a row of icons (to a ticket, "
            "installed, move, status, a paperclip for photos and documents, + for checklists, logins and "
            "configurations), then Details, Files and History tabs. Empty sections no longer show.",
            "Sites open to read: name, address, customer and phone at the top, icons for directions, calling and a "
            "new ticket, then the tickets there with their status. The pencil changes the site; delete is under ⋮.",
            "Time: the timer and today's and this week's totals in one card, with a play and stop icon.",
            "Plan: show done and change order are icons at the top. More is grouped into Work, You, Admin and App.",
            "Less explaining text throughout.",
        ],
    },
    {
        "version": "0.12.0",
        "title": "Everything on the phone",
        "items": [
            "Every ticket (with its notes, photos list and history), site, inventory entry, time entry and to-do "
            "you can see is kept on the phone, not only the ones you opened recently. Without signal they all open, "
            "and search and filters work on the phone.",
            "Only what changed is fetched: when the app opens, every 15 minutes while it's open, in the background "
            "now and then, and when the connection comes back. Tickets you can no longer see are removed.",
            "More → Working offline shows when it last synced and what's on the phone, with Sync now.",
        ],
    },
    {
        "version": "0.11.0",
        "title": "No ticket left behind, uploads that finish, smarter rules",
        "items": [
            "A ticket nobody is assigned to is visible to everybody, so it can't slip through. Once someone has it, "
            "it's theirs again.",
            "Photos and videos finish uploading even if the app is closed or Android stops it: they're kept on the "
            "phone and sent in the background when there's a connection.",
            "Select PDF text across pages: hold on a word and drag on into the next page (it scrolls at the edge). "
            "The handles now sit beside the words instead of on them, and move smoothly every time.",
            "Workflow rules can start when a new ticket comes in, or when a ticket has waited in a status too long "
            "(e.g. Waiting for parts for 3 days → tell Stores). Rules can be limited to titles with certain words, "
            "tags, priorities or a site, and can set the status or tell whoever has the ticket.",
            "Admins can set up queues and the workflow in the web admin too (Workflow).",
            "Single sign-on with NetBird: a \"trust email addresses\" option for NetBird's built-in sign-in, "
            "sign-in from extra web addresses, and a fuller guide (docs/sso-netbird.md).",
        ],
    },
    {
        "version": "0.10.0",
        "title": "Queues and a workflow that fits your team",
        "items": [
            "Queues (More → Queues, for admins): a team's place for tickets, like Accounts to invoice and close. Its "
            "members see the tickets in it, are told when one arrives, and can take it. \"My queues\" in Tickets "
            "shows them.",
            "Workflow rules (More → Workflow): when a ticket is set to a status (from any or certain statuses), put "
            "it in a queue or take it out, assign it (nobody, who opened it, or a person), set its priority and add "
            "or remove tags. The ticket's activity says which rule did it.",
            "Limits per status, all optional: who can set it (roles or queues), which statuses can follow it, and "
            "what's needed first (a note written then, a photo, time, a part, someone assigned, a site).",
            "The status menu greys out what isn't allowed and says why, and asks for the note when one is needed. "
            "Admins can be allowed to go past the limits to fix mistakes.",
            "A ticket's queue shows at the top of it; tap to take it, move it to another queue or take it out. "
            "⋮ → Put in a queue… adds one by hand.",
            "New notification kind: In my queues.",
        ],
    },
    {
        "version": "0.9.0",
        "title": "Choose what you're told about",
        "items": [
            "More → Notifications (or the dial in the Inbox): for each kind (sent to you, assigned, @mentions, notes, "
            "status changes, absorbed, due today, overdue, recurring) choose the phone and inbox, the inbox only, "
            "or off.",
            "Notes, status changes and absorbed tickets can be limited to tickets assigned to you.",
            "Choose when you follow a ticket by yourself: ones you create, are sent, write a note on, are @mentioned "
            "on, or send to someone.",
            "Quiet hours on the days you pick, shown silently or not at all; and pause for an hour, three hours or "
            "until the morning.",
            "Each kind has its own Android notification category, so it can have its own sound.",
            "Your choices are kept on the server, so they're the same on every phone.",
        ],
    },
    {
        "version": "0.8.1",
        "title": "Newest notes first",
        "items": [
            "A ticket's notes and activity are shown newest at the top, oldest at the bottom.",
        ],
    },
    {
        "version": "0.8.0",
        "title": "A tidier ticket, swipe through photos, category filters",
        "items": [
            "The ticket page is split up: the title, description, site and person in one card at the top, then a "
            "row of icons (timer, add time, add part, note, and a paperclip for photos and videos), then Notes and "
            "Photos & videos as two tabs.",
            "The status is a coloured button at the top right: tap it to change it. Who opened the ticket is under "
            "⋮ → Ticket info.",
            "Activity is shorter: who and when on one line, what happened below, and status changes in their "
            "coloured pills. The pencil on a note changes it.",
            "Adding time from inside a ticket puts it on that ticket; there's nothing to choose.",
            "Swipe left and right between a ticket's or item's photos and videos.",
            "Priority shows in the ticket list rather than inside the ticket.",
            "Inventory: tap categories under the filters to see one or several at once, narrow a category down to "
            "its subcategories, or see items without one. New categories show up straight away.",
            "Snipping from a PDF scrolls freely: flick to scroll (inside a big box too), two fingers scroll "
            "anywhere, and the handle on the right jumps through the PDF.",
        ],
    },
    {
        "version": "0.7.0",
        "title": "Select text on PDFs, better snips, a cleaner map",
        "items": [
            "Press and hold on a PDF's text, then drag, to select it; pull the handles to change the selection and "
            "tap Copy. Scanned PDFs work too: the server reads them (OCR) in the background after the upload.",
            "Snip opens on the page you're reading. Move and resize the box after placing it, grabbing anywhere "
            "near an edge or corner. It can cover as many pages as you like, up to the whole PDF.",
            "Pinch with two fingers to zoom in while drawing on a photo; one finger draws.",
            "Admins can delete an inventory entry by pressing and holding it in the list.",
            "The map is plain and quick: grey streets, a dot per site, nearby sites grouped (tap to zoom in), "
            "names when zoomed in. \"Detailed map\" brings the colours back.",
        ],
    },
    {
        "version": "0.6.2",
        "title": "Edit the job card before the PDF; back where you were",
        "items": [
            "Job report (⋮ menu) opens the job card first: change the title and description, add what was done "
            "and recommendations, leave out or reword notes, pick the photos and parts, and switch sections on or "
            "off. It's kept with the ticket; Reset goes back to the ticket as it is.",
            "The PDF is named after the ticket: \"Job 20261130-1 - DB board tripping.pdf\".",
            "Going back from a photo, a ticket or anything else returns to where you were on the page, and every tab "
            "keeps its place and filters when you switch away and back.",
        ],
    },
    {
        "version": "0.6.1",
        "title": "PDFs: jump to a page, copy text, snip; scroll stripes",
        "items": [
            "PDFs have a scroll bar you can drag (on the right; Look and layout can put it on the left), and tapping "
            "the page counter jumps to any page.",
            "Copy text from a PDF: Copy text shows the page's text to select or copy (scanned pages have none).",
            "Snip: drag a box over part of a PDF page (any size) and attach it as a photo to a ticket or an item.",
            "Longer text boxes (notes, descriptions, configurations) show a stripe on the right while you scroll.",
            "Merge into another ticket (⋮ menu): the ticket you're in is absorbed by the one you pick at the "
            "same site.",
        ],
    },
    {
        "version": "0.6.0",
        "title": "Working together, your plan, better photos and PDFs",
        "items": [
            "Send tickets to each other (with a message). They're told straight away: an Inbox in the app and a "
            "phone notification. @name in a note tells someone too; follow a ticket to hear about its changes.",
            "Absorb tickets at the same site: the absorbed ticket closes and stays as it was, and both link to each "
            "other. Or select several and merge them into a new ticket. Separate again if it was a mistake.",
            "Every ticket has its whole history in Activity, a Summary (what's done, what still needs doing) and a "
            "job report PDF to send the customer. Notes given with a part say which part.",
            "Admins make their own statuses (name, colour, open or closed, order) under More → Ticket statuses.",
            "Due date and time, Overdue and Due today lists, reminders, tags, sorting, linked tickets, ticket "
            "templates and recurring tickets (e.g. yearly inspections). Long-press tickets to change many at once.",
            "The Plan tab: your own to-do list in your order, each at a site and for a ticket, with a calendar "
            "that also shows your due tickets. A morning summary and a reminder before each to-do, if you want them.",
            "Photos fill the screen, pinch to zoom, turn left or right, and draw on them (saved as a new photo). "
            "Sideways photos are straightened automatically.",
            "PDFs scroll smoothly, page by page, with pinch and double-tap zoom.",
            "Typing is never lost: tapping outside a window no longer closes it, and unsaved text comes back as a "
            "draft. Notes and time entries can be changed after saving. Long configurations scroll inside the box.",
        ],
    },
    {
        "version": "0.5.1",
        "title": "Admins can delete sites",
        "items": [
            "Delete site at the bottom of a site's page (admins, or roles with \"Delete work locations\"). Type the "
            "site's name to confirm, so it can't happen by accident.",
            "Before you confirm, it says what's linked: tickets, time and installed parts stay, but no longer belong "
            "to a site. The site's own photos and visits are removed, and installed parts note the site in their "
            "history.",
        ],
    },
    {
        "version": "0.5.0",
        "title": "Time, time on site, offline, your own look",
        "items": [
            "The Time tab: a timer (start it on a ticket, stop when done), add time by hand, and today's and this "
            "week's totals. Every ticket shows its time too.",
            "Time on site (switch it on under More): WireTrack notices when you arrive at and leave a job site and "
            "suggests \"You were at Smith House 07:58–15:41. Add this?\", split over several tickets if you like.",
            "At a job site, Tickets shows that site's tickets first, and Inventory offers what's installed there.",
            "Reports per ticket, site, person or day, for this or last week or month, shareable as a "
            "spreadsheet (CSV).",
            "Works offline: tickets, sites, the inventory and checklists are kept on the phone. Without signal you can "
            "add tickets and notes, change status, fill in checklists and log time; it's all sent when you're back.",
            "Look and layout (under More): colours, light or dark, fonts (including the easy-to-read Atkinson), "
            "text size, a gloves mode with bigger buttons, and which tabs show in which order. It follows you to "
            "every phone.",
            "Save inventory filters (\"Van stock\") and get them back with one tap.",
            "Checklists can ask for a signature: the customer signs with a finger, and it's kept with the item.",
            "A web admin page on the server (/admin) for people, roles, sign-in, the audit log and server updates.",
        ],
    },
    {
        "version": "0.4.0",
        "title": "Checklists, device logins, manuals and item photos",
        "items": [
            "Checklists with real logic: tick boxes, yes/no, measurements, choices, photos and dates, plus "
            "If / Else if / Else (with and, or, not) and Repeat (\"once per string\"). Build them on the phone and "
            "Try it before saving.",
            "Give a category its checklists and every new item in it starts them. Or add one to any item, even a "
            "brand-new checklist straight from the item.",
            "Every answer shows who gave it and when; the checklist is done once everything required is filled in. "
            "Filter the inventory by \"Has an unfinished checklist\".",
            "Logins and passwords per item (admin page, installer PIN, Wi-Fi key), kept encrypted. Showing one is "
            "logged, and screenshots are blocked while it is visible.",
            "Documents per item, such as the manual or datasheet. PDFs open right in the app; tick \"Use for every\" "
            "to share a manual with every item of the same model.",
            "Take a photo (or pick one) while adding an item. Lists and search results show it, so you can spot "
            "the right part at a glance.",
        ],
    },
    {
        "version": "0.3.0",
        "title": "The inventory",
        "items": [
            "One big inventory for parts and devices: optional serial numbers, quantities with any unit, "
            "manufacturer, model, part number, notes, tags and photos.",
            "Categories you make on the spot (Solar › Inverters), each with its own extra details such as power "
            "or phase.",
            "Stock places (warehouse, vans), and for every item: in stock, on a ticket, or installed at a site and "
            "exactly where. Using part of a roll splits it, so the rest stays in stock.",
            "Parts on tickets: Add part picks from stock right on the ticket.",
            "Device configurations as text or files, with every version kept.",
            "Search and filter by name, serial, part number, category, status, stock place, site, ticket number, "
            "tags and low stock.",
        ],
    },
    {
        "version": "0.2.3",
        "title": "Map of your sites, videos play in the app",
        "items": [
            "Sites has a Map view: every job site as a pin. Tap one for its details, directions or a new ticket; "
            "long-press anywhere to add a site there.",
            "Plan a route: tap sites in the order you'll visit them and navigate through all of them in Google Maps.",
            "Videos play inside WireTrack, start straight away and can go fullscreen.",
            "Turning the phone sideways no longer sends you back to the start.",
        ],
    },
    {
        "version": "0.2.2",
        "title": "Sites from Google Maps or Waze, deleting tickets",
        "items": [
            "In Google Maps or Waze, find a place, tap Share and pick WireTrack: it becomes a new site (or updates "
            "one) with the address and exact location.",
            "Sites have Find in Google Maps or Waze and Look up this address buttons, and Directions lets you "
            "choose the maps app.",
            "Admins can delete a ticket. Typing the ticket number again is needed, so it can't happen by accident.",
            "More → Server shows where photos and backups are kept and warns when they aren't on a NAS. "
            "Checking for server updates no longer keeps you waiting.",
            "wiretrack-setup moves photos already uploaded when you change where they're kept.",
        ],
    },
    {
        "version": "0.2.1",
        "title": "Updating works",
        "items": [
            "Fixed updating to 0.2.0, which stopped and went back to the old version (one file wasn't installed).",
            "Backups show their real size.",
        ],
    },
    {
        "version": "0.2.0",
        "title": "Tickets, sites, photos and the app",
        "items": [
            "Tickets numbered by day (20261129-1, 20261129-2, …) with a title, description, status, priority, "
            "site and who it's assigned to.",
            "Internal notes, and photos and videos taken in the app or picked from the phone. They're stored on "
            "your NAS in a folder per ticket.",
            "Work sites with the customer, phone number, notes and location. A site can be added right from a "
            "new ticket.",
            "The app checks for app updates, and admins can update the server from the app (Server in the More tab).",
        ],
    },
    {
        "version": "0.1.1",
        "title": "Smoother install",
        "items": [
            "Setting up storage on a NAS only needs its address and a login: pick a share from the list and "
            "WireTrack makes its own folders there.",
            "A wrong NAS login or share name is caught before anything is created, and a NAS that can't be "
            "reached never stops the install (it can be fixed later in wiretrack-setup).",
            "Opening the server's address in a browser shows whether it's running and set up.",
            "wiretrack-update copes with servers installed before the first release.",
            "Fixed installing inside Proxmox containers (paths, language settings, backup settings).",
        ],
    },
    {
        "version": "0.1.0",
        "title": "The foundation",
        "items": [
            "Install on Proxmox with one command, as an LXC or a VM. The database runs on the server's own drive "
            "(or a drive you pick), photos and videos can go to your NAS, and backups run every night.",
            "Nobody gets in unless an admin made their account or approved them.",
            "Admins create users and roles with exactly the permissions they need. Two-step sign-in can be "
            "required per role.",
            "Single sign-on with NetBird, Authentik, Keycloak, Zitadel, Entra ID, Google or any OpenID Connect "
            "provider.",
            "Every sign-in and every change to who can do what is in the audit log.",
        ],
    },
]
