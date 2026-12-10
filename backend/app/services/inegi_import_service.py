from __future__ import annotations

import json
import math
import re
import unicodedata
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any
from uuid import uuid4

import httpx
from geoalchemy2.shape import from_shape
from shapely.geometry import Point, mapping, shape as shapely_shape
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.v1.maps import get_static_maps_dir
from app.core.config import Settings
from app.core.exceptions import ApiException
from app.models.enums import PackageStatus, ZoneType
from app.models.sector import Sector, SurveyPackage
from app.schemas.admin import (
    InegiImportRequest,
    SectorBulkGeoJsonImportRequest,
    SectorBulkImportResponse,
)
from app.schemas.common import MAX_GEOMETRY_VERTICES, MAX_MULTIPOLYGON_PARTS, MAX_POLYGON_RINGS
from app.services.admin_service import _get_active_context, validate_geom_inside_service_area

INEGI_BASE_URL = "https://gaia.inegi.org.mx/wscatgeo/v2"
ALTAMIRA_ENT = "28"
ALTAMIRA_MUN = "003"
MAX_GEOJSON_FEATURES = 500
MAX_TOTAL_GEOJSON_VERTICES = 250_000


def _sanitize_code(raw: str, fallback: str) -> str:
    normalized = unicodedata.normalize("NFKD", raw).encode("ascii", "ignore").decode("ascii")
    normalized = re.sub(r"\s+", "-", normalized)
    normalized = re.sub(r"[^A-Za-z0-9_-]", "", normalized)
    normalized = re.sub(r"-{2,}", "-", normalized).strip("-_").upper()
    if len(normalized) < 2:
        normalized = fallback.upper()
    return normalized[:64]


def _parse_int(value: Any) -> int:
    try:
        return int(float(str(value).replace(",", "").strip()))
    except (TypeError, ValueError):
        return 0


def _to_json_coords(obj: Any) -> Any:
    if isinstance(obj, (tuple, list)):
        return [_to_json_coords(item) for item in obj]
    if isinstance(obj, (int, float)):
        return float(obj)
    return obj


def _validate_and_count_raw_coords(gtype: str, coords: Any) -> int:
    """Valida complejidad y rango de coordenadas antes de construir objetos GEOS/Shapely (anti Geo-DoS)."""
    def _check_pt(pt: Any) -> None:
        if not isinstance(pt, (list, tuple)) or len(pt) not in (2, 3):
            raise ValueError("Coordenada inválida: se requiere [lon, lat].")
        lon, lat = pt[0], pt[1]
        if not isinstance(lon, (int, float)) or isinstance(lon, bool) or not isinstance(lat, (int, float)) or isinstance(lat, bool):
            raise ValueError("Las coordenadas deben ser números finitos.")
        if not (math.isfinite(lon) and math.isfinite(lat)):
            raise ValueError("Las coordenadas no pueden ser NaN ni Infinito.")
        if not (-180.0 <= lon <= 180.0) or not (-90.0 <= lat <= 90.0):
            raise ValueError(f"Coordenada fuera de rango geográfico válido: [{lon}, {lat}].")

    def _check_ring(ring: Any, running_total: int) -> int:
        if not isinstance(ring, (list, tuple)) or len(ring) < 4:
            raise ValueError("Anillo de polígono inválido (< 4 vértices).")
        running_total += len(ring)
        if running_total > MAX_GEOMETRY_VERTICES:
            raise ValueError(f"La geometría excede el máximo de {MAX_GEOMETRY_VERTICES} vértices.")
        for pt in ring:
            _check_pt(pt)
        return running_total

    total = 0
    if gtype == "LineString":
        if not isinstance(coords, (list, tuple)) or len(coords) < 2:
            raise ValueError("LineString inválido (< 2 vértices).")
        if len(coords) > MAX_GEOMETRY_VERTICES:
            raise ValueError(f"LineString excede el máximo de {MAX_GEOMETRY_VERTICES} vértices.")
        for pt in coords:
            _check_pt(pt)
        return len(coords)

    if gtype == "Polygon":
        if not isinstance(coords, (list, tuple)) or not coords:
            raise ValueError("Polygon sin anillos.")
        if len(coords) > MAX_POLYGON_RINGS:
            raise ValueError(f"Polygon excede el máximo de {MAX_POLYGON_RINGS} anillos.")
        for ring in coords:
            total = _check_ring(ring, total)
        return total

    # MultiPolygon
    if not isinstance(coords, (list, tuple)) or not coords:
        raise ValueError("MultiPolygon vacío.")
    if len(coords) > MAX_MULTIPOLYGON_PARTS:
        raise ValueError(f"MultiPolygon excede el máximo de {MAX_MULTIPOLYGON_PARTS} partes.")
    for poly in coords:
        if not isinstance(poly, (list, tuple)) or not poly:
            raise ValueError("Parte vacía en MultiPolygon.")
        if len(poly) > MAX_POLYGON_RINGS:
            raise ValueError(f"Parte de MultiPolygon excede {MAX_POLYGON_RINGS} anillos.")
        for ring in poly:
            total = _check_ring(ring, total)
    return total


