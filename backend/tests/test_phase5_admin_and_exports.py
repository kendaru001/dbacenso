from __future__ import annotations

import io
import json

import httpx
import openpyxl
import pytest

from app.core.config import get_settings
from app.dev_server import create_dev_app


async def _login_admin(client: httpx.AsyncClient) -> dict[str, str]:
    settings = get_settings()
    resp = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": settings.admin_username, "password": settings.admin_password},
    )
    assert resp.status_code == 200
    token = resp.json()["access_token"]
    return {"Authorization": f"Bearer {token}"}


@pytest.mark.asyncio
async def test_admin_endpoints_require_auth() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        unauth = await client.get("/api/v1/admin/map-data")
        assert unauth.status_code == 401
        assert unauth.json()["code"] == "ADMIN_AUTH_REQUIRED"

        bad_login = await client.post(
            "/api/v1/admin/auth/login",
            json={"username": "admin", "password": "wrong_password"},
        )
        assert bad_login.status_code == 401
        assert bad_login.json()["code"] == "INVALID_ADMIN_CREDENTIALS"

        headers = await _login_admin(client)
        me = await client.get("/api/v1/admin/auth/me", headers=headers)
        assert me.status_code == 200
        assert me.json()["role"] == "coordinator"


@pytest.mark.asyncio
async def test_admin_map_data_filters_and_kpis() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)
        resp = await client.get("/api/v1/admin/map-data", headers=headers)
        assert resp.status_code == 200
        data = resp.json()

        ov = data["overview"]
        assert ov["municipality"] == "Altamira, Tamaulipas"
        assert ov["total_sectors"] == 3
        assert ov["total_animals"] == 12
        assert ov["total_dogs"] == 9
        assert ov["total_cats"] == 3
        assert ov["collar_count"] == 3
        assert ov["sterilized_count"] == 3
        assert ov["lesion_count"] == 3
        assert ov["animals_per_km2"] > 0
        assert len(data["observations_geojson"]["features"]) == 10
        assert len(data["tracks_geojson"]["features"]) == 2
        assert len(data["sectors_geojson"]["features"]) == 3

        # Filtrar por gatos
        cats_resp = await client.get("/api/v1/admin/map-data", params={"species": "cat"}, headers=headers)
        assert cats_resp.status_code == 200
        cats_data = cats_resp.json()
        assert cats_data["overview"]["total_animals"] == 3
        assert cats_data["overview"]["total_dogs"] == 0
        assert all(
            f["properties"]["species"] == "cat"
            for f in cats_data["observations_geojson"]["features"]
        )

        # Filtrar por indicador lesión
        lesion_resp = await client.get("/api/v1/admin/map-data", params={"indicator": "lesion"}, headers=headers)
        assert lesion_resp.status_code == 200
        assert lesion_resp.json()["overview"]["total_animals"] == 3


