"""Photos and videos on tickets.

Files go to WIRETRACK_MEDIA_DIR, usually the NAS share, in a folder per ticket so they're easy
to find from a computer too:  tickets/20261129-1/<id>.jpg. Thumbnails live in .thumbs/.
The type is decided from the file's first bytes, never from its name or the phone's say-so.
"""

import os
import uuid
from datetime import datetime
from pathlib import Path
from urllib.parse import quote

from fastapi import APIRouter, File, Form, Request, UploadFile
from fastapi.responses import FileResponse
from pydantic import BaseModel

from .. import audit, config
from ..auth import CurrentCaller, client_ip, now, requires
from ..db import DB
from ..errors import ApiError, bad_request, conflict, forbidden, not_found
from ..models import Item, Media, Ticket
from .work import _ticket, media_json, tombstone

router = APIRouter(prefix="/api")

MAX_BYTES = int(os.environ.get("WIRETRACK_MAX_UPLOAD_MB", "2048")) * 1024 * 1024
THUMB_MAX_BYTES = 2 * 1024 * 1024
THUMB_SIZE = 480

# (magic bytes at offset, offset, kind, content type, extension)
SIGNATURES = [
    (b"\xff\xd8\xff", 0, "photo", "image/jpeg", "jpg"),
    (b"\x89PNG\r\n\x1a\n", 0, "photo", "image/png", "png"),
    (b"WEBP", 8, "photo", "image/webp", "webp"),
    (b"ftypheic", 4, "photo", "image/heic", "heic"),
    (b"ftypheix", 4, "photo", "image/heic", "heic"),
    (b"ftypmif1", 4, "photo", "image/heif", "heif"),
    (b"ftypavif", 4, "photo", "image/avif", "avif"),
    (b"ftypqt", 4, "video", "video/quicktime", "mov"),
    (b"ftyp", 4, "video", "video/mp4", "mp4"),  # after the more specific ftyp brands
    (b"\x1a\x45\xdf\xa3", 0, "video", "video/webm", "webm"),
]


def sniff(head: bytes) -> tuple[str, str, str] | None:
    for magic, offset, kind, ctype, ext in SIGNATURES:
        if head[offset:offset + len(magic)] == magic:
            return kind, ctype, ext
    return None


def content_disposition(how: str, name: str) -> str:
    """The header that names a download. Headers are Latin-1, so any other letters go in the filename* form."""
    name = "".join(ch for ch in name if ch.isalnum() or ch in "._- (),").strip() or "file"
    plain = name.encode("ascii", "replace").decode().replace("?", "_")
    return f'{how}; filename="{plain}"' + ("" if plain == name else f"; filename*=UTF-8''{quote(name)}")


def is_mounted(mount: str | Path) -> bool:
    """Whether something is really mounted there. A systemd automount always is, even with the NAS switched off."""
    try:
        lines = Path("/proc/self/mountinfo").read_text().splitlines()
    except OSError:
        return os.path.ismount(mount)
    for line in lines:
        before, _, after = line.partition(" - ")
        if before.split()[4] == str(mount) and after.split()[0] != "autofs":
            return True
    return False


def media_root() -> Path:
    return config.MEDIA_DIR


def check_storage() -> Path:
    """Refuses to write when the NAS isn't there, rather than filling an empty mount point."""
    root = media_root()
    mount = Path("/mnt/wiretrack/media")
    if str(root).startswith(str(mount) + "/") or root == mount:
        try:
            os.listdir(mount)  # wakes the automount
        except OSError:
            pass
        if not is_mounted(mount):
            raise ApiError(503, "storage_unavailable",
                           "The file storage (NAS) isn't connected right now. Try again in a minute.")
    try:
        root.mkdir(parents=True, exist_ok=True)
    except OSError as e:
        raise ApiError(503, "storage_unavailable", f"Can't write to the file storage: {e.strerror}")
    return root


def _make_thumb(src: Path, dest: Path) -> tuple[int | None, int | None]:
    """Returns the photo's (width, height) after rotating it upright; writes a JPEG thumbnail."""
    try:
        from PIL import Image, ImageOps
        with Image.open(src) as im:
            im = ImageOps.exif_transpose(im)
            size = im.size
            im.thumbnail((THUMB_SIZE, THUMB_SIZE))
            dest.parent.mkdir(parents=True, exist_ok=True)
            im.convert("RGB").save(dest, "JPEG", quality=80, optimize=True)
            return size
    except Exception:
        return None, None


