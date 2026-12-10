from __future__ import annotations

import subprocess
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from uuid import uuid4

import httpx
import pytest
from sqlalchemy.exc import OperationalError

from app.core.admin_auth import (
    create_admin_jwt,
    decode_admin_jwt,
    hash_password,
    verify_password,
)
from app.core.exceptions import ApiException
from app.core.security import generate_device_token, hash_device_token
from app.db.session import get_db
from app.dev_server import DevSeedDb
from app.main import create_app
from app.models.auth import Device
from app.models.enums import DeviceStatus
from app.schemas.sync import BulkSurveySyncRequest, SurveySessionSyncIn
from app.services.sync_service import sync_survey_batch


def test_pbkdf2_password_hashing_and_jwt_rbac() -> None:
    hashed = hash_password("ClaveSegura#Altamira2026")
    assert hashed.startswith("pbkdf2_sha256$")
    assert verify_password("ClaveSegura#Altamira2026", hashed)
    assert not verify_password("OtraClaveIncorrecta", hashed)

    secret = "super_secret_test_key_at_least_32_bytes_long"
    jwt_token = create_admin_jwt("coord_altamira", "coordinator", secret, ttl_seconds=600)
    principal = decode_admin_jwt(jwt_token, secret)
    assert principal.subject == "coord_altamira"
    assert principal.role == "coordinator"

    with pytest.raises(ApiException) as exc_sig:
        decode_admin_jwt(jwt_token, "wrong_secret_key_that_does_not_match_at_all")
    assert exc_sig.value.status_code == 401

    expired = create_admin_jwt("coord_altamira", "coordinator", secret, ttl_seconds=-10)
    with pytest.raises(ApiException) as exc_exp:
        decode_admin_jwt(expired, secret)
    assert exc_exp.value.code == "ADMIN_TOKEN_EXPIRED"


@pytest.mark.asyncio
async def test_viewer_jwt_cannot_create_sector_returns_403() -> None:
    from app.core.config import get_settings

    settings = get_settings()
    viewer_token = create_admin_jwt("audit_viewer", "viewer", settings.admin_jwt_secret, ttl_seconds=600)

    db = DevSeedDb()
    app = create_app()

    async def override_db():
        yield db

    app.dependency_overrides[get_db] = override_db
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        read_ok = await client.get(
            "/api/v1/admin/sectors",
            headers={"Authorization": f"Bearer {viewer_token}"},
        )
        assert read_ok.status_code == 200

        write_forbidden = await client.post(
            "/api/v1/admin/tokens",
            headers={"Authorization": f"Bearer {viewer_token}"},
            json={"label": "No permitido", "max_uses": 1, "expires_in_days": 7},
        )
        assert write_forbidden.status_code == 403
        assert write_forbidden.json()["code"] == "INSUFFICIENT_ADMIN_ROLE"


