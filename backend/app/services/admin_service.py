from __future__ import annotations

import math
import secrets
from datetime import datetime, timedelta, timezone
from typing import Any
from uuid import UUID, uuid4

from geoalchemy2 import Geography, WKBElement
from geoalchemy2.shape import from_shape, to_shape
from shapely.geometry import shape as shapely_shape
from sqlalchemy import case, cast, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import Settings
from app.core.exceptions import ApiException
from app.models.auth import Device, InvitationToken
from app.models.campaign import Campaign, FieldGroup
from app.models.enums import DeviceStatus, PackageStatus, SessionStatus, ZoneType
from app.models.sector import MapBundle, Sector, SurveyPackage
from app.models.survey_data import Observation, SurveySession
from app.models.survey_template import SurveyTemplate
from app.schemas.admin import (
    ActiveTemplateOut,
    AdminOverviewOut,
    BrigadistaAnalyticsOut,
    DashboardMapDataOut,
    DeviceOut,
    SectorAnalyticsOut,
    SectorBulkConfigRequest,
    SectorBulkConfigResponse,
    SectorCreateRequest,
    SectorUpdateRequest,
    TokenCreateRequest,
    TokenOut,
)
from app.services.geo_utils import (
    TRACK_SIMPLIFY_TOLERANCE_DEG,
    compute_simplified_track_km,
    wkb_to_geojson,
)

METERS_PER_DEG_LAT = 111_320.0
ALTAMIRA_COS_LAT = math.cos(math.radians(22.5))
TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"


def build_smoothed_track_km_expr(tolerance_deg: float = TRACK_SIMPLIFY_TOLERANCE_DEG) -> Any:
    """Expresión PostGIS para longitud en km eliminando micro-rebotes (~3 m):
    ST_Length(ST_SimplifyPreserveTopology(track_geom, 0.00003)::geography) / 1000.0.
    """
    return (
        func.ST_Length(
            cast(
                func.ST_SimplifyPreserveTopology(SurveySession.track_geom, tolerance_deg),
                Geography(geometry_type="GEOMETRY", srid=4326),
            )
        )
        / 1000.0
    )


async def _compute_smoothed_session_distances_m(
    db: AsyncSession,
    sessions: list[SurveySession],
) -> dict[UUID, float]:
    """Calcula metros recorridos suavizados topológicamente (PostGIS en prod, Shapely en dev/test)."""
    if not sessions:
        return {}

    if isinstance(db, AsyncSession):
        session_ids = [s.session_id for s in sessions]
        smoothed_km_col = case(
            (SurveySession.track_geom.is_not(None), build_smoothed_track_km_expr()),
            else_=SurveySession.track_distance_m / 1000.0,
        ).label("smoothed_km")
        dist_stmt = select(SurveySession.session_id, smoothed_km_col).where(
            SurveySession.session_id.in_(session_ids)
        )
        rows = (await db.execute(dist_stmt)).all()
        if rows:
            return {
                sid: max(float(km_val or 0.0) * 1000.0, 0.0)
                for sid, km_val in rows
            }

    return {
        sess.session_id: max(
            compute_simplified_track_km(
                sess.track_geom,
                fallback_distance_m=float(sess.track_distance_m or 0.0),
            )
            * 1000.0,
            0.0,
        )
        for sess in sessions
    }


def _field(obj: Any, name: str, default: Any = None) -> Any:
    if isinstance(obj, dict):
        return obj.get(name, default)
    return getattr(obj, name, default)


def _geom_to_geojson(geom_value: WKBElement | dict[str, Any] | None) -> dict[str, Any] | None:
    if geom_value is None:
        return None
    return wkb_to_geojson(geom_value)


