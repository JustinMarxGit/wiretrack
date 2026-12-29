"""WireTrack in a browser: the desktop app at the server's own address, made of one HTML page plus its scripts and
styles, all served from this package.

Only the files listed in ASSETS can be fetched, so a request can never reach anything else on disk.
"""

from fastapi import APIRouter
from fastapi.responses import FileResponse

from . import config
from .errors import not_found

router = APIRouter(include_in_schema=False)

WEB_DIR = config.PACKAGE_DIR / "web"
ASSETS = {
    "app.css": "text/css",
    "app.js": "text/javascript",
    "core.js": "text/javascript",
    "ui.js": "text/javascript",
    "tickets.js": "text/javascript",
    "ticket.js": "text/javascript",
    "plan.js": "text/javascript",
    "sites.js": "text/javascript",
    "inventory.js": "text/javascript",
    "time.js": "text/javascript",
    "admin.js": "text/javascript",
    "icon.svg": "image/svg+xml",
    "icons.svg": "image/svg+xml",
    "atkinson-next.woff2": "font/woff2",
}
# Everything comes from this server; no inline scripts or styles, no other sites. Photos, videos and PDFs are fetched
# with the sign-in and shown from memory, which is what blob: is for.
CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data: blob:; "
       "media-src blob:; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")


@router.get("/")
@router.get("/admin")
@router.get("/admin/")
@router.get("/auth/callback")
def page():
    """The app. /admin is where the settings used to be; /auth/callback is where single sign-on sends the browser
    back to, and the page finishes signing in."""
    return FileResponse(WEB_DIR / "app.html", media_type="text/html",
                        headers={"Content-Security-Policy": CSP, "Cache-Control": "no-store"})


@router.get("/assets/{name}")
def asset(name: str):
    media_type = ASSETS.get(name)
    if media_type is None:
        raise not_found("That file")
    # no-cache: the browser checks for a newer copy each time, so an update shows up straight away
    return FileResponse(WEB_DIR / name, media_type=media_type,
                        headers={"Content-Security-Policy": CSP, "Cache-Control": "no-cache"})