@pytest.mark.asyncio
async def test_sector_creation_validates_altamira_bounds_and_creates_package() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)

        outside_payload = {
            "code": "CDMX-01",
            "name": "Sector Fuera de Área",
            "zone_type": "urban",
            "geom": {
                "type": "Polygon",
                "coordinates": [[
                    [-99.15, 19.42],
                    [-99.13, 19.42],
                    [-99.13, 19.44],
                    [-99.15, 19.44],
                    [-99.15, 19.42],
                ]],
            },
        }
        bad = await client.post("/api/v1/admin/sectors", json=outside_payload, headers=headers)
        assert bad.status_code == 422
        assert bad.json()["code"] == "OUTSIDE_SERVICE_AREA"

        altamira_payload = {
            "code": "URB-09",
            "name": "Fracc. Laguna Florida",
            "zone_type": "urban",
            "locality": "Laguna Florida",
            "geom": {
                "type": "Polygon",
                "coordinates": [[
                    [-97.9280, 22.3820],
                    [-97.9200, 22.3820],
                    [-97.9200, 22.3890],
                    [-97.9280, 22.3890],
                    [-97.9280, 22.3820],
                ]],
            },
            "route_buffer_m": 25.0,
        }
        ok = await client.post("/api/v1/admin/sectors", json=altamira_payload, headers=headers)
        assert ok.status_code == 201
        created = ok.json()
        assert created["code"] == "URB-09"
        assert created["area_km2"] > 0.4

        # Actualizar nombre, buffer y geometría válida dentro de Altamira
        patch_ok = await client.patch(
            f"/api/v1/admin/sectors/{created['id']}",
            json={
                "name": "Fracc. Laguna Florida Ampliado",
                "route_buffer_m": 45.0,
                "geom": {
                    "type": "Polygon",
                    "coordinates": [[
                        [-97.9290, 22.3815],
                        [-97.9195, 22.3815],
                        [-97.9195, 22.3895],
                        [-97.9290, 22.3895],
                        [-97.9290, 22.3815],
                    ]],
                },
            },
            headers=headers,
        )
        assert patch_ok.status_code == 200
        patched = patch_ok.json()
        assert patched["name"] == "Fracc. Laguna Florida Ampliado"
        assert patched["route_buffer_m"] == 45.0

        # Geometría fuera de Altamira al editar debe rechazarse con 422
        patch_bad = await client.patch(
            f"/api/v1/admin/sectors/{created['id']}",
            json={"geom": outside_payload["geom"]},
            headers=headers,
        )
        assert patch_bad.status_code == 422
        assert patch_bad.json()["code"] == "OUTSIDE_SERVICE_AREA"

        del_resp = await client.delete(f"/api/v1/admin/sectors/{created['id']}", headers=headers)
        assert del_resp.status_code == 204


@pytest.mark.asyncio
async def test_tokens_qr_png_and_geojson_excel_and_pmtiles_exports() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)

        tok_resp = await client.post(
            "/api/v1/admin/tokens",
            json={"label": "Brigadista Miramar", "max_uses": 3, "expires_in_days": 15},
            headers=headers,
        )
        assert tok_resp.status_code == 201
        tok = tok_resp.json()
        assert len(tok["token_code"]) == 6
        assert tok["deep_link"] == f"censo://reg?token={tok['token_code']}"

        qr_resp = await client.get(tok["qr_image_url"], headers=headers)
        assert qr_resp.status_code == 200
        assert qr_resp.headers["content-type"] == "image/png"
        assert qr_resp.content[:8] == b"\x89PNG\r\n\x1a\n"

        from starlette.requests import Request as StarletteRequest
        from app.api.v1.admin import build_qr_deep_link

        fake_https_req = StarletteRequest(
            {
                "type": "http",
                "scheme": "http",
                "method": "GET",
                "path": f"/api/v1/admin/tokens/{tok['token_code']}/qr",
                "headers": [
                    (b"x-forwarded-proto", b"https"),
                    (b"x-forwarded-host", b"dbacenso-api-production.up.railway.app"),
                ],
            }
        )
        qr_link = build_qr_deep_link(tok["token_code"], fake_https_req)
        assert qr_link.startswith(f"censo://reg?token={tok['token_code']}&api=")
        assert "dbacenso-api-production.up.railway.app" in qr_link

        geo_resp = await client.get("/api/v1/admin/exports/geojson", headers=headers)
        assert geo_resp.status_code == 200
        geojson = json.loads(geo_resp.content.decode("utf-8"))
        assert geojson["type"] == "FeatureCollection"
        assert len(geojson["features"]) == 10
        assert geojson["metadata"]["municipality"] == "Altamira, Tamaulipas"

        xlsx_resp = await client.get("/api/v1/admin/exports/excel", headers=headers)
        assert xlsx_resp.status_code == 200
        wb = openpyxl.load_workbook(io.BytesIO(xlsx_resp.content))
        assert wb.sheetnames == ["Resumen Indicadores", "Por Colonia y Brigadista", "Avistamientos"]
        ws_obs = wb["Avistamientos"]
        assert ws_obs.max_row == 11

        map_resp = await client.get("/api/v1/maps/altamira_28003.pmtiles")
        assert map_resp.status_code == 200
        assert map_resp.content[:7] == b"PMTiles"