def _clean_and_normalize_geometry(raw_geom: dict[str, Any], simplify_tolerance: float = 0.0) -> dict[str, Any]:
    if not isinstance(raw_geom, dict):
        raise ValueError("Geometría faltante o con formato inválido.")
    gtype = raw_geom.get("type")
    if gtype not in ("Polygon", "MultiPolygon", "LineString"):
        raise ValueError(f"Tipo de geometría no soportado: {gtype}")
    coords = raw_geom.get("coordinates")
    if not coords:
        raise ValueError("La geometría no contiene coordenadas.")

    _validate_and_count_raw_coords(gtype, coords)

    shp = shapely_shape({"type": gtype, "coordinates": coords})
    if shp.is_empty:
        raise ValueError("La geometría está vacía.")
    if not shp.is_valid:
        shp = shp.buffer(0)
    if shp.is_empty or not shp.is_valid:
        raise ValueError("No se pudo reparar la topología de la geometría.")

    if simplify_tolerance > 0.0:
        shp = shp.simplify(simplify_tolerance, preserve_topology=True)
        if not shp.is_valid:
            shp = shp.buffer(0)

    if shp.geom_type == "MultiPolygon" and len(shp.geoms) == 1:
        shp = shp.geoms[0]

    if shp.is_empty or shp.geom_type not in ("Polygon", "MultiPolygon", "LineString"):
        raise ValueError(f"Geometría resultante no válida ({shp.geom_type}).")

    mapped = mapping(shp)
    return {
        "type": str(mapped["type"]),
        "coordinates": _to_json_coords(mapped["coordinates"]),
    }


async def _fetch_inegi_json(client: httpx.AsyncClient, path: str) -> dict[str, Any]:
    url = f"{INEGI_BASE_URL}/{path.lstrip('/')}"
    try:
        resp = await client.get(url)
    except httpx.HTTPError as exc:
        raise ApiException(
            status_code=502,
            code="INEGI_UPSTREAM_ERROR",
            message=f"No se pudo conectar con el servicio oficial INEGI ({url}): {exc}",
        ) from exc

    if resp.status_code != 200:
        raise ApiException(
            status_code=502,
            code="INEGI_UPSTREAM_ERROR",
            message=f"El servicio INEGI respondió HTTP {resp.status_code} para {path}.",
        )
    try:
        data = resp.json()
    except ValueError as exc:
        raise ApiException(
            status_code=502,
            code="INEGI_UPSTREAM_ERROR",
            message=f"Respuesta JSON inválida desde INEGI ({path}).",
        ) from exc
    if not isinstance(data, dict):
        raise ApiException(
            status_code=502,
            code="INEGI_UPSTREAM_ERROR",
            message=f"Formato inesperado recibido desde INEGI ({path}).",
        )
    return data


def get_altamira_snapshot_path() -> Path:
    return get_static_maps_dir() / "altamira_28003_sectors.geojson"


def load_altamira_colonia_reference() -> dict[str, Any]:
    path = get_static_maps_dir() / "altamira_ageb_colonias.json"
    if not path.is_file():
        return {"official_colonias": [], "ageb_lookup": {}}
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            return {
                "official_colonias": data.get("official_colonias") or [],
                "ageb_lookup": data.get("ageb_lookup") or {},
            }
    except (OSError, ValueError):
        pass
    return {"official_colonias": [], "ageb_lookup": {}}


