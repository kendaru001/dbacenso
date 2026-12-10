from __future__ import annotations

from fastapi import APIRouter, Depends, Request, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import ApiException
from app.core.rate_limit import (
    auth_register_limiter,
    auth_token_lockout,
    extract_client_ip,
    rate_limit_dependency,
)
from app.db.session import get_db
from app.schemas.auth import DeviceRegisterRequest, DeviceRegisterResponse
from app.schemas.common import ApiErrorResponse
from app.services.auth_service import register_device

router = APIRouter(prefix="/auth", tags=["auth"])


@router.post(
    "/register",
    response_model=DeviceRegisterResponse,
    status_code=status.HTTP_201_CREATED,
    responses={
        404: {"model": ApiErrorResponse},
        410: {"model": ApiErrorResponse},
        429: {"model": ApiErrorResponse},
    },
)
async def register_field_device(
    payload: DeviceRegisterRequest,
    request: Request,
    _rate_limit: None = Depends(rate_limit_dependency("device_register", auth_register_limiter)),
    db: AsyncSession = Depends(get_db),
) -> DeviceRegisterResponse:
    lock_key = f"reg:{extract_client_ip(request)}"
    auth_token_lockout.ensure_not_locked(lock_key)
    try:
        resp = await register_device(db, payload)
    except ApiException as exc:
        if exc.status_code in (404, 410):
            auth_token_lockout.record_failure(lock_key)
        raise
    auth_token_lockout.record_success(lock_key)
    return resp
