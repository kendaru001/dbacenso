from __future__ import annotations

import httpx
import pytest
from sqlalchemy.exc import OperationalError

from app.core.config import Settings
from app.db.session import get_db
from app.dev_server import DevSeedDb
from app.main import create_app
from scripts.bootstrap_production_db import bootstrap_database
from scripts.generate_prod_env import build_production_env_dict, format_env_file


def test_generate_prod_env_builds_valid_fail_closed_config() -> None:
    env_map, plain_pw = build_production_env_dict(
        domain="https://censo.altamira.gob.mx/",
        admin_username="coord_altamira",
    )
    assert env_map["DOMAIN"] == "censo.altamira.gob.mx"
    assert env_map["APP_ENV"] == "production"
    assert env_map["ADMIN_ALLOW_DEV_BYPASS"] == "false"
    assert env_map["ADMIN_PASSWORD"] == ""
    assert env_map["ADMIN_PASSWORD_HASH"].startswith("pbkdf2_sha256$310000$")
    assert len(env_map["ADMIN_JWT_SECRET"]) >= 48
    assert env_map["CORS_ORIGINS"] == '["https://censo.altamira.gob.mx"]'
    assert len(plain_pw) >= 16

    rendered = format_env_file(env_map)
    assert "ADMIN_PASSWORD_HASH=pbkdf2_sha256$" in rendered

    parsed = Settings(
        app_env=env_map["APP_ENV"],
        database_url=env_map["DATABASE_URL"],
        cors_origins=["https://censo.altamira.gob.mx"],
        admin_username=env_map["ADMIN_USERNAME"],
        admin_password=env_map["ADMIN_PASSWORD"],
        admin_password_hash=env_map["ADMIN_PASSWORD_HASH"],
        admin_jwt_secret=env_map["ADMIN_JWT_SECRET"],
        admin_api_key=env_map["ADMIN_API_KEY"],
        admin_allow_dev_bypass=False,
    )
    parsed.validate_runtime_security()


@pytest.mark.asyncio
async def test_bootstrap_database_is_idempotent_on_empty_db() -> None:
    db = DevSeedDb(seed=False)
    settings = Settings()

    first = await bootstrap_database(db=db, settings=settings, create_initial_token=True)  # type: ignore[arg-type]
    assert {"campaign", "group", "template"}.issubset(set(first["created_resources"]))
    assert first["initial_token_code"] is not None
    assert len(first["initial_token_code"]) == 6
    assert len(db.campaigns) == 1
    assert len(db.groups) == 1
    assert len(db.templates) == 1
    assert len(db.tokens) == 1

    second = await bootstrap_database(db=db, settings=settings, create_initial_token=True)  # type: ignore[arg-type]
    assert second["created_resources"] == []
    assert second["initial_token_code"] is None
    assert second["campaign_id"] == first["campaign_id"]
    assert len(db.campaigns) == 1
    assert len(db.groups) == 1
    assert len(db.templates) == 1
    assert len(db.tokens) == 1


@pytest.mark.asyncio
async def test_health_ready_returns_200_and_503_when_db_unavailable() -> None:
    app = create_app()
    ok_db = DevSeedDb()

    async def override_ok():
        yield ok_db

    app.dependency_overrides[get_db] = override_ok
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        ok_resp = await client.get("/health/ready")
        assert ok_resp.status_code == 200
        assert ok_resp.json()["status"] == "ready"
        assert ok_resp.json()["database"] == "ok"

    class DownDb(DevSeedDb):
        async def execute(self, stmt):
            raise OperationalError("SELECT 1", {}, Exception("connection refused"))

    down_db = DownDb()

    async def override_down():
        yield down_db

    app.dependency_overrides[get_db] = override_down
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        fail_resp = await client.get("/health/ready")
        assert fail_resp.status_code == 503
        assert fail_resp.json()["code"] == "DATABASE_UNAVAILABLE"
