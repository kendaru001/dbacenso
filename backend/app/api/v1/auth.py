from __future__ import annotations

from fastapi import APIRouter, Depends, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.rate_limit import auth_register_limiter, rate_limit_dependency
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
    _rate_limit: None = Depends(rate_limit_dependency("device_register", auth_register_limiter)),
    db: AsyncSession = Depends(get_db),
) -> DeviceRegisterResponse:
    return await register_device(db, payload)
