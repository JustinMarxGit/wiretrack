"""Load test: python bench/api_bench.py (W=<workers>). Starts an embedded Postgres + uvicorn and measures req/s and latency."""
import asyncio
import os
import subprocess
import sys
import tempfile
import time

import httpx
import pgserver

srv = pgserver.get_server(os.path.join(tempfile.gettempdir(), 'wiretrack-bench-pg'), cleanup_mode=None)
srv.psql("drop database if exists bench with (force);"); srv.psql("create database bench;")
url = srv.get_uri("bench").replace("postgresql://", "postgresql+psycopg://")
env = dict(os.environ, WIRETRACK_DATABASE_URL=url, WIRETRACK_DATA_DIR=os.path.join(tempfile.gettempdir(), "wiretrack-bench-data"), PYTHONPATH=".")
subprocess.run([sys.executable, "-m", "wiretrack.cli", "migrate"], env=env, check=True)
subprocess.run([sys.executable, "-m", "wiretrack.cli", "create-admin", "bench"], env={**env, "WIRETRACK_ADMIN_PASSWORD": "Volt-meter-9876"}, check=True)
p = subprocess.Popen([sys.executable, "-m", "uvicorn", "wiretrack.main:app", "--port", "8765", "--log-level", "warning", "--workers", os.environ.get("W","1")], env=env)
time.sleep(4)
try:
    c = httpx.Client(base_url="http://127.0.0.1:8765")
    t = c.post("/api/auth/login", json={"username": "bench", "password": "Volt-meter-9876"}).json()
    h = {"Authorization": "Bearer " + t["access_token"]}
    async def run(path, n=2000, conc=20, headers=None):
        lat = []
        async with httpx.AsyncClient(base_url="http://127.0.0.1:8765", limits=httpx.Limits(max_connections=conc)) as ac:
            sem = asyncio.Semaphore(conc)
            async def one():
                async with sem:
                    s = time.perf_counter(); r = await ac.get(path, headers=headers); lat.append(time.perf_counter() - s); assert r.status_code < 500
            s = time.perf_counter(); await asyncio.gather(*[one() for _ in range(n)]); el = time.perf_counter() - s
        lat.sort()
        print(f"{path:20} {n/el:7.0f} req/s  p50 {lat[len(lat)//2]*1000:5.1f} ms  p99 {lat[int(len(lat)*.99)]*1000:5.1f} ms")
    asyncio.run(run("/api/status"))
    asyncio.run(run("/api/me", headers=h)); asyncio.run(run("/api/me", n=300, conc=1, headers=h))
    s = time.perf_counter(); c.post("/api/auth/login", json={"username": "bench", "password": "Volt-meter-9876"}); print(f"login (argon2) {1000*(time.perf_counter()-s):.0f} ms")
finally:
    p.terminate()
