from __future__ import annotations

import math
from collections.abc import Sequence
from typing import Any

from geoalchemy2 import WKBElement
from geoalchemy2.shape import from_shape, to_shape
from shapely.geometry import LineString, Point, mapping

from app.schemas.sync import TrackPointSyncIn

EARTH_RADIUS_M = 6_371_008.8
TRACK_SIMPLIFY_TOLERANCE_DEG = 0.00003


def point_to_wkb(lon: float, lat: float) -> WKBElement:
    return from_shape(Point(lon, lat), srid=4326)


def wkb_to_geojson(geom_element: WKBElement | dict[str, Any]) -> dict[str, Any]:
    if isinstance(geom_element, dict):
        return geom_element
    shape = to_shape(geom_element)
    return dict(mapping(shape))


def _linestring_distance_m(coords: Sequence[tuple[float, ...]]) -> float:
    if len(coords) < 2:
        return 0.0
    total = 0.0
    for i in range(1, len(coords)):
        lon1, lat1 = coords[i - 1][0], coords[i - 1][1]
        lon2, lat2 = coords[i][0], coords[i][1]
        total += haversine_m(lat1, lon1, lat2, lon2)
    return total


def compute_simplified_track_km(
    geom_value: WKBElement | dict[str, Any] | None,
    fallback_distance_m: float = 0.0,
    tolerance_deg: float = TRACK_SIMPLIFY_TOLERANCE_DEG,
) -> float:
    """Equivalente topológico en Python de ST_Length(ST_SimplifyPreserveTopology(geom, 0.00003)) / 1000."""
    if geom_value is None:
        return round(float(fallback_distance_m or 0.0) / 1000.0, 6)

    shp = to_shape(geom_value) if not isinstance(geom_value, dict) else shapely_shape_from_dict(geom_value)
    if shp.is_empty:
        return 0.0
    simplified = shp.simplify(tolerance_deg, preserve_topology=True)
    if simplified.is_empty:
        return 0.0
    if simplified.geom_type == "LineString":
        return round(_linestring_distance_m(list(simplified.coords)) / 1000.0, 6)
    if simplified.geom_type == "MultiLineString":
        total_m = sum(_linestring_distance_m(list(part.coords)) for part in simplified.geoms)
        return round(total_m / 1000.0, 6)
    return 0.0


def shapely_shape_from_dict(geom_dict: dict[str, Any]) -> Any:
    from shapely.geometry import shape

    return shape(geom_dict)


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    phi1 = math.radians(lat1)
    phi2 = math.radians(lat2)
    d_phi = math.radians(lat2 - lat1)
    d_lambda = math.radians(lon2 - lon1)
    a = (
        math.sin(d_phi / 2.0) ** 2
        + math.cos(phi1) * math.cos(phi2) * (math.sin(d_lambda / 2.0) ** 2)
    )
    c = 2.0 * math.atan2(math.sqrt(a), math.sqrt(1.0 - a))
    return EARTH_RADIUS_M * c


def build_track_metrics(
    points: Sequence[TrackPointSyncIn],
) -> tuple[WKBElement | None, float, float]:
    """Ordena por seq_num, calcula distancia geodésica, ratio on-route y LineString SRID 4326."""
    if not points:
        return None, 0.0, 0.0

    ordered = sorted(points, key=lambda p: p.seq_num)
    total_distance_m = 0.0
    on_route_count = 0
    coords: list[tuple[float, float]] = []

    prev: TrackPointSyncIn | None = None
    for pt in ordered:
        if pt.on_route:
            on_route_count += 1
        if prev is not None and not pt.is_new_segment:
            total_distance_m += haversine_m(prev.lat, prev.lon, pt.lat, pt.lon)
        pair = (pt.lon, pt.lat)
        if not coords or coords[-1] != pair:
            coords.append(pair)
        prev = pt

    on_route_ratio = on_route_count / len(ordered)
    track_wkb = from_shape(LineString(coords), srid=4326) if len(coords) >= 2 else None
    return track_wkb, round(total_distance_m, 2), round(on_route_ratio, 4)
