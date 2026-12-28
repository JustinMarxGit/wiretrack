"""The page people see when they open the server's address in a browser."""

from html import escape

from fastapi import APIRouter
from fastapi.responses import HTMLResponse
from sqlalchemy import func, select

from . import config
from .db import DB
from .models import User

router = APIRouter()

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>WireTrack</title>
<style>
  :root {{ color-scheme: light dark; --bg: #f6f5f1; --fg: #1d1d1b; --muted: #6b6a64; --line: #dcdad2;
           --accent: #e8a10f; }}
  @media (prefers-color-scheme: dark) {{ :root {{ --bg: #161614; --fg: #ecebe6; --muted: #9b9a93; --line: #34332f; }} }}
  * {{ box-sizing: border-box; }}
  body {{ margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 24px 16px;
         background: var(--bg); color: var(--fg); font: 16px/1.5 system-ui, -apple-system, "Segoe UI", sans-serif; }}
  main {{ width: 100%; max-width: 440px; }}
  h1 {{ font-size: 28px; margin: 0 0 4px; letter-spacing: -0.02em; display: flex; align-items: center; gap: 10px; }}
  h1 svg {{ flex: none; }}
  .status {{ display: inline-flex; align-items: center; gap: 8px; color: var(--muted); margin-bottom: 28px; }}
  .dot {{ width: 9px; height: 9px; border-radius: 50%; background: {dot}; }}
  dl {{ margin: 0 0 28px; border-top: 1px solid var(--line); }}
  dl div {{ display: flex; justify-content: space-between; gap: 16px; padding: 10px 0;
            border-bottom: 1px solid var(--line); }}
  dt {{ color: var(--muted); }}
  dd {{ margin: 0; text-align: right; overflow-wrap: anywhere; }}
  p {{ margin: 0 0 12px; color: var(--muted); }}
  a {{ color: inherit; text-decoration-color: var(--accent); text-underline-offset: 3px; }}
</style>
</head>
<body>
<main>
  <h1><svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"
    stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M13 2 4 14h7l-1 8 9-12h-7z"
    fill="var(--accent)" stroke="var(--accent)"/></svg>WireTrack</h1>
  <div class="status"><span class="dot"></span>{status}</div>
  <dl>
    <div><dt>Server address</dt><dd>{address}</dd></div>
    <div><dt>Version</dt><dd>{version}</dd></div>
  </dl>
  <p>{next}</p>
  <p><a href="/admin">Web admin</a> · {docs}
     <a href="https://github.com/{repo}">Source code</a></p>
</main>
</body>
</html>"""


@router.get("/", response_class=HTMLResponse, include_in_schema=False)
def home(s: DB):
    ready = bool(s.scalar(select(func.count()).select_from(User).where(User.is_global_admin)))
    html = PAGE.format(
        dot="#3a9d5d" if ready else "#e8a10f",
        status="Running" if ready else "Running, but setup isn't finished",
        address=escape(config.BASE_URL),
        version=escape(config.VERSION),
        next=("Use this address in the WireTrack app on your phone to sign in."
              if ready else "Run <code>wiretrack-setup</code> on the server to create the admin account."),
        docs='<a href="/api/docs">API documentation</a> ·' if config.API_DOCS else "",
        repo=escape(config.REPO),
    )
    return HTMLResponse(html, headers={
        "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'",
        "Cache-Control": "no-store",
    })
