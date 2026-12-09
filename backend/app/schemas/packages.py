from __future__ import annotations

from typing import Literal
from uuid import UUID
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field

from app.schemas.common import GeoJSONPolygon, SectorGeometry


class QuestionOptionSchema(BaseModel):
    model_config = ConfigDict(extra="forbid")

    value: str = Field(..., min_length=1, max_length=64, pattern=r"^[a-z0-9_]+$")
    label: str = Field(..., min_length=1, max_length=120)
    icon_key: str = Field(..., min_length=1, max_length=64, examples=["ic_dog_adult"])
    color_hex: str | None = Field(default=None, pattern=r"^#[0-9A-Fa-f]{6}$")
    visible_if: str | None = Field(
        default=None,
        description="Expresión AST Kotlin: soporta ==, !=, in, &&, || (ej. \"species == 'dog'\").",
    )


class SurveyQuestionSchema(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(..., min_length=1, max_length=64, pattern=r"^[a-z0-9_]+$")
    order: int = Field(..., ge=1)
    title: str = Field(..., min_length=1, max_length=160)
    type: Literal["single_choice", "multi_choice", "counter", "text"]
    auto_advance: bool = Field(
        default=True,
        description="Si true y type == single_choice, un toque selecciona y avanza sin botón Siguiente.",
    )
    visible_if: str | None = Field(default=None, examples=["species in ['dog', 'cat']"])
    required_if: str | None = Field(default="true", examples=["species == 'dog' && age_group == 'adult'"])
    min_value: int | None = Field(default=None, ge=0)
    max_value: int | None = Field(default=None, ge=1)
    options: list[QuestionOptionSchema] = Field(default_factory=list)


class SurveyTemplatePayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    slug: str
    version: int = Field(..., ge=1)
    title: str
    schema_sha256: str = Field(..., min_length=64, max_length=64)
    questions: list[SurveyQuestionSchema] = Field(..., min_length=1)


class MapBundlePayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    name: str
    format: Literal["pmtiles", "mbtiles"]
    file_url: str
    file_size_bytes: int = Field(..., ge=1)
    sha256: str = Field(..., min_length=64, max_length=64)
    min_zoom: int = Field(..., ge=0, le=22)
    max_zoom: int = Field(..., ge=0, le=22)
    version: int = Field(..., ge=1)
    bounds: GeoJSONPolygon


class SectorPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    code: str
    name: str
    zone_type: Literal["urban", "rural", "periurban"] = "urban"
    locality: str | None = Field(default=None, max_length=160)
    geom: SectorGeometry
    route_buffer_m: float = Field(..., ge=0.0)
    gps_min_interval_s: int = Field(default=3, ge=1, le=300)
    gps_min_distance_m: float = Field(default=4.0, ge=0.0, le=500.0)
    require_manual_pin: bool = False
    max_sighting_distance_m: float = Field(default=100.0, gt=0.0)


class SurveyPackageItem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    name: str
    package_version: int = Field(..., ge=1)
    can_repeat: bool
    available_from: AwareDatetime
    available_until: AwareDatetime | None = None
    template_id: UUID
    map_bundle_id: UUID | None = None
    sector: SectorPayload


class PackagesDownloadResponse(BaseModel):
    """Respuesta de reconciliación de paquetes, plantillas y mapas offline."""

    model_config = ConfigDict(extra="forbid")

    server_time: AwareDatetime
    min_supported_app_version: str
    campaign_name: str
    group_name: str
    packages: list[SurveyPackageItem]
    revoked_package_ids: list[UUID] = Field(
        default_factory=list,
        description="IDs de paquetes que el móvil debe marcar como revocados si no tienen sesión activa.",
    )
    templates: list[SurveyTemplatePayload]
    map_bundles: list[MapBundlePayload]
