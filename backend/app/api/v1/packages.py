from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Query
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import Settings, get_settings
from app.core.exceptions import ApiException
from app.core.security import get_current_device
from app.db.session import get_db
from app.models.auth import Device
from app.schemas.common import ApiErrorResponse
from app.schemas.packages import PackagesDownloadResponse
from app.services.package_service import get_device_packages

router = APIRouter(prefix="/packages", tags=["packages"])


def _parse_known_package_ids(raw_values: list[str] | None) -> list[UUID]:
    if not raw_values:
        return []
    parsed: list[UUID] = []
    for item in raw_values:
        for part in item.split(","):
            token = part.strip()
            if not token:
                continue
            try:
                parsed.append(UUID(token))
            except ValueError as exc:
                raise ApiException(
                    status_code=422,
                    code="INVALID_PACKAGE_ID",
                    message=f"Invalid UUID in known_package_ids: {token}",
                ) from exc
    return parsed


@router.get(
    "",
    response_model=PackagesDownloadResponse,
    responses={
        401: {"model": ApiErrorResponse},
        410: {"model": ApiErrorResponse},
    },
)
async def download_packages(
    known_package_ids: list[str] | None = Query(
        default=None,
        description="UUIDs de paquetes conocidos localmente (repetidos o separados por coma).",
    ),
    device: Device = Depends(get_current_device),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> PackagesDownloadResponse:
    parsed_ids = _parse_known_package_ids(known_package_ids)
    return await get_device_packages(db, device, parsed_ids, settings)
