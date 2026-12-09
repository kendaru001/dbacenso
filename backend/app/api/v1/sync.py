from __future__ import annotations

from fastapi import APIRouter, Depends
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.security import get_current_device
from app.db.session import get_db
from app.models.auth import Device
from app.schemas.common import ApiErrorResponse
from app.schemas.sync import BulkSurveySyncRequest, BulkSurveySyncResponse
from app.services.sync_service import sync_survey_batch

router = APIRouter(prefix="/surveys", tags=["surveys"])


@router.post(
    "/sync",
    response_model=BulkSurveySyncResponse,
    responses={
        400: {"model": ApiErrorResponse},
        401: {"model": ApiErrorResponse},
        410: {"model": ApiErrorResponse},
        413: {"model": ApiErrorResponse},
    },
)
async def sync_surveys(
    payload: BulkSurveySyncRequest,
    device: Device = Depends(get_current_device),
    db: AsyncSession = Depends(get_db),
) -> BulkSurveySyncResponse:
    return await sync_survey_batch(db, device, payload)