def compute_geometry_area_km2(geom_value: WKBElement | dict[str, Any]) -> float:
    """Calcula el área geodésica aproximada en km² centrada en Altamira (lat ~22.5°)."""
    shp = shapely_shape(geom_value) if isinstance(geom_value, dict) else to_shape(geom_value)
    if shp.is_empty or shp.geom_type not in ("Polygon", "MultiPolygon"):
        return 0.0

    minx, miny, maxx, maxy = shp.bounds
    ref_lat = (miny + maxy) / 2.0
    meters_per_deg_lon = METERS_PER_DEG_LAT * max(math.cos(math.radians(ref_lat)), 0.01)

    def _ring_area_m2(coords: Any) -> float:
        pts = [((lon - minx) * meters_per_deg_lon, (lat - miny) * METERS_PER_DEG_LAT) for lon, lat, *_ in coords]
        if len(pts) < 3:
            return 0.0
        acc = 0.0
        for i in range(len(pts) - 1):
            x1, y1 = pts[i]
            x2, y2 = pts[i + 1]
            acc += x1 * y2 - x2 * y1
        return abs(acc) / 2.0

    def _poly_area_m2(poly: Any) -> float:
        outer = _ring_area_m2(poly.exterior.coords)
        holes = sum(_ring_area_m2(interior.coords) for interior in poly.interiors)
        return max(outer - holes, 0.0)

    if shp.geom_type == "Polygon":
        total_m2 = _poly_area_m2(shp)
    else:
        total_m2 = sum(_poly_area_m2(poly) for poly in shp.geoms)
    return round(total_m2 / 1_000_000.0, 4)


def validate_geom_inside_service_area(geom_dict: dict[str, Any], settings: Settings) -> None:
    """Valida topología no degenerada y que el polígono/ruta esté dentro de Altamira."""
    shp = shapely_shape(geom_dict)
    if shp.is_empty or not shp.is_valid:
        raise ApiException(
            status_code=422,
            code="INVALID_SECTOR_GEOMETRY",
            message="La geometría del sector no es válida topológicamente.",
        )
    if shp.geom_type in ("Polygon", "MultiPolygon") and shp.area <= 0.0:
        raise ApiException(
            status_code=422,
            code="INVALID_SECTOR_GEOMETRY",
            message="El polígono del sector debe tener un área positiva no degenerada.",
        )

    minx, miny, maxx, maxy = shp.bounds
    if (
        miny < settings.service_area_min_lat
        or maxy > settings.service_area_max_lat
        or minx < settings.service_area_min_lon
        or maxx > settings.service_area_max_lon
    ):
        raise ApiException(
            status_code=422,
            code="OUTSIDE_SERVICE_AREA",
            message=(
                f"El sector debe estar dentro de {settings.service_area_name} "
                f"(lat {settings.service_area_min_lat}..{settings.service_area_max_lat}, "
                f"lon {settings.service_area_min_lon}..{settings.service_area_max_lon})."
            ),
        )


def _extract_indicators(answers: dict[str, Any]) -> tuple[str, bool, bool, bool]:
    species = str(answers.get("species") or "unknown").lower()
    raw_ind = answers.get("indicators") or []
    ind_set = {str(x).lower() for x in raw_ind} if isinstance(raw_ind, list) else set()
    has_collar = "collar" in ind_set or str(answers.get("has_collar", "")).lower() in ("yes", "true", "si")
    sterilized = (
        "ear_tip" in ind_set
        or "sterilized" in ind_set
        or str(answers.get("sterilized", "")).lower() in ("yes", "true", "si")
    )
    has_lesion = (
        "skin_lesion" in ind_set
        or "lesion" in ind_set
        or str(answers.get("lesion", "")).lower() in ("yes", "true", "si")
    )
    return species, has_collar, sterilized, has_lesion


def _parse_iso_dt(value: datetime | str) -> datetime:
    if isinstance(value, datetime):
        return value if value.tzinfo else value.replace(tzinfo=timezone.utc)
    dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)


async def _get_active_context(db: AsyncSession) -> tuple[Campaign, FieldGroup, SurveyTemplate, MapBundle | None]:
    campaigns = list((await db.execute(select(Campaign))).scalars().all())
    campaign = next((c for c in campaigns if c.is_active), campaigns[0] if campaigns else None)
    if campaign is None:
        raise ApiException(status_code=404, code="CAMPAIGN_NOT_FOUND", message="No hay campaña activa configurada.")

    groups = list((await db.execute(select(FieldGroup))).scalars().all())
    group = next((g for g in groups if g.campaign_id == campaign.id), groups[0] if groups else None)
    if group is None:
        raise ApiException(status_code=404, code="GROUP_NOT_FOUND", message="No hay brigada configurada.")

    templates = list((await db.execute(select(SurveyTemplate))).scalars().all())
    template = next(
        (t for t in templates if t.campaign_id == campaign.id and getattr(t, "is_active", True)),
        templates[0] if templates else None,
    )
    if template is None:
        raise ApiException(status_code=404, code="TEMPLATE_NOT_FOUND", message="No hay plantilla de encuesta activa.")

    bundles = list((await db.execute(select(MapBundle))).scalars().all())
    bundle = next((b for b in bundles if b.campaign_id == campaign.id), bundles[0] if bundles else None)
    return campaign, group, template, bundle


