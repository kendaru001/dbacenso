from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx
from shapely.geometry import Point, shape as shapely_shape

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.api.v1.maps import get_static_maps_dir  # noqa: E402
from app.core.config import get_settings  # noqa: E402
from app.core.exceptions import ApiException  # noqa: E402
from app.services.admin_service import (  # noqa: E402
    compute_geometry_area_km2,
    validate_geom_inside_service_area,
)
from app.services.inegi_import_service import (  # noqa: E402
    ALTAMIRA_ENT,
    ALTAMIRA_MUN,
    _clean_and_normalize_geometry,
    _fetch_inegi_json,
    _parse_int,
    _sanitize_code,
    load_altamira_colonia_reference,
)


def _sha256_optional_file(path: Path) -> str | None:
    if not path.is_file():
        return None
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


async def export_altamira_catalog(output_path: Path) -> dict[str, Any]:
    """Descarga y congela el catálogo oficial de AGEBs de Altamira (28003) en GeoJSON."""
    settings = get_settings()
    ref_data = load_altamira_colonia_reference()
    lookup: dict[str, dict[str, Any]] = ref_data.get("ageb_lookup") or {}

    async with httpx.AsyncClient(timeout=45.0) as client:
        locs_data = await _fetch_inegi_json(client, f"localidades/{ALTAMIRA_ENT}/{ALTAMIRA_MUN}")
        agebu_json = await _fetch_inegi_json(client, f"geo/agebu/{ALTAMIRA_ENT}/{ALTAMIRA_MUN}")
        agebr_json = await _fetch_inegi_json(client, f"geo/agebr/{ALTAMIRA_ENT}/{ALTAMIRA_MUN}")

    agebu_features = list(agebu_json.get("features") or [])
    agebr_features = list(agebr_json.get("features") or [])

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

    features: list[dict[str, Any]] = []
    invalid_errors: list[str] = []
    urban_count = 0
    rural_count = 0
    total_area_km2 = 0.0

    for idx, feat in enumerate(agebu_features, start=1):
        props = feat.get("properties") or {}
        cve_loc = str(props.get("cve_loc") or "0001").strip().zfill(4)
        cve_ageb = str(props.get("cve_ageb") or "").strip()
        pob = _parse_int(props.get("pob_total"))
        code = _sanitize_code(f"AGEB-{cve_loc}-{cve_ageb}", f"AGEB-{idx:03d}")

        try:
            clean_geom = _clean_and_normalize_geometry(
                feat.get("geometry") or {},
                simplify_tolerance=0.0,
            )
            validate_geom_inside_service_area(clean_geom, settings)
        except (ApiException, ValueError) as exc:
            msg = exc.message if isinstance(exc, ApiException) else str(exc)
            invalid_errors.append(f"{code}: {msg}")
            continue

        locality = urban_loc_names.get(cve_loc, "Altamira")
        ref = lookup.get(code) if isinstance(lookup, dict) else None
        if isinstance(ref, dict) and ref.get("colonia"):
            label = f"{ref['colonia']} · AGEB {cve_ageb}"
        elif isinstance(ref, dict) and ref.get("road"):
            label = f"{locality} ({ref['road']}) · AGEB {cve_ageb}"
        else:
            label = f"{locality} · AGEB {cve_ageb}"
        name = (f"{label} ({pob:,} hab.)" if pob > 0 else label)[:160]
        area_km2 = compute_geometry_area_km2(clean_geom)
        total_area_km2 += area_km2
        urban_count += 1

        features.append(
            {
                "type": "Feature",
                "geometry": clean_geom,
                "properties": {
                    "code": code,
                    "name": name,
                    "zone_type": "urban",
                    "locality": locality[:160],
                    "cve_loc": cve_loc,
                    "cve_ageb": cve_ageb,
                    "pob_total": pob,
                    "route_buffer_m": 30.0,
                    "gps_min_interval_s": 3,
                    "gps_min_distance_m": 4.0,
                    "require_manual_pin": False,
                    "max_sighting_distance_m": 100.0,
                    "area_km2": area_km2,
                },
            }
        )

    for idx, feat in enumerate(agebr_features, start=1):
        props = feat.get("properties") or {}
        cve_ageb = str(props.get("cve_ageb") or "").strip()
        pob = _parse_int(props.get("pob_total"))
        code = _sanitize_code(f"RUR-AGEB-{cve_ageb}", f"RUR-{idx:03d}")

        try:
            clean_geom = _clean_and_normalize_geometry(
                feat.get("geometry") or {},
                simplify_tolerance=0.0,
            )
            validate_geom_inside_service_area(clean_geom, settings)
        except (ApiException, ValueError) as exc:
            msg = exc.message if isinstance(exc, ApiException) else str(exc)
            invalid_errors.append(f"{code}: {msg}")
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

        locality = (top_names[0] if top_names else "Zona Rural Altamira")[:160]
        name = (
            f"Rural AGEB {cve_ageb} · {', '.join(top_names)}"
            if top_names
            else f"Zona Rural Altamira · AGEB {cve_ageb}"
        )[:160]
        area_km2 = compute_geometry_area_km2(clean_geom)
        total_area_km2 += area_km2
        rural_count += 1

        features.append(
            {
                "type": "Feature",
                "geometry": clean_geom,
                "properties": {
                    "code": code,
                    "name": name,
                    "zone_type": "rural",
                    "locality": locality,
                    "cve_ageb": cve_ageb,
                    "pob_total": pob,
                    "route_buffer_m": 45.0,
                    "gps_min_interval_s": 5,
                    "gps_min_distance_m": 8.0,
                    "require_manual_pin": True,
                    "max_sighting_distance_m": 150.0,
                    "area_km2": area_km2,
                },
            }
        )

    colonias_ref_path = get_static_maps_dir() / "altamira_ageb_colonias.json"
    collection = {
        "type": "FeatureCollection",
        "name": "altamira_28003_sectors",
        "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:OGC:1.3:CRS84"}},
        "metadata": {
            "generated_at": datetime.now(timezone.utc).isoformat(),
            "municipality": "Altamira, Tamaulipas",
            "cvegeo": f"{ALTAMIRA_ENT}{ALTAMIRA_MUN}",
            "source": "INEGI WSCATGEO v2 + altamira_ageb_colonias.json",
            "urban_count": urban_count,
            "rural_count": rural_count,
            "total_count": len(features),
            "total_area_km2": round(total_area_km2, 4),
            "sha256_colonias_ref": _sha256_optional_file(colonias_ref_path),
        },
        "features": features,
    }

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(json.dumps(collection, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")

    return {
        "output_path": str(output_path),
        "urban_count": urban_count,
        "rural_count": rural_count,
        "total_count": len(features),
        "total_area_km2": round(total_area_km2, 4),
        "invalid_count": len(invalid_errors),
        "invalid_errors": invalid_errors,
    }


def main() -> None:
    default_out = get_static_maps_dir() / "altamira_28003_sectors.geojson"
    parser = argparse.ArgumentParser(
        description="Genera el snapshot GeoJSON oficial de sectores de Altamira (INEGI 28003)."
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=default_out,
        help=f"Ruta de salida del GeoJSON (default: {default_out})",
    )
    args = parser.parse_args()
    summary = asyncio.run(export_altamira_catalog(args.output))
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