def _upright(src: Path) -> bool:
    """Turns a photo the way it was taken, if the camera only noted the turn instead of doing it. True if changed."""
    try:
        from PIL import Image, ImageOps
        with Image.open(src) as im:
            if im.getexif().get(0x0112, 1) in (None, 1):
                return False
            fmt = im.format
            fixed = ImageOps.exif_transpose(im)
            fixed.load()
        tmp = src.with_suffix(src.suffix + ".tmp")
        if fmt == "JPEG":
            fixed.convert("RGB").save(tmp, "JPEG", quality=92)
        else:
            fixed.save(tmp, fmt)
        os.replace(tmp, src)
        return True
    except Exception:
        return False


def _image_size(src: Path) -> tuple[int | None, int | None]:
    try:
        from PIL import Image, ImageOps
        with Image.open(src) as im:
            return ImageOps.exif_transpose(im).size
    except Exception:
        return None, None


def _save(upload: UploadFile, dest: Path, limit: int) -> tuple[int, bytes]:
    """Streams an upload to disk; returns (size, first bytes). Removes the file if it's too big."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    size, head = 0, b""
    try:
        with open(tmp, "wb") as out:
            while chunk := upload.file.read(1024 * 1024):
                if not head:
                    head = chunk[:64]
                size += len(chunk)
                if size > limit:
                    raise ApiError(413, "too_large", f"That file is over the {limit // (1024 * 1024)} MB limit.")
                out.write(chunk)
        os.replace(tmp, dest)
    except BaseException:
        tmp.unlink(missing_ok=True)
        raise
    return size, head


def remove_files(items) -> None:
    root = media_root()
    for m in items:
        for p in (m.path, m.thumb_path):
            if p:
                try:
                    (root / p).unlink(missing_ok=True)
                except OSError:
                    pass


def store(c, folder: Path, file: UploadFile, thumb: UploadFile | None, media_id: uuid.UUID, **owner) -> Media:
    """Saves a photo or video under MEDIA_DIR/folder and returns its (unsaved) Media row."""
    root = check_storage()
    staging = root / folder / f"{media_id}.upload"
    size, head = _save(file, staging, MAX_BYTES)
    kind_type = sniff(head)
    if kind_type is None:
        staging.unlink(missing_ok=True)
        raise bad_request("Only photos (JPEG, PNG, WebP, HEIC) and videos (MP4, MOV, WebM) can be added.",
                          "unsupported_type")
    kind, ctype, ext = kind_type
    rel = folder / f"{media_id}.{ext}"
    os.replace(staging, root / rel)

    # The phone sends a thumbnail (the only way to get one for a video); photos get one made here otherwise
    thumb_rel = Path(".thumbs") / f"{media_id}.jpg"
    width = height = None
    if thumb is not None and thumb.filename:
        _, thead = _save(thumb, root / thumb_rel, THUMB_MAX_BYTES)
        if (sniff(thead) or ("",))[0] != "photo":
            (root / thumb_rel).unlink(missing_ok=True)
    if kind == "photo":
        if _upright(root / rel):
            (root / thumb_rel).unlink(missing_ok=True)  # made again below, the right way up
        if (root / thumb_rel).exists():
            width, height = _image_size(root / rel)
        else:
            width, height = _make_thumb(root / rel, root / thumb_rel)
    m = Media(kind=kind, content_type=ctype, size=size, path=str(rel),
              thumb_path=str(thumb_rel) if (root / thumb_rel).exists() else None, width=width, height=height,
              uploaded_by=c.user.id, **owner)
    m.id = media_id
    return m


@router.post("/tickets/{ticket_id}/media", status_code=201)
def upload(ticket_id: uuid.UUID, c: requires("tickets.edit"), request: Request, s: DB,
           file: UploadFile = File(...), thumb: UploadFile | None = File(default=None),
           id: uuid.UUID | None = Form(default=None), caption: str = Form(default=""),
           taken_at: datetime | None = Form(default=None), latitude: float | None = Form(default=None),
           longitude: float | None = Form(default=None), duration_ms: int | None = Form(default=None)):
    t = _ticket(s, c, ticket_id)
    if id and (existing := s.get(Media, id)):
        if existing.ticket_id != t.id:
            raise conflict("That id is already used.", "id_taken")
        return media_json(existing)  # the phone retried an upload that already arrived
    m = store(c, Path("tickets") / t.number, file, thumb, id or uuid.uuid4(), ticket_id=t.id)
    m.duration_ms = duration_ms if m.kind == "video" else None
    m.caption, m.taken_at, m.latitude, m.longitude = caption[:2000], taken_at, latitude, longitude
    s.add(m)
    t.updated_at = now()
    s.flush()
    s.refresh(m)
    audit.record(s, "media_added", actor=c.user, ip=client_ip(request), target_type="ticket", target_id=t.id,
                 number=t.number, kind=m.kind, size=m.size)
    return media_json(m)


def _media(s, c, media_id: uuid.UUID) -> Media:
    m = s.get(Media, media_id)
    if m is None or (m.ticket_id is None and m.item_id is None):
        raise not_found("That photo or video")
    if m.ticket_id is not None:
        _ticket(s, c, m.ticket_id)  # same visibility as its ticket
    elif not c.has("inventory.view"):
        raise not_found("That photo or video")
    return m


@router.get("/media/{media_id}/file")
def media_file(media_id: uuid.UUID, c: CurrentCaller, s: DB):
    m = _media(s, c, media_id)
    path = media_root() / m.path
    if not path.is_file():
        raise ApiError(503, "storage_unavailable", "The file isn't reachable (is the NAS connected?).")
    return FileResponse(path, media_type=m.content_type, headers={"Cache-Control": "private, max-age=31536000"})


@router.get("/media/{media_id}/thumb")
def media_thumb(media_id: uuid.UUID, c: CurrentCaller, s: DB):
    m = _media(s, c, media_id)
    if not m.thumb_path or not (media_root() / m.thumb_path).is_file():
        raise not_found("A thumbnail")
    return FileResponse(media_root() / m.thumb_path, media_type="image/jpeg",
                        headers={"Cache-Control": "private, max-age=31536000"})


class RotateBody(BaseModel):
    degrees: int  # 90 (clockwise), -90 or 180


@router.post("/media/{media_id}/rotate")
def rotate_media(media_id: uuid.UUID, body: RotateBody, c: CurrentCaller, s: DB):
    """Turns a photo for everyone (and its thumbnail): for photos that came out sideways."""
    from PIL import Image
    m = _media(s, c, media_id)
    c.need("tickets.edit" if m.ticket_id else "inventory.edit")
    if m.kind != "photo":
        raise bad_request("Only photos can be turned.")
    if body.degrees not in (90, -90, 180, 270):
        raise bad_request("Turn by 90, -90 or 180 degrees.")
    root = check_storage()
    src = root / m.path
    _upright(src)
    # Pillow turns anticlockwise for positive angles
    turn = {90: Image.Transpose.ROTATE_270, 270: Image.Transpose.ROTATE_90, -90: Image.Transpose.ROTATE_90,
            180: Image.Transpose.ROTATE_180}[body.degrees]
    with Image.open(src) as im:
        fmt = im.format
        turned = im.transpose(turn)
        turned.load()
    tmp = src.with_suffix(src.suffix + ".tmp")
    if fmt == "JPEG":
        turned.convert("RGB").save(tmp, "JPEG", quality=92)
    else:
        turned.save(tmp, fmt)
    os.replace(tmp, src)
    thumb_rel = Path(m.thumb_path) if m.thumb_path else Path(".thumbs") / f"{m.id}.jpg"
    m.width, m.height = _make_thumb(src, root / thumb_rel)
    m.thumb_path = str(thumb_rel)
    m.size = src.stat().st_size
    s.flush()
    s.refresh(m)
    return media_json(m)


@router.delete("/media/{media_id}")
def delete_media(media_id: uuid.UUID, c: CurrentCaller, request: Request, s: DB):
    m = _media(s, c, media_id)
    c.need("tickets.edit" if m.ticket_id else "inventory.edit")
    if m.uploaded_by != c.user.id and not c.has("tickets.delete" if m.ticket_id else "inventory.delete"):
        raise forbidden("You can only remove photos and videos you added.")
    tombstone(s, "media", m.id)
    # So phones fetch the ticket or item again, without the photo
    if parent := s.get(Ticket, m.ticket_id) if m.ticket_id else s.get(Item, m.item_id):
        parent.updated_at = now()
    audit.record(s, "media_deleted", actor=c.user, ip=client_ip(request), target_type="ticket",
                 target_id=m.ticket_id, kind=m.kind)
    s.delete(m)
    s.flush()
    remove_files([m])
    return {"ok": True}

