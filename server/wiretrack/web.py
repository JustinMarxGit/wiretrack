"""The web admin at /admin: one HTML page plus its script and styles, all served from this package.

Only the files listed in ASSETS can be fetched, so a request can never reach anything else on disk.
"""

from fastapi import APIRouter
from fastapi.responses import FileResponse

from . import config
from .errors import not_found

router = APIRouter(include_in_schema=False)

WEB_DIR = config.PACKAGE_DIR / "web"
ASSETS = {
    "admin.js": "text/javascript",
    "admin.css": "text/css",
    "icon.svg": "image/svg+xml",
}
# Everything comes from this server; no inline scripts or styles, no other sites
CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; "
       "form-action 'self'; base-uri 'none'; frame-ancestors 'none'")


def _page() -> FileResponse:
    return FileResponse(WEB_DIR / "admin.html", media_type="text/html",
                        headers={"Content-Security-Policy": CSP, "Cache-Control": "no-store"})


@router.get("/admin")
@router.get("/admin/")
def admin_page():
    return _page()


@router.get("/auth/callback")
def sso_callback_page():
    """Where single sign-on sends the browser back to; the page finishes signing in."""
    return _page()


@router.get("/admin/assets/{name}")
def asset(name: str):
    media_type = ASSETS.get(name)
    if media_type is None:
        raise not_found("That file")
    # no-cache: the browser checks for a newer copy each time, so an update shows up straight away
    return FileResponse(WEB_DIR / name, media_type=media_type,
                        headers={"Content-Security-Policy": CSP, "Cache-Control": "no-cache"})