async def get_dashboard_map_data(
    db: AsyncSession,
    settings: Settings,
    species: str | None = None,
    zone_type: str | None = None,
    sector_id: UUID | None = None,
    date_from: datetime | None = None,
    date_to: datetime | None = None,
    indicator: str | None = None,
) -> DashboardMapDataOut:
    """Compila KPIs globales, métricas por colonia/brigadista y capas GeoJSON filtradas."""
    campaigns = list((await db.execute(select(Campaign))).scalars().all())
    campaign = next((c for c in campaigns if c.is_active), campaigns[0] if campaigns else None)
    campaign_name = campaign.name if campaign else "Censo DBA Altamira"
    municipality = campaign.municipality if campaign else settings.service_area_name

    sectors_all = list((await db.execute(select(Sector))).scalars().all())
    devices_all = list((await db.execute(select(Device))).scalars().all())

    sess_stmt = select(SurveySession).where(SurveySession.status != SessionStatus.REJECTED)
    if sector_id is not None:
        sess_stmt = sess_stmt.where(SurveySession.sector_id == sector_id)
    if date_from is not None:
        sess_stmt = sess_stmt.where(SurveySession.started_at >= date_from)
    if date_to is not None:
        sess_stmt = sess_stmt.where(SurveySession.started_at <= date_to)
    sessions_all = list((await db.execute(sess_stmt)).scalars().all())

    obs_stmt = select(Observation).where(Observation.is_deleted.is_(False))
    if species and species != "all":
        obs_stmt = obs_stmt.where(Observation.species_code == species)
    if date_from is not None:
        obs_stmt = obs_stmt.where(Observation.recorded_at >= date_from)
    if date_to is not None:
        obs_stmt = obs_stmt.where(Observation.recorded_at <= date_to)
    observations_all = list((await db.execute(obs_stmt)).scalars().all())

    sector_by_id: dict[UUID, Sector] = {s.id: s for s in sectors_all}
    device_by_id: dict[UUID, Device] = {d.id: d for d in devices_all}

    # Filtrar sectores según zone_type / sector_id
    filtered_sectors = [
        s
        for s in sectors_all
        if (sector_id is None or s.id == sector_id)
        and (zone_type is None or s.zone_type.value == zone_type)
    ]
    allowed_sector_ids = {s.id for s in filtered_sectors}

    # Filtrar sesiones válidas (no rechazadas) en sectores y fechas
    filtered_sessions: list[SurveySession] = []
    for sess in sessions_all:
        if sess.status == SessionStatus.REJECTED:
            continue
        if sess.sector_id not in allowed_sector_ids:
            continue
        started = _parse_iso_dt(sess.started_at)
        if date_from is not None and started < date_from:
            continue
        if date_to is not None and started > date_to:
            continue
        filtered_sessions.append(sess)

    session_by_id: dict[UUID, SurveySession] = {s.session_id: s for s in filtered_sessions}
    smoothed_distances_m = await _compute_smoothed_session_distances_m(db, filtered_sessions)

    # Filtrar observaciones
    filtered_obs_features: list[dict[str, Any]] = []
    sector_stats: dict[UUID, dict[str, Any]] = {
        s.id: {
            "sessions": 0,
            "distance_m": 0.0,
            "dogs": 0,
            "cats": 0,
            "animals": 0,
            "collar": 0,
            "sterilized": 0,
            "lesion": 0,
        }
        for s in filtered_sectors
    }
    brigadista_stats: dict[UUID, dict[str, Any]] = {}

    for sess in filtered_sessions:
        sess_distance_m = smoothed_distances_m.get(sess.session_id, float(sess.track_distance_m or 0.0))
        st = sector_stats.get(sess.sector_id)
        if st is not None:
            st["sessions"] += 1
            st["distance_m"] += sess_distance_m

        dev = device_by_id.get(sess.device_id)
        b_name = dev.brigadista_name if dev else f"Dispositivo {str(sess.device_id)[:6]}"
        b_stat = brigadista_stats.setdefault(
            sess.device_id,
            {
                "device_id": sess.device_id,
                "brigadista_name": b_name,
                "sessions": 0,
                "distance_m": 0.0,
                "animals": 0,
                "dogs": 0,
                "cats": 0,
                "collar": 0,
                "sterilized": 0,
            },
        )
        b_stat["sessions"] += 1
        b_stat["distance_m"] += sess_distance_m

    total_obs_records = 0
    total_animals = 0
    total_dogs = 0
    total_cats = 0
    total_collar = 0
    total_sterilized = 0
    total_lesion = 0

    for obs in observations_all:
        if bool(_field(obs, "is_deleted", False)):
            continue
        sid = _field(obs, "session_id")
        sess = session_by_id.get(sid)
        if sess is None:
            continue

        rec_at = _parse_iso_dt(_field(obs, "recorded_at"))
        if date_from is not None and rec_at < date_from:
            continue
        if date_to is not None and rec_at > date_to:
            continue

        answers = _field(obs, "answers") or {}
        sp, has_collar, sterilized, has_lesion = _extract_indicators(answers)
        if species and species != "all" and sp != species:
            continue
        if indicator == "collar" and not has_collar:
            continue
        if indicator == "sterilized" and not sterilized:
            continue
        if indicator == "lesion" and not has_lesion:
            continue

        count = int(_field(obs, "animal_count", 1) or 1)
        geom_json = _geom_to_geojson(_field(obs, "geom"))
        if geom_json is None:
            continue

        sec = sector_by_id.get(sess.sector_id)
        dev = device_by_id.get(sess.device_id)
        total_obs_records += 1
        total_animals += count
        if sp == "dog":
            total_dogs += count
        elif sp == "cat":
            total_cats += count
        if has_collar:
            total_collar += count
        if sterilized:
            total_sterilized += count
        if has_lesion:
            total_lesion += count

        s_stat = sector_stats.get(sess.sector_id)
        if s_stat is not None:
            s_stat["animals"] += count
            if sp == "dog":
                s_stat["dogs"] += count
            elif sp == "cat":
                s_stat["cats"] += count
            if has_collar:
                s_stat["collar"] += count
            if sterilized:
                s_stat["sterilized"] += count
            if has_lesion:
                s_stat["lesion"] += count

        b_stat = brigadista_stats.get(sess.device_id)
        if b_stat is not None:
            b_stat["animals"] += count
            if sp == "dog":
                b_stat["dogs"] += count
            elif sp == "cat":
                b_stat["cats"] += count
            if has_collar:
                b_stat["collar"] += count
            if sterilized:
                b_stat["sterilized"] += count

        filtered_obs_features.append(
            {
                "type": "Feature",
                "geometry": geom_json,
                "properties": {
                    "obs_id": str(_field(obs, "obs_id")),
                    "session_id": str(sid),
                    "sector_id": str(sess.sector_id),
                    "sector_code": sec.code if sec else "",
                    "sector_name": sec.name if sec else "",
                    "zone_type": sec.zone_type.value if sec else "urban",
                    "brigadista_name": dev.brigadista_name if dev else "",
                    "species": sp,
                    "age_group": answers.get("age_group"),
                    "sex_repro": answers.get("sex_repro"),
                    "body_condition": answers.get("body_condition"),
                    "indicators": answers.get("indicators", []),
                    "has_collar": has_collar,
                    "sterilized": sterilized,
                    "has_lesion": has_lesion,
                    "animal_count": count,
                    "notes": _field(obs, "notes"),
                    "recorded_at": rec_at.isoformat(),
                },
            }
        )

    sector_outputs: list[SectorAnalyticsOut] = []
    sector_features: list[dict[str, Any]] = []
    total_area_km2 = 0.0

    for sec in sorted(filtered_sectors, key=lambda x: x.code):
        geom_json = wkb_to_geojson(sec.geom)
        area_km2 = compute_geometry_area_km2(geom_json)
        total_area_km2 += area_km2
        st = sector_stats[sec.id]
        km_surveyed = round(st["distance_m"] / 1000.0, 3)
        animals = st["animals"]
        per_km2 = round(animals / area_km2, 2) if area_km2 > 0 else 0.0
        per_km = round(animals / km_surveyed, 2) if km_surveyed > 0 else 0.0
        collar_pct = round((st["collar"] / animals) * 100.0, 1) if animals > 0 else 0.0
        sterilized_pct = round((st["sterilized"] / animals) * 100.0, 1) if animals > 0 else 0.0

        sector_outputs.append(
            SectorAnalyticsOut(
                id=sec.id,
                code=sec.code,
                name=sec.name,
                zone_type=sec.zone_type.value,
                locality=sec.locality,
                geom=geom_json,
                area_km2=area_km2,
                route_buffer_m=sec.route_buffer_m,
                gps_min_interval_s=sec.gps_min_interval_s,
                gps_min_distance_m=sec.gps_min_distance_m,
                require_manual_pin=sec.require_manual_pin,
                max_sighting_distance_m=sec.max_sighting_distance_m,
                total_sessions=st["sessions"],
                total_km_surveyed=km_surveyed,
                total_dogs=st["dogs"],
                total_cats=st["cats"],
                total_animals=animals,
                animals_per_km2=per_km2,
                animals_per_km=per_km,
                collar_count=st["collar"],
                sterilized_count=st["sterilized"],
                lesion_count=st["lesion"],
                collar_rate_pct=collar_pct,
                sterilized_rate_pct=sterilized_pct,
            )
        )
        sector_features.append(
            {
                "type": "Feature",
                "geometry": geom_json,
                "properties": {
                    "id": str(sec.id),
                    "code": sec.code,
                    "name": sec.name,
                    "zone_type": sec.zone_type.value,
                    "locality": sec.locality,
                    "area_km2": area_km2,
                    "total_animals": animals,
                    "animals_per_km2": per_km2,
                },
            }
        )

    track_features: list[dict[str, Any]] = []
    total_distance_m = 0.0
    for sess in filtered_sessions:
        sess_distance_m = smoothed_distances_m.get(sess.session_id, float(sess.track_distance_m or 0.0))
        total_distance_m += sess_distance_m
        track_json = _geom_to_geojson(sess.track_geom)
        if track_json is None:
            continue
        sec = sector_by_id.get(sess.sector_id)
        dev = device_by_id.get(sess.device_id)
        track_features.append(
            {
                "type": "Feature",
                "geometry": track_json,
                "properties": {
                    "session_id": str(sess.session_id),
                    "sector_id": str(sess.sector_id),
                    "sector_name": sec.name if sec else "",
                    "brigadista_name": dev.brigadista_name if dev else "",
                    "travel_mode": sess.travel_mode.value if hasattr(sess.travel_mode, "value") else str(sess.travel_mode),
                    "track_distance_m": round(sess_distance_m, 1),
                    "on_route_ratio": round(float(sess.on_route_ratio or 0.0), 3),
                    "started_at": _parse_iso_dt(sess.started_at).isoformat(),
                },
            }
        )

    brigadista_outputs: list[BrigadistaAnalyticsOut] = []
    for b in sorted(brigadista_stats.values(), key=lambda x: x["brigadista_name"].lower()):
        animals = b["animals"]
        brigadista_outputs.append(
            BrigadistaAnalyticsOut(
                device_id=b["device_id"],
                brigadista_name=b["brigadista_name"],
                total_sessions=b["sessions"],
                total_km_surveyed=round(b["distance_m"] / 1000.0, 3),
                total_animals=animals,
                total_dogs=b["dogs"],
                total_cats=b["cats"],
                collar_rate_pct=round((b["collar"] / animals) * 100.0, 1) if animals > 0 else 0.0,
                sterilized_rate_pct=round((b["sterilized"] / animals) * 100.0, 1) if animals > 0 else 0.0,
            )
        )

    total_km_surveyed = round(total_distance_m / 1000.0, 3)
    total_area_km2 = round(total_area_km2, 4)
    active_devices = sum(1 for d in devices_all if d.status == DeviceStatus.ACTIVE)

    overview = AdminOverviewOut(
        campaign_name=campaign_name,
        municipality=municipality,
        total_sectors=len(sector_outputs),
        active_devices=active_devices,
        total_sessions=len(filtered_sessions),
        total_observations=total_obs_records,
        total_animals=total_animals,
        total_dogs=total_dogs,
        total_cats=total_cats,
        total_km_surveyed=total_km_surveyed,
        total_area_km2=total_area_km2,
        animals_per_km2=round(total_animals / total_area_km2, 2) if total_area_km2 > 0 else 0.0,
        animals_per_km=round(total_animals / total_km_surveyed, 2) if total_km_surveyed > 0 else 0.0,
        collar_count=total_collar,
        sterilized_count=total_sterilized,
        lesion_count=total_lesion,
        collar_rate_pct=round((total_collar / total_animals) * 100.0, 1) if total_animals > 0 else 0.0,
        sterilized_rate_pct=round((total_sterilized / total_animals) * 100.0, 1) if total_animals > 0 else 0.0,
        lesion_rate_pct=round((total_lesion / total_animals) * 100.0, 1) if total_animals > 0 else 0.0,
    )

    return DashboardMapDataOut(
        overview=overview,
        sectors=sector_outputs,
        brigadistas=brigadista_outputs,
        observations_geojson={"type": "FeatureCollection", "features": filtered_obs_features},
        tracks_geojson={"type": "FeatureCollection", "features": track_features},
        sectors_geojson={"type": "FeatureCollection", "features": sector_features},
    )


