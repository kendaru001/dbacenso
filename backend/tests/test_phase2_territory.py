from __future__ import annotations

import json

import httpx
import pytest

from app.core.config import Settings, get_settings
from app.dev_server import DevSeedDb, create_dev_app
from app.schemas.admin import InegiImportRequest
from app.services.inegi_import_service import import_inegi_altamira_sectors
from scripts.bootstrap_production_db import bootstrap_database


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
async def test_offline_snapshot_import_loads_all_194_altamira_sectors_and_is_idempotent() -> None:
    db = DevSeedDb(seed=False)
    settings = Settings()

    summary = await bootstrap_database(
        db=db,  # type: ignore[arg-type]
        settings=settings,
        create_initial_token=True,
        import_inegi=True,
    )
    inegi = summary["inegi_imported"]
    assert inegi is not None
    assert inegi["source"] == "inegi_local_snapshot"
    assert inegi["created_count"] == 194
    assert inegi["invalid_count"] == 0
    assert len(db.sectors) == 194
    assert len(db.packages) == 194

    territorial = summary["territorial_summary"]
    assert territorial is not None
    assert territorial["total_sectors"] == 194
    assert territorial["urban_sectors"] == 177
    assert territorial["rural_sectors"] == 17
    assert territorial["total_area_km2"] > 1000.0

    # Segunda corrida sin update_existing debe omitir los 194 existentes de forma idempotente
    second = await import_inegi_altamira_sectors(
        db=db,  # type: ignore[arg-type]
        settings=settings,
        payload=InegiImportRequest(
            scope="all",
            only_populated=False,
            create_packages=True,
            update_existing=False,
            prefer_local_snapshot=True,
        ),
    )
    assert second.source == "inegi_local_snapshot"
    assert second.created_count == 0
    assert second.skipped_count == 194
    assert second.invalid_count == 0


@pytest.mark.asyncio
async def test_sectors_catalog_geojson_endpoint_returns_qgis_polygons() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)

        all_resp = await client.get("/api/v1/admin/sectors/catalog-geojson", headers=headers)
        assert all_resp.status_code == 200
        assert "application/geo+json" in all_resp.headers["content-type"]
        all_fc = json.loads(all_resp.content.decode("utf-8"))
        assert all_fc["type"] == "FeatureCollection"
        assert all_fc["metadata"]["municipality"] == "Altamira, Tamaulipas"
        assert all_fc["metadata"]["total_sectors"] == 3
        assert len(all_fc["features"]) == 3
        sample_props = all_fc["features"][0]["properties"]
        assert "route_buffer_m" in sample_props
        assert "area_km2" in sample_props
        assert "gps_min_interval_s" in sample_props

        urban_resp = await client.get(
            "/api/v1/admin/sectors/catalog-geojson",
            params={"zone_type": "urban"},
            headers=headers,
        )
        assert urban_resp.status_code == 200
        urban_fc = json.loads(urban_resp.content.decode("utf-8"))
        assert len(urban_fc["features"]) == 1
        assert urban_fc["features"][0]["properties"]["zone_type"] == "urban"


@pytest.mark.asyncio
async def test_bulk_config_updates_zone_and_bumps_package_version() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)

        empty_resp = await client.patch(
            "/api/v1/admin/sectors/bulk-config",
            json={"zone_type": "rural"},
            headers=headers,
        )
        assert empty_resp.status_code == 422
        assert empty_resp.json()["code"] == "EMPTY_BULK_UPDATE"

        patch_resp = await client.patch(
            "/api/v1/admin/sectors/bulk-config",
            json={
                "zone_type": "rural",
                "route_buffer_m": 60.0,
                "gps_min_interval_s": 6,
                "gps_min_distance_m": 10.0,
                "require_manual_pin": True,
            },
            headers=headers,
        )
        assert patch_resp.status_code == 200
        patched = patch_resp.json()
        assert patched["updated_sectors"] == 1
        assert patched["updated_packages"] == 1
        assert patched["zone_type"] == "rural"

        sectors = (await client.get("/api/v1/admin/sectors", headers=headers)).json()
        rural_sec = next(s for s in sectors if s["zone_type"] == "rural")
        urban_sec = next(s for s in sectors if s["zone_type"] == "urban")
        assert rural_sec["route_buffer_m"] == 60.0
        assert rural_sec["gps_min_interval_s"] == 6
        assert urban_sec["route_buffer_m"] == 30.0

        # Registrar dispositivo y validar que package_version de rural subió a 2
        reg = await client.post(
            "/api/v1/auth/register",
            json={
                "invitation_token": "A7K9M2",
                "brigadista_name": "Brigadista Test",
                "device_model": "Redmi 14C",
                "os_name": "Android",
                "os_version": "14",
                "app_version": "1.0.0",
            },
        )
        assert reg.status_code == 201
        device_token = reg.json()["device_token"]
        pkgs_resp = await client.get(
            "/api/v1/packages",
            headers={"Authorization": f"Bearer {device_token}"},
        )
        assert pkgs_resp.status_code == 200
        pkgs = pkgs_resp.json()["packages"]
        rural_pkg = next(p for p in pkgs if p["sector"]["zone_type"] == "rural")
        urban_pkg = next(p for p in pkgs if p["sector"]["zone_type"] == "urban")
        assert rural_pkg["package_version"] == 2
        assert urban_pkg["package_version"] == 1


@pytest.mark.asyncio
async def test_active_template_endpoint_returns_frozen_schema() -> None:
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        headers = await _login_admin(client)
        resp = await client.get("/api/v1/admin/template", headers=headers)
        assert resp.status_code == 200
        tpl = resp.json()
        assert tpl["slug"] == "dba_urbano_rural"
        assert tpl["version"] == 1
        assert tpl["question_count"] == 5
        assert len(tpl["schema_sha256"]) == 64
        assert tpl["is_active"] is True
