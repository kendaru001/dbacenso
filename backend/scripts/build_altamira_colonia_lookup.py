from __future__ import annotations

import difflib
import json
import re
import sys
import time
import unicodedata
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx
from shapely.geometry import LineString, Point, shape as shapely_shape

INEGI_BASE_URL = "https://gaia.inegi.org.mx/wscatgeo/v2"
NOMINATIM_REVERSE_URL = "https://nominatim.openstreetmap.org/reverse"
OUTPUT_PATH = Path(__file__).resolve().parents[1] / "static" / "maps" / "altamira_ageb_colonias.json"

LOWER_WORDS = {"de", "del", "la", "las", "los", "y", "el", "en", "a", "al"}
ROMAN_NUMERALS = {"i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x"}
GENERIC_IGNORED = {"altamira", "miramar", "cuauhtemoc", "tamaulipas", "mexico"}
PREFIX_STRIP_RE = re.compile(
    r"^(colonia|col\.?|fraccionamiento|fracc\.?|unidad habitacional|conjunto habitacional|u\.?h\.?|ejido|zona industrial|barrio)\s+",
    re.IGNORECASE,
)


def _strip_accents_lower(text: str) -> str:
    cleaned = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode("ascii")
    return re.sub(r"\s+", " ", cleaned).strip().lower()


def _normalize_colonia_core(text: str) -> str:
    norm = _strip_accents_lower(text)
    norm = re.sub(r"\binfonavid\b", "infonavit", norm)
    norm = re.sub(r"\bcamprestre\b", "campestre", norm)
    norm = re.sub(r"\bcardenaz\b", "cardenas", norm)
    norm = re.sub(r"\btampico-altamira\b", "tampico altamira", norm)
    norm = re.sub(r"\bampl\.?\b", "ampliacion", norm)
    norm = re.sub(r"\bfracc\.?\b", "fraccionamiento", norm)
    norm = re.sub(r"\bcol\.?\b", "colonia", norm)
    norm = re.sub(r"\b(?:secc(?:ion)?|s)[-.\s]?(\d+)\b", r"sector \1", norm)
    norm = PREFIX_STRIP_RE.sub("", norm)
    norm = re.sub(r"[^a-z0-9\s]", " ", norm)
    return re.sub(r"\s+", " ", norm).strip()