@pytest.mark.asyncio
async def test_validation_errors_return_spanish_api_error_response() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)

        bad_code_resp = await client.post(
            "/api/v1/admin/sectors",
            json={
                "code": "URB 01",
                "name": "Colonia Prueba",
                "zone_type": "urban",
                "geom": {
                    "type": "Polygon",
                    "coordinates": [[
                        [-97.94, 22.39],
                        [-97.93, 22.39],
                        [-97.93, 22.40],
                        [-97.94, 22.40],
                        [-97.94, 22.39],
                    ]],
                },
            },
            headers=headers,
        )
        assert bad_code_resp.status_code == 422
        bad_code_body = bad_code_resp.json()
        assert bad_code_body["code"] == "VALIDATION_ERROR"
        assert "Código" in bad_code_body["message"]
        assert isinstance(bad_code_body["details"]["errors"], list)

        extra_geom_resp = await client.post(
            "/api/v1/admin/sectors",
            json={
                "code": "URB-EXTRA",
                "name": "Colonia Extra",
                "zone_type": "urban",
                "geom": {
                    "type": "Polygon",
                    "bbox": [0, 0, 1, 1],
                    "coordinates": [[
                        [-97.94, 22.39],
                        [-97.93, 22.39],
                        [-97.93, 22.40],
                        [-97.94, 22.40],
                        [-97.94, 22.39],
                    ]],
                },
            },
            headers=headers,
        )
        assert extra_geom_resp.status_code == 422
        extra_geom_body = extra_geom_resp.json()
        assert extra_geom_body["code"] == "VALIDATION_ERROR"
        assert extra_geom_body["message"]
        assert isinstance(extra_geom_body["details"]["errors"], list)


@pytest.mark.asyncio
async def test_bulk_geojson_sector_import_and_idempotency() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)

        fc = {
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "properties": {"CODE": "COL-ARBOLEDAS", "NOM_COL": "Arboledas", "LOCALIDAD": "Miramar"},
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[
                            [-97.925, 22.365],
                            [-97.920, 22.365],
                            [-97.920, 22.370],
                            [-97.925, 22.370],
                            [-97.925, 22.365],
                        ]],
                    },
                },
                {
                    "type": "Feature",
                    "properties": {"codigo": "col tampiquito", "nombre": "Tampiquito"},
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[
                            [-97.945, 22.385],
                            [-97.940, 22.385],
                            [-97.940, 22.390],
                            [-97.945, 22.390],
                            [-97.945, 22.385],
                        ]],
                    },
                },
                {
                    "type": "Feature",
                    "properties": {"code": "CDMX-OUT", "nombre": "Fuera de Altamira"},
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[
                            [-99.15, 19.42],
                            [-99.14, 19.42],
                            [-99.14, 19.43],
                            [-99.15, 19.43],
                            [-99.15, 19.42],
                        ]],
                    },
                },
            ],
        }

        first = await client.post(
            "/api/v1/admin/sectors/import-geojson",
            json={
                "feature_collection": fc,
                "default_zone_type": "urban",
                "code_prefix": "COL",
                "route_buffer_m": 30.0,
                "create_packages": True,
            },
            headers=headers,
        )
        assert first.status_code == 200
        body1 = first.json()
        assert body1["source"] == "geojson_upload"
        assert body1["created_count"] == 2
        assert body1["skipped_count"] == 0
        assert body1["invalid_count"] == 1
        assert body1["created_codes"] == ["COL-ARBOLEDAS", "COL-TAMPIQUITO"]

        second = await client.post(
            "/api/v1/admin/sectors/import-geojson",
            json={
                "feature_collection": fc,
                "default_zone_type": "urban",
                "code_prefix": "COL",
                "route_buffer_m": 30.0,
                "create_packages": True,
            },
            headers=headers,
        )
        assert second.status_code == 200
        body2 = second.json()
        assert body2["created_count"] == 0
        assert body2["skipped_count"] == 2
        assert body2["invalid_count"] == 1