async def create_sector_with_package(
    db: AsyncSession,
    payload: SectorCreateRequest,
    settings: Settings,
) -> SectorAnalyticsOut:
    """Crea una nueva colonia o ruta en Altamira y genera su paquete territorial para campo."""
    geom_dict = payload.geom.model_dump(mode="json")
    validate_geom_inside_service_area(geom_dict, settings)

    campaign, group, template, bundle = await _get_active_context(db)
    existing = list((await db.execute(select(Sector))).scalars().all())
    normalized_code = payload.code.strip().upper()
    if any(s.campaign_id == campaign.id and s.code.upper() == normalized_code for s in existing):
        raise ApiException(
            status_code=409,
            code="SECTOR_CODE_EXISTS",
            message=f"Ya existe un sector con código '{normalized_code}' en esta campaña.",
        )

    now = datetime.now(timezone.utc)
    sector = Sector(
        id=uuid4(),
        campaign_id=campaign.id,
        code=normalized_code,
        name=payload.name.strip(),
        zone_type=ZoneType(payload.zone_type),
        locality=payload.locality.strip() if payload.locality else None,
        geom=from_shape(shapely_shape(geom_dict), srid=4326),
        route_buffer_m=payload.route_buffer_m,
        gps_min_interval_s=payload.gps_min_interval_s,
        gps_min_distance_m=payload.gps_min_distance_m,
        require_manual_pin=payload.require_manual_pin,
        max_sighting_distance_m=payload.max_sighting_distance_m,
    )
    db.add(sector)

    if payload.create_package:
        pkg = SurveyPackage(
            id=uuid4(),
            campaign_id=campaign.id,
            group_id=group.id,
            sector_id=sector.id,
            template_id=template.id,
            map_bundle_id=bundle.id if bundle is not None else None,
            name=sector.name,
            can_repeat=payload.can_repeat,
            status=PackageStatus.ACTIVE,
            available_from=now - timedelta(minutes=5),
            available_until=None,
            package_version=1,
        )
        db.add(pkg)

    await db.commit()

    area_km2 = compute_geometry_area_km2(geom_dict)
    return SectorAnalyticsOut(
        id=sector.id,
        code=sector.code,
        name=sector.name,
        zone_type=sector.zone_type.value,
        locality=sector.locality,
        geom=geom_dict,
        area_km2=area_km2,
        route_buffer_m=sector.route_buffer_m,
        gps_min_interval_s=sector.gps_min_interval_s,
        gps_min_distance_m=sector.gps_min_distance_m,
        require_manual_pin=sector.require_manual_pin,
        max_sighting_distance_m=sector.max_sighting_distance_m,
        total_sessions=0,
        total_km_surveyed=0.0,
        total_dogs=0,
        total_cats=0,
        total_animals=0,
        animals_per_km2=0.0,
        animals_per_km=0.0,
        collar_count=0,
        sterilized_count=0,
        lesion_count=0,
        collar_rate_pct=0.0,
        sterilized_rate_pct=0.0,
    )