async def _prepare_upsert_context(
    db: AsyncSession,
    update_existing: bool,
) -> tuple[Any, Any, Any, Any, dict[str, Sector], dict[Any, list[SurveyPackage]]]:
    campaign, group, template, bundle = await _get_active_context(db)
    existing_sectors = list((await db.execute(select(Sector))).scalars().all())
    existing_by_code: dict[str, Sector] = {
        s.code.upper(): s for s in existing_sectors if s.campaign_id == campaign.id
    }
    packages_all = (
        list((await db.execute(select(SurveyPackage))).scalars().all())
        if update_existing
        else []
    )
    pkg_by_sector_id: dict[Any, list[SurveyPackage]] = {}
    for pkg in packages_all:
        pkg_by_sector_id.setdefault(pkg.sector_id, []).append(pkg)
    return campaign, group, template, bundle, existing_by_code, pkg_by_sector_id


async def _import_from_local_snapshot(
    db: AsyncSession,
    settings: Settings,
    payload: InegiImportRequest,
    snapshot_path: Path,
) -> SectorBulkImportResponse:
    raw = json.loads(snapshot_path.read_text(encoding="utf-8"))
    features = list(raw.get("features") or [])

    campaign, group, template, bundle, existing_by_code, pkg_by_sector_id = await _prepare_upsert_context(
        db,
        payload.update_existing,
    )
    now = datetime.now(timezone.utc)
    created_codes: list[str] = []
    skipped_count = 0
    invalid_count = 0
    errors: list[str] = []

    for idx, feat in enumerate(features, start=1):
        props = feat.get("properties") or {}
        zone_str = str(props.get("zone_type") or "urban").lower()
        if payload.scope == "urban" and zone_str != "urban":
            continue
        if payload.scope == "rural" and zone_str != "rural":
            continue

        pob = _parse_int(props.get("pob_total"))
        if payload.only_populated and zone_str == "urban" and pob <= 0:
            skipped_count += 1
            continue

        code = _sanitize_code(str(props.get("code") or f"SEC-{idx:03d}"), f"SEC-{idx:03d}")
        if code in existing_by_code and not payload.update_existing:
            skipped_count += 1
            continue

        try:
            clean_geom = _clean_and_normalize_geometry(
                feat.get("geometry") or {},
                simplify_tolerance=0.0,
            )
            validate_geom_inside_service_area(clean_geom, settings)
        except (ApiException, ValueError) as exc:
            invalid_count += 1
            msg = exc.message if isinstance(exc, ApiException) else str(exc)
            if len(errors) < 20:
                errors.append(f"{code}: {msg}")
            continue

        zone_enum = ZoneType(zone_str) if zone_str in ("urban", "rural", "periurban") else ZoneType.URBAN
        is_rural = zone_enum == ZoneType.RURAL
        name = str(props.get("name") or f"Sector {code}").strip()[:160]
        locality = str(props.get("locality") or ("Zona Rural Altamira" if is_rural else "Altamira")).strip()[:160]
        route_buffer_m = float(props.get("route_buffer_m") if props.get("route_buffer_m") is not None else (45.0 if is_rural else 30.0))
        gps_min_interval_s = int(props.get("gps_min_interval_s") if props.get("gps_min_interval_s") is not None else (5 if is_rural else 3))
        gps_min_distance_m = float(props.get("gps_min_distance_m") if props.get("gps_min_distance_m") is not None else (8.0 if is_rural else 4.0))
        require_manual_pin = bool(props.get("require_manual_pin") if props.get("require_manual_pin") is not None else is_rural)
        max_sighting_distance_m = float(
            props.get("max_sighting_distance_m") if props.get("max_sighting_distance_m") is not None else (150.0 if is_rural else 100.0)
        )

        existing = existing_by_code.get(code)
        if existing is not None:
            existing.name = name
            existing.zone_type = zone_enum
            existing.locality = locality or None
            existing.geom = from_shape(shapely_shape(clean_geom), srid=4326)
            existing.route_buffer_m = route_buffer_m
            existing.gps_min_interval_s = gps_min_interval_s
            existing.gps_min_distance_m = gps_min_distance_m
            existing.require_manual_pin = require_manual_pin
            existing.max_sighting_distance_m = max_sighting_distance_m
            for pkg in pkg_by_sector_id.get(existing.id, []):
                pkg.name = existing.name
                pkg.package_version = int(pkg.package_version or 1) + 1
            created_codes.append(code)
            continue

        sector = Sector(
            id=uuid4(),
            campaign_id=campaign.id,
            code=code,
            name=name,
            zone_type=zone_enum,
            locality=locality or None,
            geom=from_shape(shapely_shape(clean_geom), srid=4326),
            route_buffer_m=route_buffer_m,
            gps_min_interval_s=gps_min_interval_s,
            gps_min_distance_m=gps_min_distance_m,
            require_manual_pin=require_manual_pin,
            max_sighting_distance_m=max_sighting_distance_m,
        )
        db.add(sector)
        if payload.create_packages:
            db.add(
                SurveyPackage(
                    id=uuid4(),
                    campaign_id=campaign.id,
                    group_id=group.id,
                    sector_id=sector.id,
                    template_id=template.id,
                    map_bundle_id=bundle.id if bundle is not None else None,
                    name=sector.name,
                    can_repeat=True,
                    status=PackageStatus.ACTIVE,
                    available_from=now - timedelta(minutes=5),
                    available_until=None,
                    package_version=1,
                )
            )
        existing_by_code[code] = sector
        created_codes.append(code)

    await db.commit()
    return SectorBulkImportResponse(
        source="inegi_local_snapshot",
        created_count=len(created_codes),
        skipped_count=skipped_count,
        invalid_count=invalid_count,
        created_codes=created_codes,
        errors=errors,
    )


