from __future__ import annotations

import math
from typing import Annotated, Literal, Union
from pydantic import BaseModel, ConfigDict, Field, field_validator

MAX_GEOMETRY_VERTICES = 15_000
MAX_POLYGON_RINGS = 64
MAX_MULTIPOLYGON_PARTS = 64


def _validate_lon_lat(coord: list[float]) -> list[float]:
    if len(coord) not in (2, 3):
        raise ValueError("Coordinate must have [lon, lat] or [lon, lat, alt].")
    lon, lat = coord[0], coord[1]
    if not (math.isfinite(lon) and math.isfinite(lat)):
        raise ValueError("Coordinates must be finite numbers.")
    if len(coord) == 3 and not math.isfinite(coord[2]):
        raise ValueError("Altitude coordinate must be finite.")
    if not (-180.0 <= lon <= 180.0):
        raise ValueError(f"Longitude out of range [-180, 180]: {lon}")
    if not (-90.0 <= lat <= 90.0):
        raise ValueError(f"Latitude out of range [-90, 90]: {lat}")
    return coord


class GeoJSONPoint(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["Point"] = "Point"
    coordinates: list[float] = Field(..., min_length=2, max_length=3)

    @field_validator("coordinates")
    @classmethod
    def check_coordinates(cls, v: list[float]) -> list[float]:
        return _validate_lon_lat(v)


class GeoJSONLineString(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["LineString"] = "LineString"
    coordinates: list[list[float]] = Field(..., min_length=2)

    @field_validator("coordinates")
    @classmethod
    def check_coordinates(cls, v: list[list[float]]) -> list[list[float]]:
        if len(v) > MAX_GEOMETRY_VERTICES:
            raise ValueError(f"LineString exceeds maximum of {MAX_GEOMETRY_VERTICES} vertices.")
        return [_validate_lon_lat(pt) for pt in v]


class GeoJSONPolygon(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["Polygon"] = "Polygon"
    coordinates: list[list[list[float]]] = Field(..., min_length=1)

    @field_validator("coordinates")
    @classmethod
    def check_rings(cls, v: list[list[list[float]]]) -> list[list[list[float]]]:
        if len(v) > MAX_POLYGON_RINGS:
            raise ValueError(f"Polygon exceeds maximum of {MAX_POLYGON_RINGS} rings.")
        total_vertices = 0
        for ring in v:
            if len(ring) < 4:
                raise ValueError("Polygon linear ring must have at least 4 coordinates.")
            total_vertices += len(ring)
            if total_vertices > MAX_GEOMETRY_VERTICES:
                raise ValueError(f"Polygon exceeds maximum of {MAX_GEOMETRY_VERTICES} total vertices.")
            for pt in ring:
                _validate_lon_lat(pt)
            if ring[0][:2] != ring[-1][:2]:
                raise ValueError("Polygon linear ring must be closed (first == last).")
        return v


class GeoJSONMultiPolygon(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["MultiPolygon"] = "MultiPolygon"
    coordinates: list[list[list[list[float]]]] = Field(..., min_length=1)

    @field_validator("coordinates")
    @classmethod
    def check_polygons(cls, v: list[list[list[list[float]]]]) -> list[list[list[list[float]]]]:
        if len(v) > MAX_MULTIPOLYGON_PARTS:
            raise ValueError(f"MultiPolygon exceeds maximum of {MAX_MULTIPOLYGON_PARTS} parts.")
        total_vertices = 0
        for poly in v:
            if len(poly) > MAX_POLYGON_RINGS:
                raise ValueError(f"MultiPolygon part exceeds maximum of {MAX_POLYGON_RINGS} rings.")
            for ring in poly:
                if len(ring) < 4:
                    raise ValueError("Linear ring must have at least 4 coordinates.")
                total_vertices += len(ring)
                if total_vertices > MAX_GEOMETRY_VERTICES:
                    raise ValueError(f"MultiPolygon exceeds maximum of {MAX_GEOMETRY_VERTICES} total vertices.")
                for pt in ring:
                    _validate_lon_lat(pt)
                if ring[0][:2] != ring[-1][:2]:
                    raise ValueError("Linear ring must be closed.")
        return v


SectorGeometry = Annotated[
    Union[GeoJSONPolygon, GeoJSONMultiPolygon, GeoJSONLineString],
    Field(discriminator="type"),
]


class ApiErrorResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: str = Field(..., examples=["DEVICE_REVOKED", "INVALID_INVITATION_TOKEN"])
    message: str
    details: dict[str, object] | None = None