async def update_sector(
    db: AsyncSession,
    sector_id: UUID,
    payload: SectorUpdateRequest,
    settings: Settings,
) -> SectorAnalyticsOut:
    """Actualiza parámetros operativos o metadatos de un sector existente."""
    sectors = list((await db.execute(select(Sector))).scalars().all())
    sector = next((s for s in sectors if s.id == sector_id), None)
    if sector is None:
        raise ApiException(status_code=404, code="SECTOR_NOT_FOUND", message="Sector no encontrado.")

    if payload.name is not None:
        sector.name = payload.name.strip()
    if payload.zone_type is not None:
        sector.zone_type = ZoneType(payload.zone_type)
    if payload.locality is not None:
        sector.locality = payload.locality.strip() or None
    if payload.geom is not None:
        geom_dict = payload.geom.model_dump(mode="json")
        validate_geom_inside_service_area(geom_dict, settings)
        sector.geom = from_shape(shapely_shape(geom_dict), srid=4326)
    if payload.route_buffer_m is not None:
        sector.route_buffer_m = payload.route_buffer_m
    if payload.gps_min_interval_s is not None:
        sector.gps_min_interval_s = payload.gps_min_interval_s
    if payload.gps_min_distance_m is not None:
        sector.gps_min_distance_m = payload.gps_min_distance_m
    if payload.require_manual_pin is not None:
        sector.require_manual_pin = payload.require_manual_pin
    if payload.max_sighting_distance_m is not None:
        sector.max_sighting_distance_m = payload.max_sighting_distance_m

    packages = list((await db.execute(select(SurveyPackage))).scalars().all())
    for pkg in packages:
        if pkg.sector_id == sector.id:
            pkg.name = sector.name
            pkg.package_version = int(pkg.package_version or 1) + 1

    await db.commit()
    dashboard = await get_dashboard_map_data(db, settings, sector_id=sector_id)
    return dashboard.sectors[0]


