from __future__ import annotations

import math
import re
from datetime import datetime, timedelta, timezone
from typing import Literal
from uuid import UUID
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, field_validator, model_validator


AnswerValue = str | int | float | bool | list[str]
_MIN_VALID_TIMESTAMP = datetime(2024, 1, 1, tzinfo=timezone.utc)
_MAX_FUTURE_SKEW = timedelta(minutes=15)
_MAX_SESSION_DURATION = timedelta(hours=48)
_ANSWER_KEY_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
MAX_ANSWER_KEYS = 64


def _validate_sync_timestamp(dt: datetime, label: str) -> datetime:
    utc_dt = dt.astimezone(timezone.utc)
    if utc_dt < _MIN_VALID_TIMESTAMP:
        raise ValueError(f"{label} precedes campaign epoch.")
    if utc_dt > datetime.now(timezone.utc) + _MAX_FUTURE_SKEW:
        raise ValueError(f"{label} cannot be far in the future.")
    return dt


class TrackPointSyncIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    seq_num: int = Field(..., ge=0, le=200_000, description="Índice monotónico por sesión para idempotencia y orden.")
    lat: float = Field(..., ge=-90.0, le=90.0)
    lon: float = Field(..., ge=-180.0, le=180.0)
    altitude_m: float | None = Field(default=None, ge=-500.0, le=9000.0)
    accuracy_m: float = Field(..., ge=0.0, le=5000.0)
    speed_mps: float | None = Field(default=None, ge=0.0, le=150.0)
    on_route: bool
    is_new_segment: bool = False
    recorded_at: AwareDatetime

    @field_validator("lat", "lon", "accuracy_m")
    @classmethod
    def check_finite_required(cls, v: float) -> float:
        if not math.isfinite(v):
            raise ValueError("Numeric coordinate/accuracy must be finite.")
        return v

    @field_validator("altitude_m", "speed_mps")
    @classmethod
    def check_finite_optional(cls, v: float | None) -> float | None:
        if v is not None and not math.isfinite(v):
            raise ValueError("Optional telemetry numeric value must be finite.")
        return v

    @field_validator("recorded_at")
    @classmethod
    def check_recorded_at(cls, v: datetime) -> datetime:
        return _validate_sync_timestamp(v, "track_point.recorded_at")


class ObservationSyncIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    obs_id: UUID = Field(..., description="UUIDv4 generado en cliente (clave de idempotencia).")
    lat: float = Field(..., ge=-90.0, le=90.0)
    lon: float = Field(..., ge=-180.0, le=180.0)
    observer_lat: float | None = Field(default=None, ge=-90.0, le=90.0)
    observer_lon: float | None = Field(default=None, ge=-180.0, le=180.0)
    accuracy_m: float | None = Field(default=None, ge=0.0, le=5000.0)
    answers: dict[str, AnswerValue] = Field(..., min_length=1, max_length=MAX_ANSWER_KEYS)
    animal_count: int = Field(default=1, ge=1, le=500)
    notes: str | None = Field(default=None, max_length=1024)
    is_deleted: bool = False
    recorded_at: AwareDatetime

    @field_validator("lat", "lon")
    @classmethod
    def check_finite_obs_coords(cls, v: float) -> float:
        if not math.isfinite(v):
            raise ValueError("Observation coordinates must be finite.")
        return v

    @field_validator("observer_lat", "observer_lon", "accuracy_m")
    @classmethod
    def check_finite_obs_optional(cls, v: float | None) -> float | None:
        if v is not None and not math.isfinite(v):
            raise ValueError("Optional observation metric must be finite.")
        return v

    @field_validator("recorded_at")
    @classmethod
    def check_obs_recorded_at(cls, v: datetime) -> datetime:
        return _validate_sync_timestamp(v, "observation.recorded_at")

    @field_validator("answers")
    @classmethod
    def validate_answers_bounds(cls, v: dict[str, AnswerValue]) -> dict[str, AnswerValue]:
        for key, val in v.items():
            if not _ANSWER_KEY_RE.fullmatch(key):
                raise ValueError(f"Invalid answer key format: {key}")
            if isinstance(val, str) and len(val) > 512:
                raise ValueError(f"Answer '{key}' exceeds maximum length of 512 characters.")
            elif isinstance(val, float) and not math.isfinite(val):
                raise ValueError(f"Answer '{key}' contains non-finite float.")
            elif isinstance(val, list):
                if len(val) > 32:
                    raise ValueError(f"Answer '{key}' exceeds maximum of 32 selections.")
                for item in val:
                    if len(item) > 128:
                        raise ValueError(f"Answer '{key}' list element exceeds 128 characters.")
        return v

    @model_validator(mode="after")
    def validate_observer_pair(self) -> ObservationSyncIn:
        if (self.observer_lat is None) != (self.observer_lon is None):
            raise ValueError("observer_lat and observer_lon must both be provided or both be null.")
        return self


class SurveySessionSyncIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    session_id: UUID = Field(..., description="UUIDv4 generado en cliente (clave de idempotencia).")
    device_id: UUID | None = Field(
        default=None,
        description="Si se envía, debe coincidir exactamente con el dispositivo del Bearer token.",
    )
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

    @field_validator("started_at", "ended_at")
    @classmethod
    def check_session_timestamps(cls, v: datetime) -> datetime:
        return _validate_sync_timestamp(v, "session timestamp")

    @model_validator(mode="after")
    def validate_session_window(self) -> SurveySessionSyncIn:
        if self.ended_at < self.started_at:
            raise ValueError("ended_at must be greater than or equal to started_at.")
        if (self.ended_at - self.started_at) > _MAX_SESSION_DURATION:
            raise ValueError("Session duration exceeds 48 hours.")
        return self


class BulkSurveySyncRequest(BaseModel):
    """Lote de sesiones completadas. Acepta Content-Encoding: gzip."""

    model_config = ConfigDict(extra="forbid")

    batch_id: UUID = Field(..., description="UUIDv4 del intento de lote para trazabilidad en logs.")
    device_id: UUID | None = Field(
        default=None,
        description="Si se envía, debe coincidir exactamente con el dispositivo autenticado.",
    )
    sent_at: AwareDatetime
    sessions: list[SurveySessionSyncIn] = Field(..., min_length=1, max_length=50)

    @field_validator("sent_at")
    @classmethod
    def check_sent_at(cls, v: datetime) -> datetime:
        return _validate_sync_timestamp(v, "sent_at")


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
