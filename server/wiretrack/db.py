"""Database engine and sessions (SQLAlchemy 2, PostgreSQL through psycopg 3)."""

from collections.abc import Iterator
from contextlib import contextmanager
from typing import Annotated

from fastapi import Depends
from sqlalchemy import create_engine
from sqlalchemy.engine import Engine
from sqlalchemy.orm import Session, sessionmaker

from . import config

_engine: Engine | None = None
_factory: sessionmaker | None = None


def engine() -> Engine:
    global _engine, _factory
    if _engine is None:
        _engine = create_engine(config.database_url(), pool_pre_ping=True, pool_size=10, max_overflow=10)
        _factory = sessionmaker(_engine, expire_on_commit=False)
    return _engine


def reset() -> None:
    """Forget the engine (tests point WIRETRACK_DATABASE_URL somewhere else)."""
    global _engine, _factory
    if _engine is not None:
        _engine.dispose()
    _engine = _factory = None


@contextmanager
def session() -> Iterator[Session]:
    engine()
    s = _factory()
    try:
        yield s
        s.commit()
    except BaseException:
        s.rollback()
        raise
    finally:
        s.close()


def get_session() -> Iterator[Session]:
    """FastAPI dependency: one transaction per request, committed when the handler returns."""
    with session() as s:
        yield s


# Function scope commits before the response is sent, so a failed commit is a 500, not a false 200
DB = Annotated[Session, Depends(get_session, scope="function")]