async def bulk_update_sector_config(
    db: AsyncSession,
    payload: SectorBulkConfigRequest,
) -> SectorBulkConfigResponse:
    """Actualiza parámetros GPS/operativos por zona o localidad y versiona paquetes."""
    if (
        payload.route_buffer_m is None
        and payload.gps_min_interval_s is None
        and payload.gps_min_distance_m is None
        and payload.require_manual_pin is None
        and payload.max_sighting_distance_m is None
    ):
        raise ApiException(
            status_code=422,
            code="EMPTY_BULK_UPDATE",
            message="Debes especificar al menos un parámetro GPS/operativo para actualizar.",
        )

    campaign, _group, _template, _bundle = await _get_active_context(db)
    sectors = list((await db.execute(select(Sector))).scalars().all())
    locality_needle = payload.locality.strip().lower() if payload.locality and payload.locality.strip() else None

    updated_sector_ids: set[UUID] = set()
    for sector in sectors:
        if sector.campaign_id != campaign.id:
            continue
        zone_val = sector.zone_type.value if hasattr(sector.zone_type, "value") else str(sector.zone_type)
        if payload.zone_type is not None and zone_val != payload.zone_type:
            continue
        if locality_needle is not None and locality_needle not in (sector.locality or "").lower():
            continue

        if payload.route_buffer_m is not None:
            sector.route_buffer_m = payload.route_buffer_m
        if payload.gps_min_interval_s is not None:
            sector.gps_min_interval_s = payload.gps_min_interval_s
        if payload.gps_min_distance_m is not None:
            sector.gps_min_distance_m = payload.gps_min_distance_m
        if payload.require_manual_pin is not None:
            sector.require_manual_pin = payload.require_manual_pin
        if payload.max_sighting_distance_m is not None:
            sector.max_sighting_distance_m = payload.max_sighting_distance_m
        updated_sector_ids.add(sector.id)

    updated_packages = 0
    if updated_sector_ids:
        packages = list((await db.execute(select(SurveyPackage))).scalars().all())
        for pkg in packages:
            if pkg.sector_id in updated_sector_ids:
                pkg.package_version = int(pkg.package_version or 1) + 1
                updated_packages += 1
        await db.commit()

    return SectorBulkConfigResponse(
        updated_sectors=len(updated_sector_ids),
        updated_packages=updated_packages,
        zone_type=payload.zone_type,
        locality=payload.locality.strip() if payload.locality and payload.locality.strip() else None,
    )


