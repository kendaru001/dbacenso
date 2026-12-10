from __future__ import annotations

import io
import json
from typing import Any

import openpyxl
import qrcode
from openpyxl.styles import Alignment, Font, PatternFill

from app.schemas.admin import DashboardMapDataOut


def build_qr_png_bytes(deep_link: str) -> bytes:
    """Genera un código QR PNG nítido para vincular un dispositivo con censo://reg?token=..."""
    qr = qrcode.QRCode(
        version=None,
        error_correction=qrcode.constants.ERROR_CORRECT_M,
        box_size=10,
        border=3,
    )
    qr.add_data(deep_link)
    qr.make(fit=True)
    img = qr.make_image(fill_color="#6D1A2E", back_color="white")
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def build_observations_geojson_bytes(dashboard: DashboardMapDataOut) -> bytes:
    """Serializa el FeatureCollection filtrado de avistamientos para apertura directa en QGIS."""
    payload = {
        "type": "FeatureCollection",
        "name": "dbacenso_altamira_avistamientos",
        "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:OGC:1.3:CRS84"}},
        "metadata": {
            "campaign": dashboard.overview.campaign_name,
            "municipality": dashboard.overview.municipality,
            "total_animals": dashboard.overview.total_animals,
            "animals_per_km2": dashboard.overview.animals_per_km2,
        },
        "features": dashboard.observations_geojson.get("features", []),
    }
    return json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8")


def build_sectors_catalog_geojson_bytes(dashboard: DashboardMapDataOut) -> bytes:
    """Serializa los polígonos de colonias/sectores con parámetros GPS e indicadores para QGIS."""
    features: list[dict[str, Any]] = []
    urban_count = 0
    rural_count = 0
    periurban_count = 0
    for sec in dashboard.sectors:
        if sec.zone_type == "urban":
            urban_count += 1
        elif sec.zone_type == "rural":
            rural_count += 1
        elif sec.zone_type == "periurban":
            periurban_count += 1
        features.append(
            {
                "type": "Feature",
                "geometry": sec.geom,
                "properties": {
                    "sector_id": str(sec.id),
                    "code": sec.code,
                    "name": sec.name,
                    "zone_type": sec.zone_type,
                    "locality": sec.locality,
                    "area_km2": sec.area_km2,
                    "route_buffer_m": sec.route_buffer_m,
                    "gps_min_interval_s": sec.gps_min_interval_s,
                    "gps_min_distance_m": sec.gps_min_distance_m,
                    "require_manual_pin": sec.require_manual_pin,
                    "max_sighting_distance_m": sec.max_sighting_distance_m,
                    "total_sessions": sec.total_sessions,
                    "total_animals": sec.total_animals,
                    "animals_per_km2": sec.animals_per_km2,
                },
            }
        )

    payload = {
        "type": "FeatureCollection",
        "name": "dbacenso_altamira_sectores",
        "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:OGC:1.3:CRS84"}},
        "metadata": {
            "campaign": dashboard.overview.campaign_name,
            "municipality": dashboard.overview.municipality,
            "total_sectors": len(features),
            "urban_sectors": urban_count,
            "rural_sectors": rural_count,
            "periurban_sectors": periurban_count,
            "total_area_km2": dashboard.overview.total_area_km2,
        },
        "features": features,
    }
    return json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8")


def _auto_fit_columns(ws: openpyxl.worksheet.worksheet.Worksheet) -> None:
    for col_cells in ws.columns:
        max_len = 0
        col_letter = col_cells[0].column_letter
        for cell in col_cells:
            val = "" if cell.value is None else str(cell.value)
            if len(val) > max_len:
                max_len = len(val)
        ws.column_dimensions[col_letter].width = min(max(max_len + 4, 12), 48)


def _sanitize_excel_cell(value: Any) -> Any:
    """Neutraliza CSV/Excel Formula Injection prefijando comilla simple ante operadores o control chars."""
    if isinstance(value, str) and value:
        first_ord = ord(value[0])
        stripped = value.lstrip(" \t\r\n\x0b\x0c\xa0")
        if first_ord < 0x20 or stripped.startswith(("=", "+", "-", "@", "|", "%")):
            return f"'{value}"
    return value


def _style_header_row(ws: openpyxl.worksheet.worksheet.Worksheet, row_idx: int = 1) -> None:
    fill = PatternFill(start_color="6D1A2E", end_color="6D1A2E", fill_type="solid")
    font = Font(color="FFFFFF", bold=True)
    for cell in ws[row_idx]:
        cell.fill = fill
        cell.font = font
        cell.alignment = Alignment(horizontal="center", vertical="center")


