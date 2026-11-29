"""Encryption at rest for secrets kept in the database (TOTP seeds, OIDC client secrets,
identity provider refresh tokens).

Values are Fernet tokens (AES-128-CBC + HMAC-SHA256). The key lives outside the database
in /etc/wiretrack/secret.key, created by the installer, readable only by the service, so a
copied database or backup holds no usable secret. Backups store the key separately.
"""

import os

from cryptography.fernet import Fernet, InvalidToken

from . import config

PREFIX = "enc:v1:"
_cached: Fernet | None = None


def _fernet() -> Fernet:
    global _cached
    if _cached is None:
        path = config.SECRET_KEY_FILE
        if not path.exists():
            # Development and tests: keep a key next to the data instead
            path = config.DATA_DIR / "secret.key"
            if not path.exists():
                path.parent.mkdir(parents=True, exist_ok=True)
                fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
                with os.fdopen(fd, "wb") as f:
                    f.write(Fernet.generate_key())
        _cached = Fernet(path.read_bytes().strip())
    return _cached


def encrypt(value: str | None) -> str | None:
    if not value:
        return None
    return PREFIX + _fernet().encrypt(value.encode()).decode()


def decrypt(value: str | None) -> str:
    if not value:
        return ""
    if not value.startswith(PREFIX):
        raise ValueError("Stored secret isn't encrypted")
    try:
        return _fernet().decrypt(value[len(PREFIX):].encode()).decode()
    except InvalidToken:
        raise ValueError("A stored secret can't be decrypted: /etc/wiretrack/secret.key changed. "
                         "Restore the key from your backup, or enter the secret again.")
