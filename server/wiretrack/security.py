"""Passwords, tokens, two-factor codes and throttling.

Notes (OWASP Password Storage / Authentication / Session Management cheat sheets):
- Passwords are hashed with Argon2id (argon2-cffi defaults: 64 MiB, 3 passes), upgraded
  on login when the parameters change. Unknown usernames still pay for a hash check, so
  timing doesn't reveal which accounts exist.
- Tokens are 256-bit random values; only their SHA-256 is stored.
- TOTP codes are accepted once (the time step is remembered) with ±1 step of clock drift.
  Recovery codes are single use and stored hashed.
"""

import base64
import hashlib
import hmac
import ipaddress
import re
import secrets
import threading
import time
from collections import deque

import pyotp
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError, VerifyMismatchError

_hasher = PasswordHasher()
_DUMMY_HASH = _hasher.hash(secrets.token_hex(16))

USERNAME = re.compile(r"^[a-z0-9][a-z0-9._-]{1,30}[a-z0-9]$")
MIN_PASSWORD = 10
COMMON_PASSWORDS = {
    "password", "password1", "password12", "password123", "1234567890", "12345678910", "qwertyuiop",
    "iloveyou12", "letmein123", "welcome123", "admin12345", "administrator", "changeme123", "wiretrack1",
    "wiretrack123", "electrician", "qwerty1234", "abc1234567",
}


# Passwords ---------------------------------------------------------------------

def hash_password(password: str) -> str:
    return _hasher.hash(password)


def verify_password(password: str, stored: str | None) -> bool:
    if not stored:
        _burn(password)
        return False
    try:
        return _hasher.verify(stored, password)
    except (VerifyMismatchError, VerificationError, InvalidHashError):
        return False


def _burn(password: str) -> None:
    """Same work as a real check, for accounts that don't exist or have no password."""
    try:
        _hasher.verify(_DUMMY_HASH, password)
    except (VerifyMismatchError, VerificationError, InvalidHashError):
        pass


def needs_rehash(stored: str) -> bool:
    try:
        return _hasher.check_needs_rehash(stored)
    except InvalidHashError:
        return True


def password_problem(password: str, username: str = "") -> str | None:
    """Plain-language reason a new password isn't allowed, or None."""
    if len(password) < MIN_PASSWORD:
        return f"Use at least {MIN_PASSWORD} characters."
    if len(password) > 256:
        return "Use at most 256 characters."
    if password.lower() in COMMON_PASSWORDS or len(set(password)) < 4:
        return "That password is too easy to guess."
    if username and username.lower() in password.lower():
        return "Don't put your username in your password."
    return None


# Tokens ---------------------------------------------------------------------------

def new_token() -> str:
    return secrets.token_urlsafe(32)


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def pkce_challenge(verifier: str) -> str:
    return base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()


def same(a: str, b: str) -> bool:
    return hmac.compare_digest(a.encode(), b.encode())


# Two-factor ----------------------------------------------------------------------------

def new_totp_secret() -> str:
    return pyotp.random_base32()


def totp_uri(secret: str, account: str, issuer: str = "WireTrack") -> str:
    return pyotp.TOTP(secret).provisioning_uri(name=account, issuer_name=issuer)


def check_totp(secret: str, code: str, last_step: int, now: float | None = None) -> int | None:
    """Returns the matched time step (store it to stop replays) or None."""
    code = re.sub(r"\s", "", code or "")
    if not re.fullmatch(r"\d{6}", code):
        return None
    totp = pyotp.TOTP(secret)
    now = time.time() if now is None else now
    step = int(now // totp.interval)
    for s in (step - 1, step, step + 1):
        if s > last_step and hmac.compare_digest(totp.generate_otp(s), code):
            return s
    return None


def new_recovery_codes(n: int = 10) -> tuple[list[str], list[str]]:
    """Returns (codes to show once, hashes to store)."""
    codes = ["-".join(secrets.token_hex(2) for _ in range(3)) for _ in range(n)]
    return codes, [token_hash(c) for c in codes]


def normalise_recovery_code(code: str) -> str:
    c = re.sub(r"[^0-9a-f]", "", (code or "").lower())
    return "-".join(c[i:i + 4] for i in range(0, len(c), 4))


# Throttling ----------------------------------------------------------------------------

def lock_seconds(failures: int) -> int:
    """No delay for the first 4 failures, then 1 min doubling up to 1 hour."""
    if failures < 5:
        return 0
    return min(60 * 2 ** (failures - 5), 3600)


def network_of(ip: str) -> str:
    """One IPv6 connection has a whole /64 to pick addresses from, so those count as one; anything else is itself."""
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        return ip
    if addr.version == 4:
        return ip
    if addr.ipv4_mapped:
        return str(addr.ipv4_mapped)
    return str(ipaddress.ip_network((addr.packed[:8] + bytes(8), 64)))


class RateLimiter:
    """Sliding-window counter per key (an IP address), in memory. Enough for one server process."""

    def __init__(self, limit: int, window: float):
        self.limit, self.window = limit, window
        self._hits: dict[str, deque] = {}
        self._lock = threading.Lock()

    def hit(self, key: str, now: float | None = None) -> bool:
        """Records an attempt; False when the key is over its limit."""
        now = time.monotonic() if now is None else now
        key = network_of(key)
        with self._lock:
            q = self._hits.setdefault(key, deque())
            while q and q[0] <= now - self.window:
                q.popleft()
            if len(q) >= self.limit:
                return False
            q.append(now)
            if len(self._hits) > 10000:  # forget idle keys so memory stays bounded
                for k in [k for k, v in self._hits.items() if not v or v[-1] <= now - self.window]:
                    del self._hits[k]
            return True

    def reset(self) -> None:
        with self._lock:
            self._hits.clear()


def ip_in(ip: str, networks: list[str]) -> bool:
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        return False
    for net in networks:
        try:
            if addr in ipaddress.ip_network(net, strict=False):
                return True
        except ValueError:
            continue
    return False