@pytest.mark.asyncio
async def test_inegi_altamira_import_with_mocked_wscatgeo() -> None:
    from app.dev_server import DevSeedDb
    from app.schemas.admin import InegiImportRequest
    from app.services.inegi_import_service import import_inegi_altamira_sectors

    db = DevSeedDb()
    settings = get_settings()

    def _mock_handler(request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path.endswith("/localidades/28/003"):
            return httpx.Response(
                200,
                json={
                    "datos": [
                        {"cve_loc": "0122", "nomgeo": "Miramar", "ambito": "URBANO", "pob_total": "161820"},
                        {
                            "cve_loc": "0099",
                            "nomgeo": "Ejido Cuauhtémoc Viejo",
                            "ambito": "RURAL",
                            "pob_total": "480",
                            "longitud": "-98.020",
                            "latitud": "22.480",
                        },
                    ]
                },
            )
        if path.endswith("/geo/agebu/28/003"):
            return httpx.Response(
                200,
                json={
                    "type": "FeatureCollection",
                    "features": [
                        {
                            "type": "Feature",
                            "properties": {"cve_loc": "0122", "cve_ageb": "041A", "pob_total": "1250"},
                            "geometry": {
                                "type": "MultiPolygon",
                                "coordinates": [[[[ -97.925, 22.355 ], [ -97.918, 22.355 ], [ -97.918, 22.362 ], [ -97.925, 22.362 ], [ -97.925, 22.355 ]]]],
                            },
                        }
                    ],
                },
            )
        if path.endswith("/geo/agebr/28/003"):
            return httpx.Response(
                200,
                json={
                    "type": "FeatureCollection",
                    "features": [
                        {
                            "type": "Feature",
                            "properties": {"cve_ageb": "1413"},
                            "geometry": {
                                "type": "MultiPolygon",
                                "coordinates": [[[[ -98.050, 22.460 ], [ -98.000, 22.460 ], [ -98.000, 22.510 ], [ -98.050, 22.510 ], [ -98.050, 22.460 ]]]],
                            },
                        }
                    ],
                },
            )
        return httpx.Response(404)

    async with httpx.AsyncClient(transport=httpx.MockTransport(_mock_handler)) as mock_client:
        res1 = await import_inegi_altamira_sectors(
            db=db,  # type: ignore[arg-type]
            settings=settings,
            payload=InegiImportRequest(scope="all", only_populated=False, create_packages=True),
            http_client=mock_client,
            colonia_lookup={
                "AGEB-0122-041A": {
                    "colonia": "Colonia Las Brisas",
                    "road": "Privada Río Amazonas",
                    "postcode": "89600",
                    "source": "nominatim+inegi",
                }
            },
        )
        assert res1.created_count == 2
        assert res1.skipped_count == 0
        assert res1.invalid_count == 0
        assert set(res1.created_codes) == {"AGEB-0122-041A", "RUR-AGEB-1413"}

        urban_sec = next(s for s in db.sectors.values() if s.code == "AGEB-0122-041A")
        assert urban_sec.locality == "Miramar"
        assert urban_sec.name == "Colonia Las Brisas · AGEB 041A (1,250 hab.)"
        # Single-part MultiPolygon unwrapped to Polygon
        from app.services.geo_utils import wkb_to_geojson
        assert wkb_to_geojson(urban_sec.geom)["type"] == "Polygon"

        rural_sec = next(s for s in db.sectors.values() if s.code == "RUR-AGEB-1413")
        assert rural_sec.locality == "Ejido Cuauhtémoc Viejo"
        assert "Ejido Cuauhtémoc Viejo" in rural_sec.name

        res2 = await import_inegi_altamira_sectors(
            db=db,  # type: ignore[arg-type]
            settings=settings,
            payload=InegiImportRequest(scope="all", only_populated=False, create_packages=True),
            http_client=mock_client,
            colonia_lookup={},
        )
        assert res2.created_count == 0
        assert res2.skipped_count == 2


@pytest.mark.asyncio
async def test_official_colonias_reference_endpoint() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)
        resp = await client.get("/api/v1/admin/reference/colonias", headers=headers)
        assert resp.status_code == 200
        assert isinstance(resp.json(), list)