def build_excel_report_bytes(dashboard: DashboardMapDataOut) -> bytes:
    """Construye libro Excel (.xlsx) institucional con indicadores, desglose y detalle."""
    wb = openpyxl.Workbook()

    # Hoja 1: Resumen Indicadores
    ws_summary = wb.active
    ws_summary.title = "Resumen Indicadores"
    ws_summary.append(["Indicador", "Valor"])
    _style_header_row(ws_summary, 1)

    ov = dashboard.overview
    summary_rows: list[tuple[str, Any]] = [
        ("Campaña", ov.campaign_name),
        ("Municipio", ov.municipality),
        ("Colonias / Sectores evaluados", ov.total_sectors),
        ("Brigadistas activos", ov.active_devices),
        ("Recorridos completados", ov.total_sessions),
        ("Registros de avistamiento", ov.total_observations),
        ("Total individuos censados", ov.total_animals),
        ("Perros en vía pública", ov.total_dogs),
        ("Gatos en vía pública", ov.total_cats),
        ("Distancia total recorrida (km)", ov.total_km_surveyed),
        ("Superficie censada (km²)", ov.total_area_km2),
        ("Densidad territorial (animales / km²)", ov.animals_per_km2),
        ("Densidad por transecto (animales / km)", ov.animals_per_km),
        ("Individuos con collar", ov.collar_count),
        ("Tasa con collar (%)", ov.collar_rate_pct),
        ("Individuos esterilizados / TNR", ov.sterilized_count),
        ("Tasa esterilizados / TNR (%)", ov.sterilized_rate_pct),
        ("Individuos con lesión visible", ov.lesion_count),
        ("Tasa con lesión (%)", ov.lesion_rate_pct),
    ]
    for label, val in summary_rows:
        ws_summary.append([_sanitize_excel_cell(label), _sanitize_excel_cell(val)])
    _auto_fit_columns(ws_summary)

    # Hoja 2: Por Colonia y Brigadista
    ws_breakdown = wb.create_sheet("Por Colonia y Brigadista")
    ws_breakdown.append(
        [
            "Código Sector",
            "Colonia / Ruta",
            "Zona",
            "Localidad",
            "Área (km²)",
            "Sesiones",
            "Km recorridos",
            "Perros",
            "Gatos",
            "Total Animales",
            "Animales / km²",
            "Animales / km",
            "Con Collar (%)",
            "Esterilizados / TNR (%)",
        ]
    )
    _style_header_row(ws_breakdown, 1)

    for sec in dashboard.sectors:
        ws_breakdown.append(
            [
                _sanitize_excel_cell(sec.code),
                _sanitize_excel_cell(sec.name),
                _sanitize_excel_cell(sec.zone_type),
                _sanitize_excel_cell(sec.locality or ""),
                sec.area_km2,
                sec.total_sessions,
                sec.total_km_surveyed,
                sec.total_dogs,
                sec.total_cats,
                sec.total_animals,
                sec.animals_per_km2,
                sec.animals_per_km,
                sec.collar_rate_pct,
                sec.sterilized_rate_pct,
            ]
        )

    ws_breakdown.append([""])
    brig_header_row = ws_breakdown.max_row + 1
    ws_breakdown.append(
        [
            "Brigadista",
            "ID Dispositivo",
            "Recorridos",
            "Km recorridos",
            "Perros",
            "Gatos",
            "Total Animales",
            "Con Collar (%)",
            "Esterilizados / TNR (%)",
        ]
    )
    _style_header_row(ws_breakdown, brig_header_row)

    for br in dashboard.brigadistas:
        ws_breakdown.append(
            [
                _sanitize_excel_cell(br.brigadista_name),
                str(br.device_id),
                br.total_sessions,
                br.total_km_surveyed,
                br.total_dogs,
                br.total_cats,
                br.total_animals,
                br.collar_rate_pct,
                br.sterilized_rate_pct,
            ]
        )
    _auto_fit_columns(ws_breakdown)

    # Hoja 3: Avistamientos Detalle
    ws_obs = wb.create_sheet("Avistamientos")
    ws_obs.append(
        [
            "obs_id",
            "fecha_registro",
            "sector_codigo",
            "colonia_sector",
            "zona",
            "brigadista",
            "especie",
            "etapa",
            "sexo_repro",
            "condicion_corporal",
            "collar",
            "esterilizado_tnr",
            "lesion",
            "cantidad",
            "latitud",
            "longitud",
            "notas",
        ]
    )
    _style_header_row(ws_obs, 1)

    for feat in dashboard.observations_geojson.get("features", []):
        props = feat.get("properties", {})
        coords = feat.get("geometry", {}).get("coordinates", [None, None])
        lon = coords[0] if len(coords) >= 2 else None
        lat = coords[1] if len(coords) >= 2 else None
        ws_obs.append(
            [
                _sanitize_excel_cell(props.get("obs_id", "")),
                _sanitize_excel_cell(props.get("recorded_at", "")),
                _sanitize_excel_cell(props.get("sector_code", "")),
                _sanitize_excel_cell(props.get("sector_name", "")),
                _sanitize_excel_cell(props.get("zone_type", "")),
                _sanitize_excel_cell(props.get("brigadista_name", "")),
                _sanitize_excel_cell(props.get("species", "")),
                _sanitize_excel_cell(props.get("age_group", "") or ""),
                _sanitize_excel_cell(props.get("sex_repro", "") or ""),
                _sanitize_excel_cell(props.get("body_condition", "") or ""),
                "Sí" if props.get("has_collar") else "No",
                "Sí" if props.get("sterilized") else "No",
                "Sí" if props.get("has_lesion") else "No",
                props.get("animal_count", 1),
                lat,
                lon,
                _sanitize_excel_cell(props.get("notes", "") or ""),
            ]
        )
    _auto_fit_columns(ws_obs)

    out = io.BytesIO()
    wb.save(out)
    return out.getvalue()
