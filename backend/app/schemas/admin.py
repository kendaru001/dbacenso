from __future__ import annotations

from typing import Any, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field

from app.schemas.common import SectorGeometry


class AdminOverviewOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    campaign_name: str
    municipality: str
    total_sectors: int
    active_devices: int
    total_sessions: int
    total_observations: int
    total_animals: int
    total_dogs: int
    total_cats: int
    total_km_surveyed: float
    total_area_km2: float
    animals_per_km2: float
    animals_per_km: float
    collar_count: int
    sterilized_count: int
    lesion_count: int
    collar_rate_pct: float
    sterilized_rate_pct: float
    lesion_rate_pct: float


class SectorCreateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: str = Field(..., min_length=2, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")
    name: str = Field(..., min_length=2, max_length=160)
    zone_type: Literal["urban", "rural", "periurban"] = "urban"
    locality: str | None = Field(default=None, max_length=160)
    geom: SectorGeometry
    route_buffer_m: float = Field(default=30.0, ge=0.0, le=500.0)
    gps_min_interval_s: int = Field(default=3, ge=1, le=300)
    gps_min_distance_m: float = Field(default=4.0, ge=0.0, le=500.0)
    require_manual_pin: bool = False
    max_sighting_distance_m: float = Field(default=100.0, gt=0.0, le=2000.0)
    can_repeat: bool = True
    create_package: bool = True


class SectorUpdateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str | None = Field(default=None, min_length=2, max_length=160)
    zone_type: Literal["urban", "rural", "periurban"] | None = None
    locality: str | None = Field(default=None, max_length=160)
    geom: SectorGeometry | None = None
    route_buffer_m: float | None = Field(default=None, ge=0.0, le=500.0)
    gps_min_interval_s: int | None = Field(default=None, ge=1, le=300)
    gps_min_distance_m: float | None = Field(default=None, ge=0.0, le=500.0)
    require_manual_pin: bool | None = None
    max_sighting_distance_m: float | None = Field(default=None, gt=0.0, le=2000.0)


class SectorAnalyticsOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    code: str
    name: str
    zone_type: Literal["urban", "rural", "periurban"]
    locality: str | None = None
    geom: dict[str, Any]
    area_km2: float
    route_buffer_m: float
    gps_min_interval_s: int
    gps_min_distance_m: float
    require_manual_pin: bool
    max_sighting_distance_m: float
    total_sessions: int
    total_km_surveyed: float
    total_dogs: int
    total_cats: int
    total_animals: int
    animals_per_km2: float
    animals_per_km: float
    collar_count: int
    sterilized_count: int
    lesion_count: int
    collar_rate_pct: float
    sterilized_rate_pct: float


class BrigadistaAnalyticsOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    device_id: UUID
    brigadista_name: str
    total_sessions: int
    total_km_surveyed: float
    total_animals: int
    total_dogs: int
    total_cats: int
    collar_rate_pct: float
    sterilized_rate_pct: float


class TokenCreateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    label: str | None = Field(default=None, max_length=120)
    max_uses: int = Field(default=1, ge=1, le=500)
    expires_in_days: int = Field(default=30, ge=1, le=365)
    token_code: str | None = Field(default=None, pattern=r"^[A-Za-z0-9]{6}$")


class TokenOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    token_code: str
    label: str | None = None
    max_uses: int
    used_count: int
    expires_at: AwareDatetime
    revoked_at: AwareDatetime | None = None
    created_by: str
    created_at: AwareDatetime
    deep_link: str
    qr_image_url: str
    is_active: bool


class DeviceOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    brigadista_name: str
    device_model: str
    os_name: str
    os_version: str
    app_version: str
    status: str
    registered_at: AwareDatetime
    last_sync_at: AwareDatetime | None = None


class AdminLoginRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    username: str = Field(..., min_length=1, max_length=80)
    password: str = Field(..., min_length=1, max_length=256)


class AdminLoginResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    access_token: str
    token_type: Literal["bearer"] = "bearer"
    expires_in: int
    username: str
    role: Literal["viewer", "coordinator", "superadmin"]


class AdminMeResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    username: str
    role: Literal["viewer", "coordinator", "superadmin"]
    auth_method: Literal["jwt", "api_key", "dev_bypass"]


class DashboardMapDataOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    overview: AdminOverviewOut
    sectors: list[SectorAnalyticsOut]
    brigadistas: list[BrigadistaAnalyticsOut]
    observations_geojson: dict[str, Any]
    tracks_geojson: dict[str, Any]
    sectors_geojson: dict[str, Any]


class InegiImportRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    scope: Literal["urban", "rural", "all"] = "all"
    only_populated: bool = False
    create_packages: bool = True
    update_existing: bool = False
    prefer_local_snapshot: bool = True


class SectorBulkConfigRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    zone_type: Literal["urban", "rural", "periurban"] | None = None
    locality: str | None = Field(default=None, max_length=160)
    route_buffer_m: float | None = Field(default=None, ge=0.0, le=500.0)
    gps_min_interval_s: int | None = Field(default=None, ge=1, le=300)
    gps_min_distance_m: float | None = Field(default=None, ge=0.0, le=500.0)
    require_manual_pin: bool | None = None
    max_sighting_distance_m: float | None = Field(default=None, gt=0.0, le=2000.0)


class SectorBulkConfigResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    updated_sectors: int
    updated_packages: int
    zone_type: str | None = None
    locality: str | None = None


class ActiveTemplateOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    slug: str
    version: int
    title: str
    schema_sha256: str
    is_active: bool
    question_count: int
    questions: list[dict[str, Any]]


class SectorBulkGeoJsonImportRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    feature_collection: dict[str, Any]
    default_zone_type: Literal["urban", "rural", "periurban"] = "urban"
    code_prefix: str = Field(default="COL", min_length=2, max_length=16, pattern=r"^[A-Za-z0-9_-]+$")
    route_buffer_m: float = Field(default=30.0, ge=0.0, le=500.0)
    create_packages: bool = True


class SectorBulkImportResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    source: str
    created_count: int
    skipped_count: int
    invalid_count: int
    created_codes: list[str]
    errors: list[str]


class ColoniaReferenceOut(BaseModel):
    model_config = ConfigDict(extra="forbid")

    cve_loc: str
    locality: str
    tipo: str
    name: str
