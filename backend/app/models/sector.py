from __future__ import annotations

from datetime import datetime
from typing import TYPE_CHECKING
from uuid import UUID, uuid4

from geoalchemy2 import Geometry, WKBElement
from sqlalchemy import CHAR, BigInteger, Boolean, CheckConstraint, DateTime, Float, ForeignKey, Index, Integer, SmallInteger, String, Text, UniqueConstraint, func
from sqlalchemy.dialects.postgresql import ENUM as PG_ENUM
from sqlalchemy.dialects.postgresql import UUID as PG_UUID
from sqlalchemy.orm import Mapped, mapped_column, relationship

from app.db.base import Base, TimestampMixin
from app.models.enums import PackageStatus, ZoneType, enum_values

if TYPE_CHECKING:
    from app.models.campaign import Campaign, FieldGroup
    from app.models.survey_template import SurveyTemplate


class MapBundle(Base):
    __tablename__ = "map_bundles"
    __table_args__ = (
        CheckConstraint("format IN ('pmtiles', 'mbtiles')", name="chk_map_bundles_format"),
        CheckConstraint("min_zoom >= 0 AND max_zoom <= 22 AND min_zoom <= max_zoom", name="chk_map_bundles_zoom"),
        CheckConstraint("ST_IsValid(bounds_geom)", name="chk_map_bundles_bounds_valid"),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    campaign_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("campaigns.id", ondelete="CASCADE"),
        nullable=False,
    )
    name: Mapped[str] = mapped_column(String(160), nullable=False)
    format: Mapped[str] = mapped_column(String(16), nullable=False)
    file_url: Mapped[str] = mapped_column(Text, nullable=False)
    file_size_bytes: Mapped[int] = mapped_column(BigInteger, nullable=False)
    sha256: Mapped[str] = mapped_column(CHAR(64), nullable=False)
    min_zoom: Mapped[int] = mapped_column(SmallInteger, nullable=False, default=10)
    max_zoom: Mapped[int] = mapped_column(SmallInteger, nullable=False, default=18)
    bounds_geom: Mapped[WKBElement] = mapped_column(
        Geometry(geometry_type="POLYGON", srid=4326, spatial_index=True),
        nullable=False,
    )
    version: Mapped[int] = mapped_column(Integer, nullable=False, default=1)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )


class Sector(TimestampMixin, Base):
    __tablename__ = "sectors"
    __table_args__ = (
        UniqueConstraint("campaign_id", "code", name="uq_sectors_campaign_code"),
        CheckConstraint("ST_IsValid(geom)", name="chk_sectors_geom_valid"),
        CheckConstraint(
            "ST_GeometryType(geom) IN ('ST_Polygon', 'ST_MultiPolygon', 'ST_LineString', 'ST_MultiLineString')",
            name="chk_sectors_geom_type",
        ),
        CheckConstraint(
            "route_buffer_m >= 0 AND gps_min_interval_s >= 1 AND gps_min_distance_m >= 0 AND max_sighting_distance_m > 0",
            name="chk_sectors_gps_params",
        ),
        Index("idx_sectors_campaign_zone", "campaign_id", "zone_type"),
    )

    id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True, default=uuid4)
    campaign_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("campaigns.id", ondelete="CASCADE"),
        nullable=False,
    )
    code: Mapped[str] = mapped_column(String(64), nullable=False)
    name: Mapped[str] = mapped_column(String(160), nullable=False)
    zone_type: Mapped[ZoneType] = mapped_column(
        PG_ENUM(
            ZoneType,
            name="zone_type",
            values_callable=enum_values,
            create_type=False,
        ),
        nullable=False,
        default=ZoneType.URBAN,
    )
    locality: Mapped[str | None] = mapped_column(String(160), nullable=True)
    geom: Mapped[WKBElement] = mapped_column(
        Geometry(geometry_type="GEOMETRY", srid=4326, spatial_index=True),
        nullable=False,
    )
    route_buffer_m: Mapped[float] = mapped_column(Float, nullable=False, default=25.0)
    gps_min_interval_s: Mapped[int] = mapped_column(SmallInteger, nullable=False, default=3)
    gps_min_distance_m: Mapped[float] = mapped_column(Float, nullable=False, default=4.0)
    require_manual_pin: Mapped[bool] = mapped_column(Boolean, nullable=False, default=False)
    max_sighting_distance_m: Mapped[float] = mapped_column(Float, nullable=False, default=100.0)

    campaign: Mapped[Campaign] = relationship(back_populates="sectors")


class SurveyPackage(TimestampMixin, Base):
    __tablename__ = "survey_packages"
    __table_args__ = (
        CheckConstraint("available_until IS NULL OR available_until > available_from", name="chk_packages_window"),
        Index("idx_survey_packages_group_status", "group_id", "status", "updated_at"),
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
    sector_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("sectors.id", ondelete="RESTRICT"),
        nullable=False,
    )
    template_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("survey_templates.id", ondelete="RESTRICT"),
        nullable=False,
    )
    map_bundle_id: Mapped[UUID | None] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("map_bundles.id", ondelete="SET NULL"),
        nullable=True,
    )
    name: Mapped[str] = mapped_column(String(160), nullable=False)
    can_repeat: Mapped[bool] = mapped_column(Boolean, nullable=False, default=True)
    status: Mapped[PackageStatus] = mapped_column(
        PG_ENUM(
            PackageStatus,
            name="package_status",
            values_callable=enum_values,
            create_type=False,
        ),
        nullable=False,
        default=PackageStatus.ACTIVE,
    )
    available_from: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    available_until: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    package_version: Mapped[int] = mapped_column(Integer, nullable=False, default=1)

    campaign: Mapped[Campaign] = relationship()
    group: Mapped[FieldGroup] = relationship(back_populates="packages")
    sector: Mapped[Sector] = relationship()
    template: Mapped[SurveyTemplate] = relationship()
    map_bundle: Mapped[MapBundle | None] = relationship()