@pytest.mark.asyncio
async def test_force_delete_sector_with_sessions() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)
        sectors = (await client.get("/api/v1/admin/sectors", headers=headers)).json()
        urb01 = next(s for s in sectors if s["code"] == "URB-01")
        assert urb01["total_sessions"] > 0

        blocked = await client.delete(f"/api/v1/admin/sectors/{urb01['id']}", headers=headers)
        assert blocked.status_code == 409
        assert blocked.json()["code"] == "SECTOR_HAS_SESSIONS"

        forced = await client.delete(
            f"/api/v1/admin/sectors/{urb01['id']}",
            params={"force": "true"},
            headers=headers,
        )
        assert forced.status_code == 204

        after_sectors = (await client.get("/api/v1/admin/sectors", headers=headers)).json()
        assert all(s["code"] != "URB-01" for s in after_sectors)


@pytest.mark.asyncio
async def test_postgis_topological_smoothing_reduces_micro_bounce_distance() -> None:
    from pathlib import Path
    from uuid import uuid4

    from geoalchemy2.shape import from_shape
    from shapely.geometry import LineString
    from sqlalchemy.dialects import postgresql

    from app.models.survey_data import SurveySession
    from app.services.admin_service import build_smoothed_track_km_expr
    from app.services.geo_utils import compute_simplified_track_km

    # 1. Compilación exacta de expresión PostGIS ST_Length(ST_SimplifyPreserveTopology(track_geom, 0.00003)::geography) / 1000.0
    compiled = str(build_smoothed_track_km_expr().compile(dialect=postgresql.dialect()))
    assert "st_length" in compiled.lower()
    assert "st_simplifypreservetopology" in compiled.lower()
    assert "geography(geometry,4326)" in compiled.lower()

    # 2. Vista v_sector_density_metrics en SQL contiene el suavizado topológico
    schema_sql = (Path(__file__).resolve().parents[1] / "sql" / "schema_postgis.sql").read_text(encoding="utf-8")
    assert "ST_Length(ST_SimplifyPreserveTopology(ss.track_geom, 0.00003)::geography) / 1000.0" in schema_sql

    # 3. Trayectoria recta de ~200 m con micro-zigzags GPS de ±2 m lateral
    noisy_coords = []
    for step in range(21):
        lat = 22.3640 + step * 0.00009  # ~10 m hacia el norte por paso (~200 m total)
        wobble_lon = 0.00002 if step % 2 == 1 else -0.00002  # ~±2 m lateral (deriva GPS)
        if step in (0, 20):
            wobble_lon = 0.0
        noisy_coords.append((-97.9210 + wobble_lon, lat))

    noisy_geom = from_shape(LineString(noisy_coords), srid=4326)
    smoothed_m = compute_simplified_track_km(noisy_geom, fallback_distance_m=240.0) * 1000.0
    assert 195.0 <= smoothed_m <= 205.0

    # Integrado vía DevSeedDb + /api/v1/admin/map-data
    app = create_dev_app()
    from app.db.session import get_db
    from app.dev_server import DevSeedDb

    custom_db = DevSeedDb()
    ref_sess = next(iter(custom_db.sessions.values()))
    noisy_sid = uuid4()
    custom_db.sessions.clear()
    custom_db.sessions[noisy_sid] = SurveySession(
        session_id=noisy_sid,
        package_id=ref_sess.package_id,
        device_id=ref_sess.device_id,
        template_id=ref_sess.template_id,
        sector_id=ref_sess.sector_id,
        travel_mode=ref_sess.travel_mode,
        weather_code="clear",
        started_at=ref_sess.started_at,
        ended_at=ref_sess.ended_at,
        notes="Zigzag test",
        track_geom=noisy_geom,
        track_distance_m=240.0,
        on_route_ratio=1.0,
        observation_count=0,
        status=ref_sess.status,
        client_app_version="1.0.0",
        synced_at=ref_sess.synced_at,
    )

    async def override_db():
        yield custom_db

    app.dependency_overrides[get_db] = override_db
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)
        map_data = (await client.get("/api/v1/admin/map-data", headers=headers)).json()
        assert 0.195 <= map_data["overview"]["total_km_surveyed"] <= 0.205
        assert map_data["tracks_geojson"]["features"][0]["properties"]["track_distance_m"] < 210.0