async def import_inegi_altamira_sectors(
    db: AsyncSession,
    settings: Settings,
    payload: InegiImportRequest,
    http_client: httpx.AsyncClient | None = None,
    colonia_lookup: dict[str, dict[str, Any]] | None = None,
) -> SectorBulkImportResponse:
    """Importa automáticamente AGEBs urbanas y rurales de Altamira (28003) desde snapshot local o WSCATGEO v2."""
    snapshot_path = get_altamira_snapshot_path()
    if http_client is None and payload.prefer_local_snapshot and snapshot_path.is_file():
        return await _import_from_local_snapshot(
            db=db,
            settings=settings,
            payload=payload,
            snapshot_path=snapshot_path,
        )

    lookup = (
        colonia_lookup
        if colonia_lookup is not None
        else (load_altamira_colonia_reference().get("ageb_lookup") or {})
    )
    owns_client = http_client is None
    client = http_client or httpx.AsyncClient(timeout=30.0)
    try:
        locs_data = await _fetch_inegi_json(client, f"localidades/{ALTAMIRA_ENT}/{ALTAMIRA_MUN}")
        agebu_features: list[dict[str, Any]] = []
        agebr_features: list[dict[str, Any]] = []
        if payload.scope in ("urban", "all"):
            agebu_json = await _fetch_inegi_json(client, f"geo/agebu/{ALTAMIRA_ENT}/{ALTAMIRA_MUN}")
            agebu_features = list(agebu_json.get("features") or [])
        if payload.scope in ("rural", "all"):
            agebr_json = await _fetch_inegi_json(client, f"geo/agebr/{ALTAMIRA_ENT}/{ALTAMIRA_MUN}")
            agebr_features = list(agebr_json.get("features") or [])
    finally:
        if owns_client:
            await client.aclose()

    urban_loc_names: dict[str, str] = {}
    rural_loc_points: list[tuple[Point, str, int]] = []
    for loc in locs_data.get("datos") or []:
        cve_loc = str(loc.get("cve_loc") or "").strip().zfill(4)
        nomgeo = str(loc.get("nomgeo") or "").strip()
        ambito = str(loc.get("ambito") or "").upper()
        pob = _parse_int(loc.get("pob_total"))
        if ambito == "URBANO" and cve_loc and nomgeo:
            urban_loc_names[cve_loc] = nomgeo
        elif nomgeo:
            try:
                lon = float(loc.get("longitud"))
                lat = float(loc.get("latitud"))
            except (TypeError, ValueError):
                continue
            rural_loc_points.append((Point(lon, lat), nomgeo, pob))

    rural_loc_points.sort(key=lambda item: item[2], reverse=True)

    campaign, group, template, bundle = await _get_active_context(db)
    existing_sectors = list((await db.execute(select(Sector))).scalars().all())
    existing_by_code: dict[str, Sector] = {
        s.code.upper(): s for s in existing_sectors if s.campaign_id == campaign.id
    }
    packages_all = (
        list((await db.execute(select(SurveyPackage))).scalars().all())
        if payload.update_existing
        else []
    )
    pkg_by_sector_id: dict[Any, list[SurveyPackage]] = {}
    for pkg in packages_all:
        pkg_by_sector_id.setdefault(pkg.sector_id, []).append(pkg)

    now = datetime.now(timezone.utc)
    created_codes: list[str] = []
    skipped_count = 0
    invalid_count = 0
    errors: list[str] = []

    def _upsert_sector_and_package(
        *,
        code: str,
        name: str,
        zone_type: ZoneType,
        locality: str,
        clean_geom: dict[str, Any],
        route_buffer_m: float,
        gps_min_interval_s: int,
        gps_min_distance_m: float,
        require_manual_pin: bool,
        max_sighting_distance_m: float,
    ) -> None:
        existing = existing_by_code.get(code)
        if existing is not None:
            existing.name = name[:160]
            existing.zone_type = zone_type
            existing.locality = locality[:160] if locality else None
            existing.geom = from_shape(shapely_shape(clean_geom), srid=4326)
            existing.route_buffer_m = route_buffer_m
            existing.gps_min_interval_s = gps_min_interval_s
            existing.gps_min_distance_m = gps_min_distance_m
            existing.require_manual_pin = require_manual_pin
            existing.max_sighting_distance_m = max_sighting_distance_m
            for pkg in pkg_by_sector_id.get(existing.id, []):
                pkg.name = existing.name
                pkg.package_version = int(pkg.package_version or 1) + 1
            created_codes.append(code)
            return

        sector = Sector(
            id=uuid4(),
            campaign_id=campaign.id,
            code=code,
            name=name[:160],
            zone_type=zone_type,
            locality=locality[:160] if locality else None,
            geom=from_shape(shapely_shape(clean_geom), srid=4326),
            route_buffer_m=route_buffer_m,
            gps_min_interval_s=gps_min_interval_s,
            gps_min_distance_m=gps_min_distance_m,
            require_manual_pin=require_manual_pin,
            max_sighting_distance_m=max_sighting_distance_m,
        )
        db.add(sector)
        if payload.create_packages:
            db.add(
                SurveyPackage(
                    id=uuid4(),
                    campaign_id=campaign.id,
                    group_id=group.id,
                    sector_id=sector.id,
                    template_id=template.id,
                    map_bundle_id=bundle.id if bundle is not None else None,
                    name=sector.name,
                    can_repeat=True,
                    status=PackageStatus.ACTIVE,
                    available_from=now - timedelta(minutes=5),
                    available_until=None,
                    package_version=1,
                )
            )
        existing_by_code[code] = sector
        created_codes.append(code)

    for idx, feat in enumerate(agebu_features, start=1):
        props = feat.get("properties") or {}
        cve_loc = str(props.get("cve_loc") or "0001").strip().zfill(4)
        cve_ageb = str(props.get("cve_ageb") or "").strip()
        pob = _parse_int(props.get("pob_total"))
        if payload.only_populated and pob <= 0:
            skipped_count += 1
            continue

        code = _sanitize_code(f"AGEB-{cve_loc}-{cve_ageb}", f"AGEB-{idx:03d}")
        if code in existing_by_code and not payload.update_existing:
            skipped_count += 1
            continue

        try:
            clean_geom = _clean_and_normalize_geometry(
                feat.get("geometry") or {},
                simplify_tolerance=0.0,
            )
            validate_geom_inside_service_area(clean_geom, settings)
        except (ApiException, ValueError) as exc:
            invalid_count += 1
            msg = exc.message if isinstance(exc, ApiException) else str(exc)
            if len(errors) < 20:
                errors.append(f"{code}: {msg}")
            continue

        locality = urban_loc_names.get(cve_loc, "Altamira")
        ref = lookup.get(code) if isinstance(lookup, dict) else None
        if isinstance(ref, dict) and ref.get("colonia"):
            label = f"{ref['colonia']} · AGEB {cve_ageb}"
        elif isinstance(ref, dict) and ref.get("road"):
            label = f"{locality} ({ref['road']}) · AGEB {cve_ageb}"
        else:
            label = f"{locality} · AGEB {cve_ageb}"
        name = f"{label} ({pob:,} hab.)" if pob > 0 else label

        _upsert_sector_and_package(
            code=code,
            name=name,
            zone_type=ZoneType.URBAN,
            locality=locality,
            clean_geom=clean_geom,
            route_buffer_m=30.0,
            gps_min_interval_s=3,
            gps_min_distance_m=4.0,
            require_manual_pin=False,
            max_sighting_distance_m=100.0,
        )

    for idx, feat in enumerate(agebr_features, start=1):
        props = feat.get("properties") or {}
        cve_ageb = str(props.get("cve_ageb") or "").strip()
        code = _sanitize_code(f"RUR-AGEB-{cve_ageb}", f"RUR-{idx:03d}")
        if code in existing_by_code and not payload.update_existing:
            skipped_count += 1
            continue

        try:
            clean_geom = _clean_and_normalize_geometry(
                feat.get("geometry") or {},
                simplify_tolerance=0.0,
            )
            validate_geom_inside_service_area(clean_geom, settings)
        except (ApiException, ValueError) as exc:
            invalid_count += 1
            msg = exc.message if isinstance(exc, ApiException) else str(exc)
            if len(errors) < 20:
                errors.append(f"{code}: {msg}")
            continue

        shp = shapely_shape(clean_geom)
        top_names: list[str] = []
        seen_names: set[str] = set()
        for pt, loc_name, _pob in rural_loc_points:
            if shp.contains(pt) and loc_name not in seen_names:
                seen_names.add(loc_name)
                top_names.append(loc_name)
                if len(top_names) >= 3:
                    break

        locality = top_names[0] if top_names else "Zona Rural Altamira"
        name = (
            f"Rural AGEB {cve_ageb} · {', '.join(top_names)}"
            if top_names
            else f"Zona Rural Altamira · AGEB {cve_ageb}"
        )

        _upsert_sector_and_package(
            code=code,
            name=name,
            zone_type=ZoneType.RURAL,
            locality=locality,
            clean_geom=clean_geom,
            route_buffer_m=45.0,
            gps_min_interval_s=5,
            gps_min_distance_m=8.0,
            require_manual_pin=True,
            max_sighting_distance_m=150.0,
        )

    await db.commit()
    return SectorBulkImportResponse(
        source="inegi_wscatgeo",
        created_count=len(created_codes),
        skipped_count=skipped_count,
        invalid_count=invalid_count,
        created_codes=created_codes,
        errors=errors,
    )


