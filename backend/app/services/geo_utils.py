from __future__ import annotations

import math
from collections.abc import Sequence
from typing import Any

from geoalchemy2 import WKBElement
from geoalchemy2.shape import from_shape, to_shape
from shapely.geometry import LineString, Point, mapping

from app.schemas.sync import TrackPointSyncIn

EARTH_RADIUS_M = 6_371_008.8


def point_to_wkb(lon: float, lat: float) -> WKBElement:
    return from_shape(Point(lon, lat), srid=4326)


def wkb_to_geojson(geom_element: WKBElement | dict[str, Any]) -> dict[str, Any]:
    if isinstance(geom_element, dict):
        return geom_element
    shape = to_shape(geom_element)
    return dict(mapping(shape))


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
