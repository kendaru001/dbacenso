from __future__ import annotations

import hashlib
import secrets
import string

from fastapi import Depends
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import ApiException
from app.db.session import get_db
from app.models.auth import Device
from app.models.enums import DeviceStatus

DEVICE_TOKEN_LENGTH = 40
_TOKEN_ALPHABET = string.ascii_letters + string.digits
_bearer_scheme = HTTPBearer(auto_error=False)


def generate_device_token() -> str:
    """Genera un identificador criptográfico de 40 caracteres alfanuméricos."""
    return "".join(secrets.choice(_TOKEN_ALPHABET) for _ in range(DEVICE_TOKEN_LENGTH))


def hash_device_token(raw_token: str) -> str:
    """Retorna el digest SHA-256 hexadecimal (64 chars) del token de dispositivo."""
    return hashlib.sha256(raw_token.encode("utf-8")).hexdigest()


def token_prefix(raw_token: str) -> str:
    return raw_token[:8]


async def get_current_device(
    credentials: HTTPAuthorizationCredentials | None = Depends(_bearer_scheme),
    db: AsyncSession = Depends(get_db),
) -> Device:
    if credentials is None or credentials.scheme.lower() != "bearer":
        raise ApiException(
            status_code=401,
            code="MISSING_BEARER_TOKEN",
            message="Authorization Bearer token is required.",
        )

    raw_token = credentials.credentials.strip()
    if len(raw_token) != DEVICE_TOKEN_LENGTH:
        raise ApiException(
            status_code=401,
            code="INVALID_DEVICE_TOKEN",
            message="Invalid device Bearer token format.",
        )

    digest = hash_device_token(raw_token)
    stmt = select(Device).where(Device.token_hash == digest)
    result = await db.execute(stmt)
    device = result.scalar_one_or_none()
    if device is None:
        raise ApiException(
            status_code=401,
            code="INVALID_DEVICE_TOKEN",
            message="Device token is invalid or unrecognized.",
        )

    if device.status == DeviceStatus.REVOKED:
        raise ApiException(
            status_code=410,
            code="DEVICE_REVOKED",
            message="This device has been revoked from the campaign.",
        )

    return device
