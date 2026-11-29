"""The WireTrack server: JSON API for the Android app, plus the web admin at /admin."""

import logging
import threading
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import bootstrap, config, db, home, web
from .api import admin, auth_routes, checklists, inventory, me, media, prefs, system, time, work

log = logging.getLogger("wiretrack")


def _housekeeping(stop: threading.Event) -> None:
    while not stop.wait(3600):
        try:
            with db.session() as s:
                bootstrap.cleanup(s)
        except Exception:
            log.exception("Housekeeping failed")


@asynccontextmanager
async def lifespan(app: FastAPI):
    with db.session() as s:
        bootstrap.seed_roles(s)
    stop = threading.Event()
    threading.Thread(target=_housekeeping, args=(stop,), daemon=True, name="housekeeping").start()
    yield
    stop.set()


def create_app() -> FastAPI:
    app = FastAPI(title="WireTrack", version=config.VERSION, lifespan=lifespan, docs_url="/api/docs",
                  redoc_url=None, openapi_url="/api/openapi.json")
    for r in (home.router, auth_routes.router, me.router, admin.router, work.router, media.router,
              system.router, inventory.router, checklists.router, time.router, prefs.router, web.router):
        app.include_router(r)
    app.add_middleware(GZipMiddleware, minimum_size=1000)

    @app.middleware("http")
    async def headers(request: Request, call_next):
        response = await call_next(request)
        h = response.headers
        h["X-WireTrack-Version"] = config.VERSION
        h["X-Content-Type-Options"] = "nosniff"
        h["Referrer-Policy"] = "no-referrer"
        h["X-Frame-Options"] = "DENY"
        if request.url.path.startswith("/api/") and not request.url.path.startswith("/api/docs"):
            h["Cache-Control"] = "no-store"
            h.setdefault("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
        if config.BASE_URL.startswith("https://"):
            h["Strict-Transport-Security"] = "max-age=31536000"
        return response

    @app.exception_handler(StarletteHTTPException)
    async def http_error(request: Request, exc: StarletteHTTPException):
        body = exc.detail if isinstance(exc.detail, dict) else {"error": "http_error", "message": str(exc.detail)}
        return JSONResponse(body, status_code=exc.status_code, headers=getattr(exc, "headers", None))

    @app.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError):
        first = exc.errors()[0] if exc.errors() else {}
        field = ".".join(str(p) for p in first.get("loc", [])[1:])
        return JSONResponse({"error": "invalid", "message": f"{field or 'Request'}: {first.get('msg', 'invalid')}",
                             "fields": [".".join(str(p) for p in e.get("loc", [])[1:]) for e in exc.errors()]},
                            status_code=422)

    return app


app = create_app()
