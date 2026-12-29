"""The job report: a ticket as a PDF job card to send the customer.

It has the company's details (Settings → Job report), the ticket, site and customer, the notes, photos, parts used
and time spent, and the tickets it absorbed. Built with fpdf2's standard fonts, so text is kept to Latin-1.
"""

import io
import logging
from datetime import datetime
from zoneinfo import ZoneInfo

from fpdf import FPDF
from PIL import Image
from sqlalchemy import select
from sqlalchemy.orm import Session

from . import config, settings
from .models import Item, Media, Note, Site, Ticket, TimeEntry, User

log = logging.getLogger("wiretrack")

settings.DEFAULTS["report"] = {"company": "", "address": "", "phone": "", "email": "", "footer": ""}

PUNCT = {"–": "-", "—": "-", "‘": "'", "’": "'", "“": '"', "”": '"', "…": "...", "•": "*", "€": "EUR", "²": "2",
         "³": "3", "→": "->", "✓": "v",
         # The PDF's font has no ohm sign, and "0.5 M?" on an insulation test is worse than useless
         "kΩ": "kohm", "MΩ": "Mohm", "mΩ": "mohm", "Ω": "ohm", "≤": "<=", "≥": ">=", "−": "-"}


def clean(text: str | None) -> str:
    text = (text or "").replace("\u2126", "Ω")  # some keyboards type the separate ohm character
    for a, b in PUNCT.items():
        text = text.replace(a, b)
    return text.encode("latin-1", "replace").decode("latin-1")


def _tz():
    try:
        return ZoneInfo(config.TIMEZONE)
    except Exception:
        return None


def _when(dt) -> str:
    return dt.astimezone(_tz()).strftime("%d %b %Y %H:%M") if dt else ""


def _duration(minutes: int) -> str:
    return f"{minutes // 60}h {minutes % 60:02d}m" if minutes >= 60 else f"{minutes}m"


class JobCard(FPDF):
    def __init__(self, company: dict):
        super().__init__(format="A4")
        self.company = company
        self.set_auto_page_break(True, margin=18)
        self.set_margins(16, 16, 16)

    def header(self):
        c = self.company
        self.set_font("Helvetica", "B", 15)
        self.cell(0, 8, clean(c.get("company") or "Job report"), new_x="LMARGIN", new_y="NEXT")
        self.set_font("Helvetica", "", 9)
        line = " | ".join(x for x in (c.get("address"), c.get("phone"), c.get("email")) if x)
        if line:
            self.set_text_color(90, 90, 90)
            self.multi_cell(0, 4.5, clean(line), new_x="LMARGIN", new_y="NEXT")
            self.set_text_color(0, 0, 0)
        self.set_draw_color(11, 107, 70)
        self.set_line_width(0.6)
        self.line(16, self.get_y() + 2, 194, self.get_y() + 2)
        self.ln(6)

    def footer(self):
        self.set_y(-13)
        self.set_font("Helvetica", "", 8)
        self.set_text_color(120, 120, 120)
        footer = self.company.get("footer") or ""
        self.cell(0, 5, clean(f"{footer}   Page {self.page_no()}/{{nb}}".strip()), align="C")
        self.set_text_color(0, 0, 0)

    def heading(self, text: str):
        if self.get_y() > 250:
            self.add_page()
        self.ln(3)
        self.set_font("Helvetica", "B", 12)
        self.cell(0, 7, clean(text), new_x="LMARGIN", new_y="NEXT")
        self.set_font("Helvetica", "", 10)

    def pair(self, label: str, value: str):
        if not value:
            return
        self.set_font("Helvetica", "B", 10)
        self.cell(38, 6, clean(label))
        self.set_font("Helvetica", "", 10)
        self.multi_cell(0, 6, clean(value), new_x="LMARGIN", new_y="NEXT")

    def text(self, value: str, size: int = 10):
        self.set_font("Helvetica", "", size)
        self.multi_cell(0, 5, clean(value), new_x="LMARGIN", new_y="NEXT")