@pytest.mark.asyncio
async def test_sync_rejects_mismatched_sector_and_raises_503_on_transient_db_error() -> None:
    db = DevSeedDb()
    campaign = next(iter(db.campaigns.values()))
    group = next(iter(db.groups.values()))
    pkg = next(iter(db.packages.values()))
    now = datetime.now(timezone.utc)

    raw_token = generate_device_token()
    device = Device(
        id=uuid4(),
        campaign_id=campaign.id,
        group_id=group.id,
        brigadista_name="Tester Resiliencia",
        token_hash=hash_device_token(raw_token),
        token_prefix=raw_token[:8],
        device_model="Redmi 14C",
        os_name="Android",
        os_version="14",
        app_version="1.0.0",
        status=DeviceStatus.ACTIVE,
        registered_at=now,
    )
    db.add(device)

    mismatched_payload = BulkSurveySyncRequest(
        batch_id=uuid4(),
        sent_at=now,
        sessions=[
            SurveySessionSyncIn(
                session_id=uuid4(),
                package_id=pkg.id,
                template_id=pkg.template_id,
                sector_id=uuid4(),  # sector distinto al paquete
                travel_mode="walking",
                started_at=now - timedelta(minutes=10),
                ended_at=now,
                client_app_version="1.0.0",
                track_points=[],
                observations=[],
            )
        ],
    )
    res = await sync_survey_batch(db, device, mismatched_payload)
    assert res.results[0].status == "rejected"
    assert res.results[0].error_code == "SECTOR_PACKAGE_MISMATCH"

    class FailingDb(DevSeedDb):
        async def execute(self, stmt):
            raise OperationalError("SELECT 1", {}, Exception("connection reset by peer"))

    failing_db = FailingDb()
    valid_payload = BulkSurveySyncRequest(
        batch_id=uuid4(),
        sent_at=now,
        sessions=[
            SurveySessionSyncIn(
                session_id=uuid4(),
                package_id=pkg.id,
                template_id=pkg.template_id,
                sector_id=pkg.sector_id,
                travel_mode="walking",
                started_at=now - timedelta(minutes=10),
                ended_at=now,
                client_app_version="1.0.0",
                track_points=[],
                observations=[],
            )
        ],
    )
    with pytest.raises(ApiException) as transient_exc:
        await sync_survey_batch(failing_db, device, valid_payload)
    assert transient_exc.value.status_code == 503
    assert transient_exc.value.code == "SYNC_TRANSIENT_ERROR"


def test_alembic_offline_sql_generation_succeeds() -> None:
    backend_dir = Path(__file__).resolve().parents[1]
    proc = subprocess.run(
        [sys.executable, "-m", "alembic", "upgrade", "head", "--sql"],
        cwd=backend_dir,
        capture_output=True,
        text=True,
        check=False,
    )
    assert proc.returncode == 0, proc.stderr
    assert "CREATE TABLE survey_sessions" in proc.stdout
    assert "CREATE INDEX idx_observations_geom_gist" in proc.stdout


def test_production_mode_rejects_default_jwt_secret_and_dev_bypass() -> None:
    from app.core.config import Settings

    bad_secret = Settings(
        app_env="production",
        admin_password_hash="pbkdf2_sha256$310000$abc$def",
    )
    with pytest.raises(RuntimeError, match="ADMIN_JWT_SECRET"):
        bad_secret.validate_runtime_security()

    bad_bypass = Settings(
        app_env="production",
        admin_jwt_secret="super_secure_production_secret_key_min_32_chars",
        admin_password_hash="pbkdf2_sha256$310000$abc$def",
        admin_allow_dev_bypass=True,
    )
    with pytest.raises(RuntimeError, match="ADMIN_ALLOW_DEV_BYPASS"):
        bad_bypass.validate_runtime_security()

    valid_prod = Settings(
        app_env="production",
        admin_jwt_secret="super_secure_production_secret_key_min_32_chars",
        admin_password_hash="pbkdf2_sha256$310000$abc$def",
        admin_allow_dev_bypass=False,
    )
    valid_prod.validate_runtime_security()


@pytest.mark.asyncio
async def test_auth_rate_limiter_returns_429_after_threshold() -> None:
    from app.core.rate_limit import admin_login_limiter, auth_register_limiter
    from app.dev_server import create_dev_app

    admin_login_limiter.reset()
    auth_register_limiter.reset()
    app = create_dev_app()
    transport = httpx.ASGITransport(app=app)
    try:
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            for _ in range(20):
                r = await client.post(
                    "/api/v1/admin/auth/login",
                    json={"username": "admin", "password": "wrong_password"},
                )
                assert r.status_code == 401
            blocked = await client.post(
                "/api/v1/admin/auth/login",
                json={"username": "admin", "password": "wrong_password"},
            )
            assert blocked.status_code == 429
            assert blocked.json()["code"] == "RATE_LIMIT_EXCEEDED"
            assert int(blocked.headers["retry-after"]) >= 1
    finally:
        admin_login_limiter.reset()
        auth_register_limiter.reset()