def _smart_title_es(text: str) -> str:
    cleaned = re.sub(r"\binfonavid\b", "Infonavit", text, flags=re.IGNORECASE)
    cleaned = re.sub(r"\bcamprestre\b", "Campestre", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(r"\bnautico\b", "Náutico", cleaned, flags=re.IGNORECASE)
    words = re.sub(r"\s+", " ", cleaned.strip()).split(" ")
    out: list[str] = []
    for idx, word in enumerate(words):
        bare = _strip_accents_lower(word)
        if bare in ROMAN_NUMERALS:
            out.append(bare.upper())
        elif idx > 0 and bare in LOWER_WORDS:
            out.append(bare)
        else:
            out.append(word[:1].upper() + word[1:].lower() if word else "")
    return " ".join(w for w in out if w)


def _format_tipo_prefix(tipo_asen: str) -> str:
    norm = _strip_accents_lower(tipo_asen)
    if norm == "colonia":
        return "Colonia"
    if norm == "fraccionamiento":
        return "Fraccionamiento"
    if norm == "unidad habitacional":
        return "Unidad Habitacional"
    if norm == "conjunto habitacional":
        return "Conjunto Habitacional"
    if norm == "ejido":
        return "Ejido"
    return _smart_title_es(tipo_asen)


def _build_asentamiento_index(
    asentamientos: list[dict[str, Any]],
    urban_locs: dict[str, str],
) -> tuple[list[dict[str, str]], dict[str, str], dict[str, list[tuple[str, str]]]]:
    official_colonias: list[dict[str, str]] = []
    name_index: dict[str, str] = {}
    candidates_by_loc: dict[str, list[tuple[str, str]]] = {}

    for item in asentamientos:
        cve_loc = str(item.get("cve_loc") or "").strip().zfill(4)
        tipo = str(item.get("tipo_asen") or "COLONIA").strip()
        nom = str(item.get("nom_asen") or "").strip()
        if not nom:
            continue

        formatted_nom = _smart_title_es(nom)
        locality = urban_locs.get(cve_loc, "Altamira")
        tipo_title = _smart_title_es(tipo)
        official_colonias.append(
            {
                "cve_loc": cve_loc,
                "locality": locality,
                "tipo": tipo_title,
                "name": formatted_nom,
            }
        )

        prefix = _format_tipo_prefix(tipo)
        display = (
            formatted_nom
            if _strip_accents_lower(formatted_nom).startswith(_strip_accents_lower(prefix))
            else f"{prefix} {formatted_nom}"
        )

        core = _normalize_colonia_core(nom)
        full = _normalize_colonia_core(f"{tipo} {nom}")
        raw_norm = _strip_accents_lower(nom)
        name_index.setdefault(f"{cve_loc}:{core}", display)
        name_index.setdefault(f"{cve_loc}:{raw_norm}", display)
        name_index.setdefault(f"*:{core}", display)
        name_index.setdefault(f"*:{full}", display)
        name_index.setdefault(f"*:{raw_norm}", display)

        if core:
            candidates_by_loc.setdefault(cve_loc, []).append((core, display))
            candidates_by_loc.setdefault("*", []).append((core, display))

    official_colonias.sort(key=lambda c: (c["locality"], c["name"]))
    return official_colonias, name_index, candidates_by_loc


def _resolve_colonia_name(
    raw_name: str,
    cve_loc: str,
    name_index: dict[str, str],
    candidates_by_loc: dict[str, list[tuple[str, str]]],
) -> str:
    norm_full = _strip_accents_lower(raw_name)
    norm_core = _normalize_colonia_core(raw_name)
    for key in (
        f"{cve_loc}:{norm_core}",
        f"{cve_loc}:{norm_full}",
        f"*:{norm_full}",
        f"*:{norm_core}",
    ):
        if key in name_index:
            return name_index[key]

    digits_query = re.findall(r"\d+", norm_core)
    best_display: str | None = None
    best_ratio = 0.0
    for pool_key in (cve_loc, "*"):
        for cand_core, cand_display in candidates_by_loc.get(pool_key, []):
            if re.findall(r"\d+", cand_core) != digits_query:
                continue
            ratio = difflib.SequenceMatcher(None, norm_core, cand_core).ratio()
            if ratio >= 0.84 and ratio > best_ratio:
                best_ratio = ratio
                best_display = cand_display
        if best_display:
            return best_display

    return _smart_title_es(raw_name)


def _extract_colonia_from_nominatim(
    data: dict[str, Any],
    cve_loc: str,
    name_index: dict[str, str],
    candidates_by_loc: dict[str, list[tuple[str, str]]],
) -> tuple[str | None, str | None, str | None]:
    addr = data.get("address") if isinstance(data.get("address"), dict) else {}
    raw_col = None
    for key in ("neighbourhood", "suburb", "quarter", "residential", "hamlet"):
        val = addr.get(key)
        if isinstance(val, str) and val.strip():
            if _strip_accents_lower(val) not in GENERIC_IGNORED:
                raw_col = val.strip()
                break

    colonia_final = (
        _resolve_colonia_name(raw_col, cve_loc, name_index, candidates_by_loc)
        if raw_col
        else None
    )
    road = str(addr.get("road") or "").strip() or None
    postcode = str(addr.get("postcode") or "").strip() or None
    return colonia_final, road, postcode


def _query_nominatim_point(
    nom_client: httpx.Client,
    pt: Point,
    zoom: int = 16,
) -> dict[str, Any] | None:
    for attempt in range(3):
        try:
            resp = nom_client.get(
                NOMINATIM_REVERSE_URL,
                params={
                    "lat": f"{pt.y:.6f}",
                    "lon": f"{pt.x:.6f}",
                    "format": "jsonv2",
                    "zoom": zoom,
                    "addressdetails": 1,
                },
            )
            if resp.status_code == 200:
                data = resp.json()
                return data if isinstance(data, dict) else None
            if resp.status_code in (429, 500, 502, 503, 504):
                time.sleep(2.0 * (attempt + 1))
                continue
            return None
        except httpx.HTTPError:
            time.sleep(2.0 * (attempt + 1))
    return None


def _interior_candidate_points(geom_dict: dict[str, Any], limit: int = 3) -> list[Point]:
    shp = shapely_shape(geom_dict)
    pts: list[Point] = []
    centroid = shp.centroid
    if shp.contains(centroid):
        pts.append(centroid)
    minx, miny, maxx, maxy = shp.bounds
    for frac in (0.3, 0.7):
        y = miny + (maxy - miny) * frac
        clipped = shp.intersection(LineString([(minx - 0.01, y), (maxx + 0.01, y)]))
        if not clipped.is_empty:
            cand = clipped.representative_point()
            if shp.contains(cand) and all(cand.distance(p) > 0.0002 for p in pts):
                pts.append(cand)
        if len(pts) >= limit:
            break
    if len(pts) < limit:
        for frac in (0.3, 0.7):
            x = minx + (maxx - minx) * frac
            clipped = shp.intersection(LineString([(x, miny - 0.01), (x, maxy + 0.01)]))
            if not clipped.is_empty:
                cand = clipped.representative_point()
                if shp.contains(cand) and all(cand.distance(p) > 0.0002 for p in pts):
                    pts.append(cand)
            if len(pts) >= limit:
                break
    if not pts:
        pts.append(shp.representative_point())
    return pts[:limit]


def _apply_domain_fallback(
    entry: dict[str, Any],
    cve_loc: str,
) -> dict[str, Any]:
    if entry.get("colonia"):
        return entry
    road = str(entry.get("road") or "").strip()
    postcode = str(entry.get("postcode") or "").strip()
    road_norm = _strip_accents_lower(road)

    if cve_loc == "0043":
        col = f"Villa Cuauhtémoc · {road}" if road else "Villa Cuauhtémoc Centro"
        return {**entry, "colonia": col, "source": "inegi_cuauhtemoc_fallback"}

    if "puerto industrial" in road_norm or "de los rios" in road_norm or postcode == "89603":
        return {**entry, "colonia": "Puerto Industrial Altamira", "source": "inegi_industrial_fallback"}

    if "de la industria" in road_norm or re.match(r"^(calle|cerrada)\s+c-?\d+", road_norm):
        return {**entry, "colonia": "Corredor Industrial Altamira", "source": "inegi_industrial_fallback"}

    return entry


def _save_payload(payload: dict[str, Any]) -> None:
    OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT_PATH.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def main() -> None:
    refine_mode = "--refine" in sys.argv
    existing_lookup: dict[str, dict[str, Any]] = {}
    if OUTPUT_PATH.is_file():
        try:
            prev = json.loads(OUTPUT_PATH.read_text(encoding="utf-8"))
            if isinstance(prev.get("ageb_lookup"), dict):
                existing_lookup = prev["ageb_lookup"]
        except (ValueError, OSError):
            existing_lookup = {}

    with httpx.Client(timeout=25.0) as inegi_client:
        locs = inegi_client.get(f"{INEGI_BASE_URL}/localidades/28/003").json().get("datos") or []
        urban_locs = {
            str(d.get("cve_loc") or "").strip().zfill(4): str(d.get("nomgeo") or "").strip()
            for d in locs
            if str(d.get("ambito") or "").upper() == "URBANO"
        }
        asentamientos = inegi_client.get(f"{INEGI_BASE_URL}/asentamientos/28/003").json().get("datos") or []
        agebu_features = inegi_client.get(f"{INEGI_BASE_URL}/geo/agebu/28/003").json().get("features") or []

    official_colonias, name_index, candidates_by_loc = _build_asentamiento_index(asentamientos, urban_locs)
    ageb_lookup: dict[str, dict[str, Any]] = dict(existing_lookup)

    payload: dict[str, Any] = {
        "municipality": "Altamira, Tamaulipas",
        "cvegeo": "28003",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "official_colonias": official_colonias,
        "ageb_lookup": ageb_lookup,
    }

    fetched_now = 0
    failed_count = 0
    refined_names = 0

    with httpx.Client(
        timeout=20.0,
        headers={"User-Agent": "dbacenso-altamira/1.0 (campo-dba-altamira)"},
    ) as nom_client:
        total = len(agebu_features)
        for idx, feat in enumerate(agebu_features, start=1):
            props = feat.get("properties") or {}
            cve_loc = str(props.get("cve_loc") or "0001").strip().zfill(4)
            cve_ageb = str(props.get("cve_ageb") or "").strip()
            code = f"AGEB-{cve_loc}-{cve_ageb}".upper()

            cached = ageb_lookup.get(code)
            if cached is not None:
                if refine_mode:
                    old_col = cached.get("colonia")
                    if old_col:
                        fixed_col = _resolve_colonia_name(str(old_col), cve_loc, name_index, candidates_by_loc)
                        if fixed_col != old_col:
                            refined_names += 1
                            ageb_lookup[code] = {**cached, "colonia": fixed_col}
                    else:
                        # Multi-point probing on polygons that lacked a colonia name
                        updated_entry = dict(cached)
                        for cand_pt in _interior_candidate_points(feat["geometry"], limit=3):
                            data = _query_nominatim_point(nom_client, cand_pt, zoom=18)
                            time.sleep(1.05)
                            if not data:
                                continue
                            col_cand, road_cand, cp_cand = _extract_colonia_from_nominatim(
                                data, cve_loc, name_index, candidates_by_loc
                            )
                            if col_cand:
                                updated_entry["colonia"] = col_cand
                                updated_entry["source"] = "nominatim_multipoint+inegi"
                                if not updated_entry.get("road") and road_cand:
                                    updated_entry["road"] = road_cand
                                if not updated_entry.get("postcode") and cp_cand:
                                    updated_entry["postcode"] = cp_cand
                                refined_names += 1
                                break
                            if not updated_entry.get("road") and road_cand:
                                updated_entry["road"] = road_cand
                            if not updated_entry.get("postcode") and cp_cand:
                                updated_entry["postcode"] = cp_cand

                        updated_entry = _apply_domain_fallback(updated_entry, cve_loc)
                        ageb_lookup[code] = updated_entry
                continue

            shp = shapely_shape(feat["geometry"])
            pt = shp.representative_point()
            data = _query_nominatim_point(nom_client, pt, zoom=16)
            time.sleep(1.05)

            if not data:
                failed_count += 1
                continue

            colonia_final, road, postcode = _extract_colonia_from_nominatim(
                data, cve_loc, name_index, candidates_by_loc
            )
            entry: dict[str, Any] = {
                "colonia": colonia_final,
                "road": road,
                "postcode": postcode,
                "source": "nominatim+inegi" if colonia_final else "nominatim_road",
            }
            if refine_mode and not colonia_final:
                entry = _apply_domain_fallback(entry, cve_loc)

            ageb_lookup[code] = entry
            fetched_now += 1

            if fetched_now % 15 == 0:
                payload["generated_at"] = datetime.now(timezone.utc).isoformat()
                _save_payload(payload)
                print(f"[{idx}/{total}] saved checkpoint ({len(ageb_lookup)} total)", flush=True)

    payload["generated_at"] = datetime.now(timezone.utc).isoformat()
    _save_payload(payload)

    with_colonia = sum(1 for v in ageb_lookup.values() if v.get("colonia"))
    with_road = sum(1 for v in ageb_lookup.values() if not v.get("colonia") and v.get("road"))
    print(
        f"DONE: total_agebs={len(agebu_features)} cached={len(ageb_lookup)} "
        f"with_colonia={with_colonia} road_fallback={with_road} refined={refined_names} failed={failed_count}",
        flush=True,
    )


if __name__ == "__main__":
    main()