async def get_active_survey_template(db: AsyncSession) -> ActiveTemplateOut:
    """Devuelve la plantilla activa congelada para el censo DBA."""
    _campaign, _group, template, _bundle = await _get_active_context(db)
    raw_schema = template.schema_json if isinstance(template.schema_json, dict) else {}
    questions = list(raw_schema.get("questions") or [])
    return ActiveTemplateOut(
        id=template.id,
        slug=template.slug,
        version=int(template.version or 1),
        title=template.title,
        schema_sha256=template.schema_sha256,
        is_active=bool(template.is_active),
        question_count=len(questions),
        questions=questions,
    )


async def delete_sector(db: AsyncSession, sector_id: UUID, force: bool = False) -> None:
    """Elimina un sector (y opcionalmente sus recorridos/avistamientos si force=True)."""
    sectors = list((await db.execute(select(Sector))).scalars().all())
    sector = next((s for s in sectors if s.id == sector_id), None)
    if sector is None:
        raise ApiException(status_code=404, code="SECTOR_NOT_FOUND", message="Sector no encontrado.")

    sessions = list((await db.execute(select(SurveySession))).scalars().all())
    sector_sessions = [s for s in sessions if s.sector_id == sector_id]
    if sector_sessions and not force:
        raise ApiException(
            status_code=409,
            code="SECTOR_HAS_SESSIONS",
            message="No se puede eliminar un sector que ya tiene recorridos registrados.",
        )

    for sess in sector_sessions:
        await db.delete(sess)

    packages = list((await db.execute(select(SurveyPackage))).scalars().all())
    for pkg in packages:
        if pkg.sector_id == sector_id:
            await db.delete(pkg)
    await db.delete(sector)
    await db.commit()


