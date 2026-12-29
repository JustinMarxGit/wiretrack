# How WireTrack looks and works

The rules the phone app and the desktop page share. Read this before changing a screen.

## Who it's for

- **On site:** an electrician with one hand free, sometimes in gloves, in sun or a dark roof, often without signal.
  They look up the job, take photos, write a note, run the timer and book parts.
- **At a desk:** whoever takes the calls, hands out tickets, watches what's overdue, checks time and sends job reports.

Often that's the same person on the same day, so whatever they learn on one must be true on the other.

## The same on both

| | |
| --- | --- |
| Sections | Tickets, Plan, Sites, Inventory, Time, in that order, with the same icons |
| Ticket lists | All open, My tickets, Unassigned, Due today, Overdue, the queues, then saved views |
| Inside a ticket | Activity, Notes, Photos, Time, Parts |
| Status | A coloured dot and the word. Never the colour alone |
| Priority | A chevron, only when it isn't normal |
| Font | Atkinson Hyperlegible Next, made for telling 0 from O and 1 from l in serial numbers |
| Colours | A dark green bar for getting around, white for the work, one green for what you can press |
| The timer | A green and yellow stripe, like earth wire, only while a timer runs. Nothing else uses it |

Each person's colours, text size, saved views and other choices are kept on the server and follow them to both.

## Where they differ

- **Desktop:** sections down the left with the ticket lists under Tickets; lists are tables you can sort and filter;
  tickets open in tabs; details sit beside the activity.
- **Phone:** sections along the bottom; the list's name at the top opens the other lists; what you do most in a ticket
  (Photo, Note, Start timer) is in a bar under your thumb, and the rest is under More.

Some work is only on the phone: filling in and building checklists, recurring tickets, editing ticket templates,
notification settings, extra fields of a category, and scanning barcodes.

## Rules

- One main button on a screen. Offer each action in one place.
- Lists are rows with a thin line between them. No cards, no pills, no rows of big numbers.
- Red means late, urgent or can't be undone.
- Leave out what's empty or normal.
- Say it the way a colleague would: "Was due today", not "SLA breached".
- 48 dp touch targets on the phone; everything works with the keyboard on the desktop; text contrast WCAG AA;
  no movement for people who turned it off.
- Nothing is loaded from anyone else's server.

## Where it is in the code

- Desktop: `server/wiretrack/web/`. Plain JavaScript modules with no build step. Colours are at the top of `app.css`.
- Phone: `ui/Theme.kt` (colours, type), `ui/Controls.kt` (WireTrack's own buttons, rows and dialogs, used instead of
  Material's) and `ui/Chrome.kt` (bars, tabs, sheets).
- `SharedChoicesTest.kt` checks choices the two have to agree on.
