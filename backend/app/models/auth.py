from __future__ import annotations

from datetime import datetime
from typing import TYPE_CHECKING
from uuid import UUID, uuid4

from sqlalchemy import CHAR, CheckConstraint, DateTime, ForeignKey, Index, SmallInteger, String, func, text
from sqlalchemy.dialects.postgresql import ENUM as PG_ENUM
from sqlalchemy.dialects.postgresql import UUID as PG_UUID
from sqlalchemy.orm import Mapped, mapped_column, relationship

from app.db.base import Base
from app.models.enums import DeviceStatus, enum_values

if TYPE_CHECKING:
    from app.models.campaign import Campaign, FieldGroup


class InvitationToken(Base):
    __tablename__ = "invitation_tokens"
    __table_args__ = (
        CheckConstraint("token_code ~ '^[A-Z0-9]{6}$'", name="chk_invitation_token_format"),
        CheckConstraint("max_uses >= 1 AND used_count >= 0 AND used_count <= max_uses", name="chk_invitation_uses"),
        Index(
            "idx_invitation_tokens_active",
            "token_code",
            postgresql_where=text("revoked_at IS NULL"),
        ),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    campaign_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("campaigns.id", ondelete="CASCADE"),
        nullable=False,
    )
    group_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("field_groups.id", ondelete="CASCADE"),
        nullable=False,
    )
    token_code: Mapped[str] = mapped_column(CHAR(6), nullable=False, unique=True)
    label: Mapped[str | None] = mapped_column(String(120), nullable=True)
    max_uses: Mapped[int] = mapped_column(SmallInteger, nullable=False, default=1)
    used_count: Mapped[int] = mapped_column(SmallInteger, nullable=False, default=0)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    created_by: Mapped[str] = mapped_column(String(120), nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )

    campaign: Mapped[Campaign] = relationship()
    group: Mapped[FieldGroup] = relationship()


class Device(Base):
    __tablename__ = "devices"
    __table_args__ = (
        Index("idx_devices_group_status", "group_id", "status"),
        Index("idx_devices_campaign", "campaign_id"),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    campaign_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("campaigns.id", ondelete="RESTRICT"),
        nullable=False,
    )
    group_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("field_groups.id", ondelete="RESTRICT"),
        nullable=False,
    )
    invitation_token_id: Mapped[UUID | None] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("invitation_tokens.id", ondelete="SET NULL"),
        nullable=True,
    )
    brigadista_name: Mapped[str] = mapped_column(String(120), nullable=False)
    token_hash: Mapped[str] = mapped_column(CHAR(64), nullable=False, unique=True)
    token_prefix: Mapped[str] = mapped_column(CHAR(8), nullable=False)
    device_model: Mapped[str] = mapped_column(String(120), nullable=False)
    os_name: Mapped[str] = mapped_column(String(32), nullable=False, default="Android")
    os_version: Mapped[str] = mapped_column(String(32), nullable=False)
    app_version: Mapped[str] = mapped_column(String(32), nullable=False)
    status: Mapped[DeviceStatus] = mapped_column(
        PG_ENUM(
            DeviceStatus,
            name="device_status",
            values_callable=enum_values,
            create_type=False,
        ),
        nullable=False,
        default=DeviceStatus.ACTIVE,
    )
    registered_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )
    last_sync_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
        onupdate=func.now(),
    )

    campaign: Mapped[Campaign] = relationship()
    group: Mapped[FieldGroup] = relationship()
