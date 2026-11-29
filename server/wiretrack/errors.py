"""API errors carry a stable code for the app and a plain-language message for people."""

from fastapi import HTTPException


class ApiError(HTTPException):
    def __init__(self, status: int, code: str, message: str, **extra):
        super().__init__(status_code=status, detail={"error": code, "message": message, **extra})


def bad_request(message: str, code: str = "invalid") -> ApiError:
    return ApiError(400, code, message)


def not_found(what: str = "That") -> ApiError:
    return ApiError(404, "not_found", f"{what} doesn't exist.")


def forbidden(message: str = "You don't have permission to do that.") -> ApiError:
    return ApiError(403, "forbidden", message)


def conflict(message: str, code: str = "conflict") -> ApiError:
    return ApiError(409, code, message)
