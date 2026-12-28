"""Where every word sits on each page of a PDF, so the phone can select text by dragging over it.

Text PDFs give their words straight away (pdfium). Pages that are only a picture (scans, photos of manuals) are
read with Tesseract OCR when it's installed. It runs in the background after an upload, one document at a time,
and the result is kept next to the file as "<file>.words.json".

Each page is {"w", "h", "words": [[x0, y0, x1, y1, text, line], ...]} with the box as fractions of the page
(0..1, top left is 0, 0) in reading order; words on the same line share the line number.
"""

import json
import logging
import shutil
import subprocess
import tempfile
import threading
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

log = logging.getLogger("wiretrack")

MAX_PAGES = 500
OCR_DPI = 250
OCR_MAX_PIXELS = 40_000_000  # an A3 page at 250 dpi is 12 million
_pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="pdfwords")
_pdfium = threading.Lock()  # pdfium isn't thread-safe
_busy: set[uuid.UUID] = set()
_busy_lock = threading.Lock()


def sidecar(path: Path) -> Path:
    return path.with_name(path.name + ".words.json")


def ocr_available() -> bool:
    return shutil.which("tesseract") is not None


def _rotate(box, rotation):
    """A box in unrotated page fractions, turned the way the page is shown."""
    x0, y0, x1, y1 = box
    if rotation == 90:
        return 1 - y1, x0, 1 - y0, x1
    if rotation == 180:
        return 1 - x1, 1 - y1, 1 - x0, 1 - y0
    if rotation == 270:
        return y0, 1 - x1, y1, 1 - x0
    return box


def _text_words(page, pdfium_c) -> list[list]:
    """The words pdfium finds on a page, with boxes as page fractions."""
    left, bottom, right, top = page.get_bbox()
    width, height = (right - left) or 1, (top - bottom) or 1
    rotation = page.get_rotation()
    tp = page.get_textpage()
    try:
        words, line = [], 0
        chars: list[str] = []
        box = None
        last_mid = None

        def flush():
            nonlocal chars, box
            if chars and box:
                text = "".join(chars).strip()
                if text:
                    b = ((box[0] - left) / width, (top - box[3]) / height,
                         (box[2] - left) / width, (top - box[1]) / height)
                    words.append([*(round(min(max(v, 0.0), 1.0), 4) for v in _rotate(b, rotation)), text, line])
            chars, box = [], None

        for i in range(tp.count_chars()):
            ch = chr(pdfium_c.FPDFText_GetUnicode(tp, i) or 32)
            if ch in "\r\n":
                flush()
                line += 1
                last_mid = None
                continue
            if ch.isspace() or ch == "\x00":
                flush()
                continue
            cl, cb, cr, ct = tp.get_charbox(i)
            mid = (cb + ct) / 2
            size = max(ct - cb, (box[3] - box[1]) if box else 0, 2)
            # Another height is a new line even without a line break
            if last_mid is not None and box is None and words and abs(mid - last_mid) > size:
                line += 1
            if box is not None and cl > box[2] + size * 0.3:
                flush()
            box = (cl, cb, cr, ct) if box is None else \
                (min(box[0], cl), min(box[1], cb), max(box[2], cr), max(box[3], ct))
            chars.append(ch)
            last_mid = mid
        flush()
        return words
    finally:
        tp.close()


def _ocr(image) -> list[list]:
    """Words Tesseract reads in a page picture, as fractions of it."""
    w, h = image.size
    with tempfile.TemporaryDirectory() as tmp:
        png = Path(tmp) / "page.png"
        image.save(png)
        out = subprocess.run(["tesseract", str(png), "stdout", "--psm", "3", "tsv"], capture_output=True, text=True,
                             timeout=180)
    if out.returncode != 0:
        raise RuntimeError(out.stderr.strip()[:300])
    words, lines = [], {}
    for row in out.stdout.splitlines()[1:]:
        cols = row.split("\t")
        if len(cols) < 12 or cols[0] != "5" or not cols[11].strip():
            continue
        try:
            conf = float(cols[10])
        except ValueError:
            continue
        if conf < 30:
            continue
        left, top, bw, bh = (int(v) for v in cols[6:10])
        key = (cols[2], cols[3], cols[4])  # block, paragraph, line
        line = lines.setdefault(key, len(lines))
        words.append([round(left / w, 4), round(top / h, 4), round((left + bw) / w, 4), round((top + bh) / h, 4),
                      cols[11].strip(), line])
    return words


def extract(path_or_bytes, ocr: bool = True) -> list[dict]:
    """The words on every page. With ocr, pages without text are read from their picture."""
    import pypdfium2 as pdfium
    import pypdfium2.raw as pdfium_c
    pages = []
    with _pdfium:
        pdf = pdfium.PdfDocument(path_or_bytes)
        count = min(len(pdf), MAX_PAGES)
    try:
        for n in range(count):
            # Only while pdfium works on this page. OCR takes seconds a page, and everything else that opens a PDF
            # (a job report on someone's phone) would wait for the whole manual
            with _pdfium:
                page = pdf[n]
                try:
                    w, h = page.get_size()
                    words = _text_words(page, pdfium_c)
                    picture = None
                    if ocr and len(words) < 3 and ocr_available():
                        # A page can claim to be metres wide; don't make a picture that fills the memory
                        scale = min(OCR_DPI / 72, (OCR_MAX_PIXELS / max(w * h, 1)) ** 0.5)
                        picture = page.render(scale=scale).to_pil()
                finally:
                    page.close()
            if picture is not None:
                try:
                    words = _ocr(picture) or words
                except Exception:
                    log.warning("OCR failed on page %d", n + 1, exc_info=True)
            pages.append({"w": round(w, 1), "h": round(h, 1), "words": words})
    finally:
        with _pdfium:
            pdf.close()
    return pages


def page_text(page: dict) -> str:
    """A page's words back as text, a line at a time."""
    out, last = [], None
    for word in page["words"]:
        if last is not None:
            out.append("\n" if word[5] != last else " ")
        out.append(word[4])
        last = word[5]
    return "".join(out)


def _work(doc_id: uuid.UUID, path: Path) -> None:
    try:
        pages = extract(path)
        tmp = sidecar(path).with_suffix(".tmp")
        tmp.write_text(json.dumps({"pages": pages}, separators=(",", ":")))
        tmp.replace(sidecar(path))
    except Exception:
        log.warning("Couldn't index the words of document %s", doc_id, exc_info=True)
        try:
            sidecar(path).write_text(json.dumps({"pages": [], "failed": True}))
        except OSError:
            pass
    finally:
        with _busy_lock:
            _busy.discard(doc_id)


def queue(doc_id: uuid.UUID, path: Path) -> None:
    """Index a document in the background (once at a time per document)."""
    with _busy_lock:
        if doc_id in _busy:
            return
        _busy.add(doc_id)
    _pool.submit(_work, doc_id, path)


def status(doc_id: uuid.UUID, path: Path) -> dict:
    """The index if it's ready; otherwise {"status": "working"} and it's started if it wasn't."""
    side = sidecar(path)
    if side.is_file():
        try:
            data = json.loads(side.read_text())
            return {"status": "failed" if data.get("failed") else "ready", "pages": data.get("pages", [])}
        except (OSError, ValueError):
            side.unlink(missing_ok=True)
    queue(doc_id, path)
    return {"status": "working", "pages": []}