def _photo(root, m: Media) -> bytes | None:
    path = root / (m.thumb_path or m.path)
    if m.kind != "photo" and not m.thumb_path:
        return None
    try:
        with Image.open(path) as im:
            im = im.convert("RGB")
            im.thumbnail((900, 900))
            buf = io.BytesIO()
            im.save(buf, "JPEG", quality=80)
            return buf.getvalue()
    except Exception:
        return None


SECTIONS = ("status", "dates", "electrician", "site", "customer", "notes", "parts", "time", "absorbed", "photos")


def card_defaults(t: Ticket) -> dict:
    """The job card as it is before anyone edits it: everything shown, the ticket's own words."""
    return {"title": t.title, "description": t.description, "summary": "", "recommendations": "",
            "show": {k: True for k in SECTIONS}, "hidden_notes": [], "note_text": {}, "photos": None,
            "hidden_parts": []}


def card_for(t: Ticket) -> dict:
    card = card_defaults(t)
    saved = t.jobcard or {}
    card.update({k: v for k, v in saved.items() if k in card and k != "show"})
    card["show"].update({k: bool(v) for k, v in (saved.get("show") or {}).items() if k in SECTIONS})
    return card


def filename(t: Ticket, card: dict | None = None) -> str:
    """Job 20261130-1 - DB board tripping.pdf (only characters that are safe in a file name)."""
    title = (card or {}).get("title") or t.title
    safe = "".join(ch for ch in clean(title) if ch.isalnum() or ch in " -_.,()").strip()[:80]
    return f"Job {t.number} - {safe}.pdf" if safe else f"Job {t.number}.pdf"


