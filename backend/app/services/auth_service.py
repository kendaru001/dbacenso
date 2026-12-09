from __future__ import annotations

from datetime import datetime, timezone

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import selectinload

from app.core.exceptions import ApiException
from app.core.security import generate_device_token, hash_device_token, token_prefix
from app.models.auth import Device, InvitationToken
from app.models.enums import DeviceStatus
from app.schemas.auth import CampaignSummary, DeviceRegisterRequest, DeviceRegisterResponse


async def register_device(
    db: AsyncSession,
    payload: DeviceRegisterRequest,
) -> DeviceRegisterResponse:
    now = datetime.now(timezone.utc)

    stmt = (
        select(InvitationToken)
        .options(
            selectinload(InvitationToken.campaign),
            selectinload(InvitationToken.group),
        )
        .where(InvitationToken.token_code == payload.invitation_token)
        .with_for_update()
    )
    result = await db.execute(stmt)
    token_row = result.scalar_one_or_none()

    if token_row is None:
        raise ApiException(
            status_code=404,
            code="INVITATION_TOKEN_NOT_FOUND",
            message="Invitation token does not exist.",
        )

    expires_at = token_row.expires_at
    if expires_at.tzinfo is None:
        expires_at = expires_at.replace(tzinfo=timezone.utc)

    if token_row.revoked_at is not None:
        raise ApiException(
            status_code=410,
            code="INVITATION_TOKEN_REVOKED",
            message="Invitation token has been revoked.",
        )
    if expires_at <= now:
        raise ApiException(
            status_code=410,
            code="INVITATION_TOKEN_EXPIRED",
            message="Invitation token has expired.",
        )
    if token_row.used_count >= token_row.max_uses:
        raise ApiException(
            status_code=410,
            code="INVITATION_TOKEN_EXHAUSTED",
            message="Invitation token has already been used.",
        )
    if not token_row.campaign.is_active:
        raise ApiException(
            status_code=410,
            code="CAMPAIGN_INACTIVE",
            message="Associated campaign is no longer active.",
        )

    raw_token = generate_device_token()
    device = Device(
        campaign_id=token_row.campaign_id,
        group_id=token_row.group_id,
        invitation_token_id=token_row.id,
        brigadista_name=payload.brigadista_name,
        token_hash=hash_device_token(raw_token),
        token_prefix=token_prefix(raw_token),
        device_model=payload.device_model,
        os_name=payload.os_name,
        os_version=payload.os_version,
        app_version=payload.app_version,
        status=DeviceStatus.ACTIVE,
        registered_at=now,
    )
    token_row.used_count += 1
    db.add(device)
    await db.commit()
    await db.refresh(device)

    return DeviceRegisterResponse(
        device_id=device.id,
        device_token=raw_token,
        token_type="Bearer",
        brigadista_name=device.brigadista_name,
        group_id=token_row.group.id,
        group_name=token_row.group.name,
        campaign=CampaignSummary(
            id=token_row.campaign.id,
            code=token_row.campaign.code,
            name=token_row.campaign.name,
            municipality=token_row.campaign.municipality,
        ),
        registered_at=device.registered_at,
    )