def _pick_prop(props: dict[str, Any], keys: tuple[str, ...]) -> str | None:
    lower_map = {str(k).lower(): v for k, v in props.items()}
    for key in keys:
        val = lower_map.get(key.lower())
        if val is not None and str(val).strip():
            return str(val).strip()
    return None


def _resolve_zone_type(props: dict[str, Any], default_zone: str) -> ZoneType:
    raw = (_pick_prop(props, ("zone_type", "ambito", "zona", "tipo")) or default_zone).lower()
    if "peri" in raw:
        return ZoneType.PERIURBAN
    if "rur" in raw or "ejid" in raw:
        return ZoneType.RURAL
    if "urb" in raw:
        return ZoneType.URBAN
    return ZoneType(default_zone)


async def import_sectors_from_geojson(
    db: AsyncSession,
    settings: Settings,
    payload: SectorBulkGeoJsonImportRequest,
) -> SectorBulkImportResponse:
    """Importa múltiples sectores/colonias desde un GeoJSON FeatureCollection."""
    fc = payload.feature_collection
    if not isinstance(fc, dict) or fc.get("type") != "FeatureCollection":
        raise ApiException(
            status_code=422,
            code="INVALID_GEOJSON_COLLECTION",
            message="El archivo debe ser un GeoJSON FeatureCollection válido.",
        )
    features = fc.get("features")
    if not isinstance(features, list) or len(features) == 0:
        raise ApiException(
            status_code=422,
            code="INVALID_GEOJSON_COLLECTION",
            message="El FeatureCollection no contiene geometrías para importar.",
        )
    if len(features) > MAX_GEOJSON_FEATURES:
        raise ApiException(
            status_code=422,
            code="GEOJSON_TOO_LARGE",
            message=f"El máximo permitido por carga masiva es de {MAX_GEOJSON_FEATURES} sectores.",
        )

    campaign, group, template, bundle = await _get_active_context(db)
    existing_sectors = list((await db.execute(select(Sector))).scalars().all())
    existing_codes: set[str] = {
        s.code.upper() for s in existing_sectors if s.campaign_id == campaign.id
    }

    now = datetime.now(timezone.utc)
    prefix = _sanitize_code(payload.code_prefix, "COL")
    created_codes: list[str] = []
    skipped_count = 0
    invalid_count = 0
    errors: list[str] = []
    cumulative_vertices = 0

    for idx, feat in enumerate(features, start=1):
        if not isinstance(feat, dict):
            invalid_count += 1
            continue
        props = feat.get("properties") if isinstance(feat.get("properties"), dict) else {}

        raw_code = _pick_prop(props, ("code", "codigo", "cvegeo", "cve_ageb", "id"))
        raw_name = _pick_prop(
            props,
            ("nom_col", "colonia", "nombre", "nom_asen", "nomgeo", "name", "asentamiento"),
        )
        locality = _pick_prop(props, ("nom_loc", "localidad", "locality", "nom_mun")) or "Altamira"

        code = _sanitize_code(raw_code or f"{prefix}-{idx:03d}", f"{prefix}-{idx:03d}")
        if code in existing_codes:
            skipped_count += 1
            continue

        name = (raw_name or f"Colonia {code}").strip()[:160]
        if len(name) < 2:
            name = f"Sector {code}"[:160]
        zone_type = _resolve_zone_type(props, payload.default_zone_type)

        try:
            raw_geom = feat.get("geometry") or {}
            gtype = raw_geom.get("type") if isinstance(raw_geom, dict) else None
            if isinstance(gtype, str) and gtype in ("Polygon", "MultiPolygon", "LineString"):
                cumulative_vertices += _validate_and_count_raw_coords(gtype, raw_geom.get("coordinates"))
                if cumulative_vertices > MAX_TOTAL_GEOJSON_VERTICES:
                    raise ApiException(
                        status_code=422,
                        code="GEOJSON_TOO_LARGE",
                        message=f"La colección supera el máximo agregado de {MAX_TOTAL_GEOJSON_VERTICES} vértices.",
                    )
            clean_geom = _clean_and_normalize_geometry(raw_geom)
            validate_geom_inside_service_area(clean_geom, settings)
        except ApiException as exc:
            if exc.code == "GEOJSON_TOO_LARGE":
                raise
            invalid_count += 1
            if len(errors) < 20:
                errors.append(f"{code}: {exc.message}")
            continue
        except ValueError as exc:
            invalid_count += 1
            if len(errors) < 20:
                errors.append(f"{code}: {exc}")
            continue

        is_rural = zone_type == ZoneType.RURAL
        sector = Sector(
            id=uuid4(),
            campaign_id=campaign.id,
            code=code,
            name=name,
            zone_type=zone_type,
            locality=locality[:160] if locality else None,
            geom=from_shape(shapely_shape(clean_geom), srid=4326),
            route_buffer_m=payload.route_buffer_m,
            gps_min_interval_s=5 if is_rural else 3,
            gps_min_distance_m=8.0 if is_rural else 4.0,
            require_manual_pin=is_rural,
            max_sighting_distance_m=150.0 if is_rural else 100.0,
        )
        db.add(sector)
        if payload.create_packages:
            db.add(
                SurveyPackage(
                    id=uuid4(),
                    campaign_id=campaign.id,
                    group_id=group.id,
                    sector_id=sector.id,
                    template_id=template.id,
                    map_bundle_id=bundle.id if bundle is not None else None,
                    name=sector.name,
                    can_repeat=True,
                    status=PackageStatus.ACTIVE,
                    available_from=now - timedelta(minutes=5),
                    available_until=None,
                    package_version=1,
                )
            )

        existing_codes.add(code)
        created_codes.append(code)

    await db.commit()
    return SectorBulkImportResponse(
        source="geojson_upload",
        created_count=len(created_codes),
        skipped_count=skipped_count,
        invalid_count=invalid_count,
        created_codes=created_codes,
        errors=errors,
    )