def build(s: Session, t: Ticket, status_label: str, photos: bool = True, notes: bool = True,
          card: dict | None = None) -> bytes:
    from .api.media import media_root
    card = card or card_for(t)
    show = card["show"]
    if not photos:
        show = {**show, "photos": False}
    if not notes:
        show = {**show, "notes": False}
    company = settings.get(s, "report")
    pdf = JobCard(company)
    pdf.alias_nb_pages()
    pdf.add_page()
    pdf.set_font("Helvetica", "B", 14)
    pdf.multi_cell(0, 7, clean(f"Job {t.number}: {card['title'] or t.title}"), new_x="LMARGIN", new_y="NEXT")
    pdf.ln(1)
    site = s.get(Site, t.site_id) if t.site_id else None
    assignee = s.get(User, t.assignee_id) if t.assignee_id else None
    if show["status"]:
        pdf.pair("Status", status_label)
    if show["dates"]:
        pdf.pair("Opened", _when(t.created_at))
        if t.closed_at:
            pdf.pair("Finished", _when(t.closed_at))
    if assignee and show["electrician"]:
        pdf.pair("Electrician", assignee.display_name or assignee.username)
    if site and show["site"]:
        pdf.pair("Site", site.name)
        pdf.pair("Address", site.address)
    if site and show["customer"]:
        pdf.pair("Customer", " ".join(x for x in (site.customer_name, site.customer_phone) if x))
    if card["description"]:
        pdf.heading("Description")
        pdf.text(card["description"])
    if card["summary"]:
        pdf.heading("Work carried out")
        pdf.text(card["summary"])

    # The tickets it absorbed count as part of this job
    absorbed = s.scalars(select(Ticket).where(Ticket.absorbed_into_id == t.id).order_by(Ticket.day, Ticket.seq)).all()
    ids = [t.id] + [a.id for a in absorbed]

    if show["notes"]:
        hidden = set(card["hidden_notes"])
        rows = [n for n in s.scalars(select(Note).where(Note.ticket_id.in_(ids)).order_by(Note.created_at))
                if str(n.id) not in hidden]
        if rows:
            names = {u.id: (u.display_name or u.username) for u in
                     s.scalars(select(User).where(User.id.in_({n.author_id for n in rows if n.author_id})))}
            pdf.heading("Work done")
            for n in rows:
                pdf.set_font("Helvetica", "I", 8)
                pdf.set_text_color(100, 100, 100)
                pdf.cell(0, 5, clean(f"{_when(n.created_at)}  {names.get(n.author_id, '')}"), new_x="LMARGIN",
                         new_y="NEXT")
                pdf.set_text_color(0, 0, 0)
                pdf.text(card["note_text"].get(str(n.id), n.body))
                pdf.ln(1)

    hidden_parts = set(card["hidden_parts"])
    parts = [p for p in s.scalars(select(Item).where(Item.ticket_id.in_(ids)).order_by(Item.name))
             if str(p.id) not in hidden_parts] if show["parts"] else []
    if parts:
        pdf.heading("Parts and materials")
        for p in parts:
            qty = f"{p.quantity:g} {p.unit}".strip()
            bits = [x for x in (p.manufacturer, p.model, f"SN {p.serial}" if p.serial else "", p.install_location) if x]
            pdf.text(f"{qty}  {p.name}" + (f"  ({', '.join(bits)})" if bits else ""))

    entries = s.scalars(select(TimeEntry).where(TimeEntry.ticket_id.in_(ids), TimeEntry.ended_at.is_not(None))
                        .order_by(TimeEntry.started_at)).all() if show["time"] else []
    if entries:
        names = {u.id: (u.display_name or u.username) for u in
                 s.scalars(select(User).where(User.id.in_({e.user_id for e in entries})))}
        pdf.heading("Time on the job")
        total = 0
        for e in entries:
            mins = int((e.ended_at - e.started_at).total_seconds() // 60)
            total += mins
            pdf.text(f"{_when(e.started_at)} - {e.ended_at.astimezone(_tz()):%H:%M}  {_duration(mins)}  "
                     f"{names.get(e.user_id, '')}" + (f"  {e.note}" if e.note else ""))
        pdf.set_font("Helvetica", "B", 10)
        pdf.cell(0, 6, clean(f"Total: {_duration(total)}"), new_x="LMARGIN", new_y="NEXT")

    if absorbed and show["absorbed"]:
        pdf.heading("Included tickets")
        for a in absorbed:
            pdf.text(f"{a.number}  {a.title}")

    if card["recommendations"]:
        pdf.heading("Recommendations and follow-up")
        pdf.text(card["recommendations"])

    if show["photos"]:
        media = s.scalars(select(Media).where(Media.ticket_id.in_(ids), Media.kind == "photo")
                          .order_by(Media.created_at)).all()
        if card["photos"] is not None:
            chosen = [str(x) for x in card["photos"]]
            media = sorted((m for m in media if str(m.id) in chosen), key=lambda m: chosen.index(str(m.id)))
        root = media_root()
        images = [img for img in (_photo(root, m) for m in media[:48]) if img]
        if images:
            pdf.heading("Photos")
            # Three per row, each fitted into the same box
            box_w, box_h, gap = 56.0, 42.0, 5.0
            for i, img in enumerate(images):
                col = i % 3
                if col == 0:
                    if i:
                        pdf.set_y(pdf.get_y() + box_h + gap)
                    if pdf.get_y() + box_h > 280:
                        pdf.add_page()
                with Image.open(io.BytesIO(img)) as im:
                    scale = min(box_w / im.width, box_h / im.height)
                    w, h = im.width * scale, im.height * scale
                x = pdf.l_margin + col * (box_w + gap) + (box_w - w) / 2
                pdf.image(io.BytesIO(img), x=x, y=pdf.get_y() + (box_h - h) / 2, w=w, h=h)
            pdf.set_y(pdf.get_y() + box_h + gap)

    pdf.set_font("Helvetica", "", 8)
    pdf.set_text_color(120, 120, 120)
    pdf.cell(0, 6, clean(f"Made {datetime.now(_tz()):%d %b %Y %H:%M} with WireTrack"), new_x="LMARGIN", new_y="NEXT")
    return bytes(pdf.output())


def pdf_text(data_or_path) -> list[str]:
    """The text on each page of a PDF, for copying. Scanned pages (only pictures) come back empty."""
    from pypdf import PdfReader
    try:
        reader = PdfReader(data_or_path if not isinstance(data_or_path, bytes) else io.BytesIO(data_or_path))
        return [(page.extract_text() or "").strip() for page in reader.pages[:500]]
    except Exception:
        log.warning("Couldn't read the text of a PDF", exc_info=True)
        return []
