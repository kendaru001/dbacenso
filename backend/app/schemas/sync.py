from __future__ import annotations

from typing import Literal
from uuid import UUID
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, model_validator


AnswerValue = str | int | float | bool | list[str]


class TrackPointSyncIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    seq_num: int = Field(..., ge=0, description="Índice monotónico por sesión para idempotencia y orden.")
    lat: float = Field(..., ge=-90.0, le=90.0)
    lon: float = Field(..., ge=-180.0, le=180.0)
    altitude_m: float | None = None
    accuracy_m: float = Field(..., ge=0.0, le=5000.0)
    speed_mps: float | None = Field(default=None, ge=0.0)
    on_route: bool
    is_new_segment: bool = False
    recorded_at: AwareDatetime


class ObservationSyncIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    obs_id: UUID = Field(..., description="UUIDv4 generado en cliente (clave de idempotencia).")
    lat: float = Field(..., ge=-90.0, le=90.0)
    lon: float = Field(..., ge=-180.0, le=180.0)
    observer_lat: float | None = Field(default=None, ge=-90.0, le=90.0)
    observer_lon: float | None = Field(default=None, ge=-180.0, le=180.0)
    accuracy_m: float | None = Field(default=None, ge=0.0, le=5000.0)
    answers: dict[str, AnswerValue] = Field(..., min_length=1)
    animal_count: int = Field(default=1, ge=1, le=500)
    notes: str | None = Field(default=None, max_length=1024)
    is_deleted: bool = False
    recorded_at: AwareDatetime

    @model_validator(mode="after")
    def validate_observer_pair(self) -> ObservationSyncIn:
        if (self.observer_lat is None) != (self.observer_lon is None):
            raise ValueError("observer_lat and observer_lon must both be provided or both be null.")
        return self


class SurveySessionSyncIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    session_id: UUID = Field(..., description="UUIDv4 generado en cliente (clave de idempotencia).")
    package_id: UUID
    template_id: UUID
    sector_id: UUID
    travel_mode: Literal["walking", "bicycle", "vehicle"] = "walking"
    weather_code: str | None = Field(default=None, max_length=32, examples=["clear", "cloudy", "rain"])
    started_at: AwareDatetime
    ended_at: AwareDatetime
    notes: str | None = Field(default=None, max_length=2048)
    client_app_version: str = Field(..., min_length=1, max_length=32)
    track_points: list[TrackPointSyncIn] = Field(default_factory=list, max_length=50000)
    observations: list[ObservationSyncIn] = Field(default_factory=list, max_length=10000)

    @model_validator(mode="after")
    def validate_session_window(self) -> SurveySessionSyncIn:
        if self.ended_at < self.started_at:
            raise ValueError("ended_at must be greater than or equal to started_at.")
        return self


class BulkSurveySyncRequest(BaseModel):
    """Lote de sesiones completadas. Acepta Content-Encoding: gzip."""

    model_config = ConfigDict(extra="forbid")

    batch_id: UUID = Field(..., description="UUIDv4 del intento de lote para trazabilidad en logs.")
    sent_at: AwareDatetime
    sessions: list[SurveySessionSyncIn] = Field(..., min_length=1, max_length=50)


class SessionSyncItemResult(BaseModel):
    model_config = ConfigDict(extra="forbid")

    session_id: UUID
    status: Literal["accepted", "duplicate", "rejected"]
    observations_inserted: int = Field(default=0, ge=0)
    observations_duplicated: int = Field(default=0, ge=0)
    track_points_inserted: int = Field(default=0, ge=0)
    computed_distance_m: float = Field(default=0.0, ge=0.0)
    error_code: str | None = None
    error_message: str | None = None


class BulkSurveySyncResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    batch_id: UUID
    server_time: AwareDatetime
    results: list[SessionSyncItemResult]
