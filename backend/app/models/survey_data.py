from __future__ import annotations

from datetime import datetime
from typing import Any
from uuid import UUID

from geoalchemy2 import Geometry, WKBElement
from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    Computed,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    SmallInteger,
    String,
    Text,
    UniqueConstraint,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import ENUM as PG_ENUM
from sqlalchemy.dialects.postgresql import JSONB, UUID as PG_UUID
from sqlalchemy.orm import Mapped, mapped_column, relationship

from app.db.base import Base
from app.models.enums import SessionStatus, TravelMode, enum_values


class SurveySession(Base):
    __tablename__ = "survey_sessions"
    __table_args__ = (
        CheckConstraint("ended_at >= started_at", name="chk_sessions_times"),
        CheckConstraint("on_route_ratio >= 0.0 AND on_route_ratio <= 1.0", name="chk_sessions_on_route_ratio"),
        CheckConstraint("track_geom IS NULL OR ST_IsValid(track_geom)", name="chk_sessions_track_valid"),
        Index("idx_survey_sessions_package_started", "package_id", "started_at"),
        Index("idx_survey_sessions_device_synced", "device_id", "synced_at"),
        Index("idx_survey_sessions_sector", "sector_id"),
    )

    session_id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True)
    package_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("survey_packages.id", ondelete="RESTRICT"),
        nullable=False,
    )
    device_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("devices.id", ondelete="RESTRICT"),
        nullable=False,
    )
    template_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("survey_templates.id", ondelete="RESTRICT"),
        nullable=False,
    )
    sector_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("sectors.id", ondelete="RESTRICT"),
        nullable=False,
    )
    travel_mode: Mapped[TravelMode] = mapped_column(
        PG_ENUM(
            TravelMode,
            name="travel_mode",
            values_callable=enum_values,
            create_type=False,
        ),
        nullable=False,
        default=TravelMode.WALKING,
    )
    weather_code: Mapped[str | None] = mapped_column(String(32), nullable=True)
    started_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    ended_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    track_geom: Mapped[WKBElement | None] = mapped_column(
        Geometry(geometry_type="LINESTRING", srid=4326, spatial_index=True),
        nullable=True,
    )
    track_distance_m: Mapped[float] = mapped_column(Float(precision=53), nullable=False, default=0.0)
    on_route_ratio: Mapped[float] = mapped_column(Float, nullable=False, default=0.0)
    observation_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    status: Mapped[SessionStatus] = mapped_column(
        PG_ENUM(
            SessionStatus,
            name="session_status",
            values_callable=enum_values,
            create_type=False,
        ),
        nullable=False,
        default=SessionStatus.COMPLETED,
    )
    client_app_version: Mapped[str] = mapped_column(String(32), nullable=False)
    synced_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )

    track_points: Mapped[list[TrackPoint]] = relationship(back_populates="session", cascade="all, delete-orphan")
    observations: Mapped[list[Observation]] = relationship(back_populates="session", cascade="all, delete-orphan")


class TrackPoint(Base):
    __tablename__ = "track_points"
    __table_args__ = (
        UniqueConstraint("session_id", "seq_num", name="uq_track_points_session_seq"),
        CheckConstraint("accuracy_m >= 0.0", name="chk_track_points_accuracy"),
        Index("idx_track_points_session_time", "session_id", "recorded_at"),
    )

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    session_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("survey_sessions.session_id", ondelete="CASCADE"),
        nullable=False,
    )
    seq_num: Mapped[int] = mapped_column(Integer, nullable=False)
    geom: Mapped[WKBElement] = mapped_column(
        Geometry(geometry_type="POINT", srid=4326, spatial_index=True),
        nullable=False,
    )
    altitude_m: Mapped[float | None] = mapped_column(Float(precision=53), nullable=True)
    accuracy_m: Mapped[float] = mapped_column(Float, nullable=False)
    speed_mps: Mapped[float | None] = mapped_column(Float, nullable=True)
    on_route: Mapped[bool] = mapped_column(Boolean, nullable=False)
    is_new_segment: Mapped[bool] = mapped_column(Boolean, nullable=False, default=False)
    recorded_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)

    session: Mapped[SurveySession] = relationship(back_populates="track_points")


class Observation(Base):
    __tablename__ = "observations"
    __table_args__ = (
        CheckConstraint("animal_count >= 1 AND animal_count <= 500", name="chk_observations_count"),
        Index(
            "idx_observations_geom_gist",
            "geom",
            postgresql_using="gist",
            postgresql_where=text("is_deleted = FALSE"),
        ),
        Index(
            "idx_observations_answers_gin",
            "answers",
            postgresql_using="gin",
            postgresql_ops={"answers": "jsonb_path_ops"},
            postgresql_where=text("is_deleted = FALSE"),
        ),
        Index(
            "idx_observations_species_time",
            "species_code",
            "recorded_at",
            postgresql_where=text("is_deleted = FALSE"),
        ),
        Index("idx_observations_session", "session_id"),
    )

    obs_id: Mapped[UUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True)
    session_id: Mapped[UUID] = mapped_column(
        PG_UUID(as_uuid=True),
        ForeignKey("survey_sessions.session_id", ondelete="CASCADE"),
        nullable=False,
    )
    geom: Mapped[WKBElement] = mapped_column(
        Geometry(geometry_type="POINT", srid=4326, spatial_index=False),
        nullable=False,
    )
    observer_geom: Mapped[WKBElement | None] = mapped_column(
        Geometry(geometry_type="POINT", srid=4326, spatial_index=False),
        nullable=True,
    )
    accuracy_m: Mapped[float | None] = mapped_column(Float, nullable=True)
    answers: Mapped[dict[str, Any]] = mapped_column(JSONB, nullable=False)
    species_code: Mapped[str | None] = mapped_column(
        String(32),
        Computed("answers ->> 'species'", persisted=True),
        nullable=True,
    )
    animal_count: Mapped[int] = mapped_column(SmallInteger, nullable=False, default=1)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    is_deleted: Mapped[bool] = mapped_column(Boolean, nullable=False, default=False)
    recorded_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    synced_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )

    session: Mapped[SurveySession] = relationship(back_populates="observations")
