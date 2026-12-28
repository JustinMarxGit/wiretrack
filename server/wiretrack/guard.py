"""Looks at request bodies before the rest of the server does.

FastAPI reads a whole body, and writes uploads to the disk, before it checks who is asking. So without this, anyone who
can reach the server could fill the disk with an upload that is then refused.
"""

from fastapi.concurrency import run_in_threadpool
from starlette.datastructures import Headers
from starlette.responses import JSONResponse

from . import db, security
from .models import Token

MAX_JSON = 8 * 1024 * 1024
FORM_EXTRA = 5 * 1024 * 1024  # the thumbnail and the other fields that come with a file


def _known(authorization: str) -> bool:
    """Whether this is one of our tokens. The request itself still checks everything else about it."""
    if not authorization.lower().startswith("bearer "):
        return False
    with db.session() as s:
        return s.get(Token, security.token_hash(authorization[7:].strip())) is not None


class BodyGuard:
    def __init__(self, app, max_upload: int):
        self.app, self.max_upload = app, max_upload

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["method"] in ("GET", "HEAD", "OPTIONS"):
            return await self.app(scope, receive, send)
        headers = Headers(scope=scope)
        form = headers.get("content-type", "").lower().startswith("multipart/")
        limit = self.max_upload + FORM_EXTRA if form else MAX_JSON
        message = f"That's over the {limit // (1024 * 1024)} MB limit."
        length = headers.get("content-length", "")
        if length.isdigit() and int(length) > limit:
            return await JSONResponse({"error": "too_large", "message": message}, 413)(scope, receive, send)

        if form and not await run_in_threadpool(_known, headers.get("authorization", "")):
            # Read to the end and thrown away: answering halfway looks like a lost connection to the phone, which
            # would then try the same upload again instead of signing in
            while (part := await receive())["type"] == "http.request" and part.get("more_body"):
                pass
            # The same answers as auth.py: a phone only swaps its old token for a new one on "token_expired"
            error = {"error": "token_expired", "message": "Your session expired. Refresh or sign in again."} \
                if headers.get("authorization", "").lower().startswith("bearer ") \
                else {"error": "not_signed_in", "message": "Please sign in."}
            return await JSONResponse(error, 401)(scope, receive, send)

        seen, answered = 0, False

        async def counted():
            nonlocal seen
            part = await receive()
            seen += len(part.get("body", b""))
            # A body sent in pieces, without saying how much: past the limit, the app is told the sender went away
            return {"type": "http.disconnect"} if seen > limit else part

        async def reply(part):
            nonlocal answered
            if seen <= limit or answered:
                answered = True
                await send(part)

        try:
            await self.app(scope, counted, reply)
        except Exception:
            if seen <= limit:
                raise
        if seen > limit and not answered:
            await JSONResponse({"error": "too_large", "message": message}, 413)(scope, receive, send)