def _to_token_out(tok: InvitationToken, now: datetime) -> TokenOut:
    is_active = tok.revoked_at is None and _parse_iso_dt(tok.expires_at) > now and tok.used_count < tok.max_uses
    return TokenOut(
        id=tok.id,
        token_code=tok.token_code,
        label=tok.label,
        max_uses=tok.max_uses,
        used_count=tok.used_count,
        expires_at=_parse_iso_dt(tok.expires_at),
        revoked_at=_parse_iso_dt(tok.revoked_at) if tok.revoked_at else None,
        created_by=tok.created_by,
        created_at=_parse_iso_dt(tok.created_at),
        deep_link=f"censo://reg?token={tok.token_code}",
        qr_image_url=f"/api/v1/admin/tokens/{tok.token_code}/qr",
        is_active=is_active,
    )


async def list_tokens(db: AsyncSession) -> list[TokenOut]:
    now = datetime.now(timezone.utc)
    tokens = list((await db.execute(select(InvitationToken))).scalars().all())
    return [
        _to_token_out(tok, now)
        for tok in sorted(tokens, key=lambda t: _parse_iso_dt(t.created_at), reverse=True)
    ]


async def create_invitation_token(db: AsyncSession, payload: TokenCreateRequest) -> TokenOut:
    campaign, group, _tpl, _bundle = await _get_active_context(db)
    existing_codes = {t.token_code for t in (await db.execute(select(InvitationToken))).scalars().all()}

    if payload.token_code:
        code = payload.token_code.upper()
        if code in existing_codes:
            raise ApiException(status_code=409, code="TOKEN_EXISTS", message=f"El token {code} ya existe.")
    else:
        code = ""
        for _ in range(25):
            candidate = "".join(secrets.choice(TOKEN_ALPHABET) for _ in range(6))
            if candidate not in existing_codes:
                code = candidate
                break
        if not code:
            raise ApiException(status_code=500, code="TOKEN_GENERATION_FAILED", message="No se pudo generar código único.")

    now = datetime.now(timezone.utc)
    token = InvitationToken(
        id=uuid4(),
        campaign_id=campaign.id,
        group_id=group.id,
        token_code=code,
        label=payload.label.strip() if payload.label else f"Brigadista {code}",
        max_uses=payload.max_uses,
        used_count=0,
        expires_at=now + timedelta(days=payload.expires_in_days),
        revoked_at=None,
        created_by="coordinator_web",
        created_at=now,
    )
    db.add(token)
    await db.commit()
    return _to_token_out(token, now)


async def revoke_invitation_token(db: AsyncSession, token_code: str) -> TokenOut:
    normalized = token_code.strip().upper()
    tokens = list((await db.execute(select(InvitationToken))).scalars().all())
    tok = next((t for t in tokens if t.token_code == normalized), None)
    if tok is None:
        raise ApiException(status_code=404, code="TOKEN_NOT_FOUND", message="Token de invitación no encontrado.")
    now = datetime.now(timezone.utc)
    tok.revoked_at = now
    await db.commit()
    return _to_token_out(tok, now)


async def list_devices(db: AsyncSession) -> list[DeviceOut]:
    devices = list((await db.execute(select(Device))).scalars().all())
    return [
        DeviceOut(
            id=d.id,
            brigadista_name=d.brigadista_name,
            device_model=d.device_model,
            os_name=d.os_name,
            os_version=d.os_version,
            app_version=d.app_version,
            status=d.status.value if hasattr(d.status, "value") else str(d.status),
            registered_at=_parse_iso_dt(d.registered_at),
            last_sync_at=_parse_iso_dt(d.last_sync_at) if d.last_sync_at else None,
        )
        for d in sorted(devices, key=lambda item: _parse_iso_dt(item.registered_at), reverse=True)
    ]