def test_oversized_geojson_polygon_rejected_with_422() -> None:
    from pydantic import ValidationError
    from app.schemas.common import GeoJSONPolygon

    ring = [[-97.94 + i * 1e-6, 22.39] for i in range(15_001)]
    ring.append(ring[0])
    with pytest.raises(ValidationError, match="maximum of 15000"):
        GeoJSONPolygon(coordinates=[ring])


def test_excel_export_neutralizes_formula_injection() -> None:
    import io
    import openpyxl
    from app.schemas.admin import AdminOverviewOut, DashboardMapDataOut
    from app.services.export_service import build_excel_report_bytes

    ov = AdminOverviewOut(
        campaign_name="Camp",
        municipality="Altamira, Tamaulipas",
        total_sectors=0,
        active_devices=0,
        total_sessions=0,
        total_observations=1,
        total_animals=1,
        total_dogs=1,
        total_cats=0,
        total_km_surveyed=0.0,
        total_area_km2=0.0,
        animals_per_km2=0.0,
        animals_per_km=0.0,
        collar_count=0,
        sterilized_count=0,
        lesion_count=0,
        collar_rate_pct=0.0,
        sterilized_rate_pct=0.0,
        lesion_rate_pct=0.0,
    )
    dashboard = DashboardMapDataOut(
        overview=ov,
        sectors=[],
        brigadistas=[],
        observations_geojson={
            "type": "FeatureCollection",
            "features": [
                {
                    "type": "Feature",
                    "geometry": {"type": "Point", "coordinates": [-97.93, 22.39]},
                    "properties": {
                        "obs_id": "1",
                        "recorded_at": "2026-12-09T10:00:00Z",
                        "sector_code": "URB-01",
                        "sector_name": "=CMD|' /C calc'!A0",
                        "zone_type": "urban",
                        "brigadista_name": "+SUM(A1:A2)",
                        "species": "dog",
                        "animal_count": 1,
                        "notes": "@HYPERLINK(\"http://evil\")",
                    },
                }
            ],
        },
        tracks_geojson={"type": "FeatureCollection", "features": []},
        sectors_geojson={"type": "FeatureCollection", "features": []},
    )
    wb = openpyxl.load_workbook(io.BytesIO(build_excel_report_bytes(dashboard)))
    ws = wb["Avistamientos"]
    assert ws.cell(row=2, column=4).value == "'=CMD|' /C calc'!A0"
    assert ws.cell(row=2, column=6).value == "'+SUM(A1:A2)"
    assert ws.cell(row=2, column=17).value == "'@HYPERLINK(\"http://evil\")"


def test_settings_normalizes_railway_postgres_database_url() -> None:
    from app.core.config import Settings

    s1 = Settings(database_url="postgresql://user:pass@postgres.railway.internal:5432/postgis_db")
    s2 = Settings(database_url="postgres://user:pass@host:5432/db")
    s3 = Settings(database_url="postgresql+asyncpg://user:pass@host:5432/db")

    assert s1.database_url == "postgresql+asyncpg://user:pass@postgres.railway.internal:5432/postgis_db"
    assert s2.database_url == "postgresql+asyncpg://user:pass@host:5432/db"
    assert s3.database_url == "postgresql+asyncpg://user:pass@host:5432/db"


def test_alembic_sql_splitter_preserves_plpgsql_dollar_quoted_blocks() -> None:
    import importlib.util
    from pathlib import Path

    backend_root = Path(__file__).resolve().parents[1]
    mig_path = backend_root / "migrations" / "versions" / "20261209_0001_initial_postgis_schema.py"
    spec = importlib.util.spec_from_file_location("initial_mig", mig_path)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)

    schema_sql = (backend_root / "sql" / "schema_postgis.sql").read_text(encoding="utf-8")
    stmts = mod._split_sql_statements(schema_sql)

    fn_stmts = [s for s in stmts if "CREATE OR REPLACE FUNCTION set_updated_at" in s]
    assert len(fn_stmts) == 1
    assert fn_stmts[0].count("$$") == 2
    assert "NEW.updated_at = NOW();" in fn_stmts[0]
    assert any("CREATE OR REPLACE VIEW v_sector_density_metrics" in s for s in stmts)
