from __future__ import annotations

import gzip
import json
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from typing import Any
from uuid import UUID, uuid4

import httpx
import pytest
from geoalchemy2.shape import from_shape
from shapely.geometry import LineString, Polygon
from sqlalchemy.dialects.postgresql.dml import Insert as PGInsert
from sqlalchemy.sql import Select

from app.core.security import hash_device_token
from app.db.session import get_db
from app.main import create_app
from app.models.auth import Device, InvitationToken
from app.models.campaign import Campaign, FieldGroup
from app.models.enums import DeviceStatus, PackageStatus, SessionStatus, ZoneType
from app.models.sector import MapBundle, Sector, SurveyPackage
from app.models.survey_data import Observation, SurveySession, TrackPoint
from app.models.survey_template import SurveyTemplate


class _FakeResult:
    def __init__(self, rows: list[Any]) -> None:
        self._rows = rows

    def scalar_one_or_none(self) -> Any | None:
        return self._rows[0] if self._rows else None

    def scalars(self) -> _FakeResult:
        return self

    def all(self) -> list[Any]:
        return self._rows


class InMemoryPostGISDb:
    """Simulador transaccional de AsyncSession para pruebas ASGI sin PostgreSQL externo."""

    def __init__(self) -> None:
        self.campaigns: dict[UUID, Campaign] = {}
        self.groups: dict[UUID, FieldGroup] = {}
        self.tokens: dict[str, InvitationToken] = {}
        self.devices: dict[UUID, Device] = {}
        self.templates: dict[UUID, SurveyTemplate] = {}
        self.bundles: dict[UUID, MapBundle] = {}
        self.sectors: dict[UUID, Sector] = {}
        self.packages: dict[UUID, SurveyPackage] = {}
        self.sessions: dict[UUID, SurveySession] = {}
        self.track_points: dict[tuple[UUID, int], dict[str, Any]] = {}
        self.observations: dict[UUID, dict[str, Any]] = {}

    def add(self, obj: Any) -> None:
        if isinstance(obj, Device):
            if obj.id is None:
                obj.id = uuid4()
            self.devices[obj.id] = obj

    async def commit(self) -> None:
        return None

    async def refresh(self, obj: Any, attribute_names: list[str] | None = None) -> None:
        if isinstance(obj, Device) and attribute_names:
            obj.campaign = self.campaigns[obj.campaign_id]
            obj.group = self.groups[obj.group_id]

    @asynccontextmanager
    async def begin_nested(self):
        yield

    @staticmethod
    def _extract_eq_filters(stmt: Select[Any]) -> dict[str, Any]:
        filters: dict[str, Any] = {}
        for criterion in stmt._where_criteria:
            left = getattr(criterion, "left", None)
            right = getattr(criterion, "right", None)
            if left is not None and right is not None and hasattr(left, "name"):
                val = getattr(right, "value", None)
                if val is not None:
                    filters[left.name] = val
        return filters

    async def execute(self, stmt: Any) -> _FakeResult:
        if isinstance(stmt, PGInsert):
            table_name = stmt.table.name
            params = stmt.compile().params
            # Multi-row insert compiles parameter lists or numbered keys; inspect _multi_values / _values
            raw_rows: list[dict[str, Any]] = []
            if stmt._multi_values:
                for batch in stmt._multi_values:
                    for item in batch:
                        raw_rows.append(
                            {
                                (k.key if hasattr(k, "key") else str(k)): (
                                    v.value if hasattr(v, "value") else v
                                )
                                for k, v in item.items()
                            }
                        )
            elif stmt._values:
                raw_rows.append(
                    {
                        (k.key if hasattr(k, "key") else str(k)): (
                            v.value if hasattr(v, "value") else v
                        )
                        for k, v in stmt._values.items()
                    }
                )

            if table_name == "survey_sessions":
                row = raw_rows[0]
                sid = row["session_id"]
                if sid not in self.sessions:
                    self.sessions[sid] = SurveySession(
                        session_id=sid,
                        package_id=row["package_id"],
                        device_id=row["device_id"],
                        template_id=row["template_id"],
                        sector_id=row["sector_id"],
                        travel_mode=row["travel_mode"],
                        weather_code=row["weather_code"],
                        started_at=row["started_at"],
                        ended_at=row["ended_at"],
                        notes=row["notes"],
                        track_geom=row["track_geom"],
                        track_distance_m=row["track_distance_m"],
                        on_route_ratio=row["on_route_ratio"],
                        observation_count=row["observation_count"],
                        status=row["status"],
                        client_app_version=row["client_app_version"],
                        synced_at=row["synced_at"],
                    )
                return _FakeResult([])

            if table_name == "track_points":
                inserted_seqs: list[int] = []
                for row in raw_rows:
                    key = (row["session_id"], row["seq_num"])
                    if key not in self.track_points:
                        self.track_points[key] = row
                        inserted_seqs.append(row["seq_num"])
                return _FakeResult(inserted_seqs)

            if table_name == "observations":
                inserted_ids: list[UUID] = []
                for row in raw_rows:
                    oid = row["obs_id"]
                    if oid not in self.observations:
                        self.observations[oid] = row
                        inserted_ids.append(oid)
                return _FakeResult(inserted_ids)

            raise AssertionError(f"Unhandled PGInsert table: {table_name}, params={params}")

        if isinstance(stmt, Select):
            entity = stmt.column_descriptions[0]["entity"]
            filters = self._extract_eq_filters(stmt)

            if entity is InvitationToken:
                code = filters.get("token_code")
                tok = self.tokens.get(code)
                if tok is not None:
                    tok.campaign = self.campaigns[tok.campaign_id]
                    tok.group = self.groups[tok.group_id]
                    return _FakeResult([tok])
                return _FakeResult([])

            if entity is Device:
                thash = filters.get("token_hash")
                matches = [d for d in self.devices.values() if d.token_hash == thash]
                return _FakeResult(matches)

            if entity is SurveyPackage:
                if "id" in filters:
                    pkg = self.packages.get(filters["id"])
                    return _FakeResult([pkg] if pkg is not None else [])
                group_id = filters.get("group_id")
                campaign_id = filters.get("campaign_id")
                now = datetime.now(timezone.utc)
                matches = []
                for pkg in self.packages.values():
                    if pkg.group_id == group_id and pkg.campaign_id == campaign_id and pkg.status == PackageStatus.ACTIVE:
                        if pkg.available_until is None or pkg.available_until > now:
                            pkg.sector = self.sectors[pkg.sector_id]
                            pkg.template = self.templates[pkg.template_id]
                            pkg.map_bundle = self.bundles.get(pkg.map_bundle_id) if pkg.map_bundle_id else None
                            pkg.campaign = self.campaigns[pkg.campaign_id]
                            pkg.group = self.groups[pkg.group_id]
                            matches.append(pkg)
                return _FakeResult(matches)

            if entity is SurveySession:
                sid = filters.get("session_id")
                sess = self.sessions.get(sid)
                return _FakeResult([sess] if sess is not None else [])

        raise AssertionError(f"Unhandled statement in fake DB: {stmt}")


def _seed_db() -> tuple[InMemoryPostGISDb, dict[str, Any]]:
    db = InMemoryPostGISDb()
    now = datetime.now(timezone.utc)

    campaign_id = uuid4()
    group_id = uuid4()
    other_group_id = uuid4()
    tpl_id = uuid4()
    bundle_id = uuid4()
    urban_sector_id = uuid4()
    rural_sector_id = uuid4()
    urban_pkg_id = uuid4()
    rural_pkg_id = uuid4()
    unassigned_pkg_id = uuid4()

    db.campaigns[campaign_id] = Campaign(
        id=campaign_id,
        code="DBA-2026-UR",
        name="Censo DBA Urbano y Rural 2026",
        municipality="Altamira",
        starts_at=now - timedelta(days=5),
        is_active=True,
    )
    db.groups[group_id] = FieldGroup(id=group_id, campaign_id=campaign_id, name="Brigada Norte")
    db.groups[other_group_id] = FieldGroup(id=other_group_id, campaign_id=campaign_id, name="Brigada Sur")

    db.tokens["A7K9M2"] = InvitationToken(
        id=uuid4(),
        campaign_id=campaign_id,
        group_id=group_id,
        token_code="A7K9M2",
        max_uses=1,
        used_count=0,
        expires_at=now + timedelta(days=2),
        revoked_at=None,
        created_by="admin",
    )
    db.tokens["EXP123"] = InvitationToken(
        id=uuid4(),
        campaign_id=campaign_id,
        group_id=group_id,
        token_code="EXP123",
        max_uses=1,
        used_count=0,
        expires_at=now - timedelta(minutes=5),
        revoked_at=None,
        created_by="admin",
    )

    db.templates[tpl_id] = SurveyTemplate(
        id=tpl_id,
        campaign_id=campaign_id,
        slug="dba_urbano_rural",
        version=1,
        title="Avistamiento Canino / Felino",
        schema_sha256="e" * 64,
        schema_json={
            "questions": [
                {
                    "id": "species",
                    "order": 1,
                    "title": "Especie",
                    "type": "single_choice",
                    "auto_advance": True,
                    "visible_if": None,
                    "required_if": "true",
                    "options": [
                        {"value": "dog", "label": "Perro", "icon_key": "ic_dog"},
                        {"value": "cat", "label": "Gato", "icon_key": "ic_cat"},
                    ],
                }
            ]
        },
    )

    db.bundles[bundle_id] = MapBundle(
        id=bundle_id,
        campaign_id=campaign_id,
        name="Altamira Vectorial v1",
        format="pmtiles",
        file_url="https://cdn.dbacenso.local/maps/altamira.pmtiles",
        file_size_bytes=12345678,
        sha256="a" * 64,
        min_zoom=10,
        max_zoom=18,
        version=1,
        bounds_geom=from_shape(
            Polygon([(-98.05, 22.34), (-97.86, 22.34), (-97.86, 22.46), (-98.05, 22.46), (-98.05, 22.34)]),
            srid=4326,
        ),
    )

    db.sectors[urban_sector_id] = Sector(
        id=urban_sector_id,
        campaign_id=campaign_id,
        code="URB-01",
        name="Colonia Centro",
        zone_type=ZoneType.URBAN,
        locality="Colonia Centro",
        geom=from_shape(
            Polygon([(-97.9412, 22.3921), (-97.9350, 22.3921), (-97.9350, 22.3975), (-97.9412, 22.3975), (-97.9412, 22.3921)]),
            srid=4326,
        ),
        route_buffer_m=25.0,
        gps_min_interval_s=3,
        gps_min_distance_m=4.0,
        require_manual_pin=False,
        max_sighting_distance_m=100.0,
    )

    db.sectors[rural_sector_id] = Sector(
        id=rural_sector_id,
        campaign_id=campaign_id,
        code="RUR-07",
        name="Ejido Santa Elena",
        zone_type=ZoneType.RURAL,
        locality="Ejido Santa Elena",
        geom=from_shape(
            LineString([(-97.9810, 22.4210), (-97.9750, 22.4265)]),
            srid=4326,
        ),
        route_buffer_m=40.0,
        gps_min_interval_s=5,
        gps_min_distance_m=8.0,
        require_manual_pin=True,
        max_sighting_distance_m=150.0,
    )

    db.packages[urban_pkg_id] = SurveyPackage(
        id=urban_pkg_id,
        campaign_id=campaign_id,
        group_id=group_id,
        sector_id=urban_sector_id,
        template_id=tpl_id,
        map_bundle_id=bundle_id,
        name="Paquete Urbano Centro",
        can_repeat=True,
        status=PackageStatus.ACTIVE,
        available_from=now - timedelta(days=1),
        available_until=now + timedelta(days=10),
        package_version=1,
    )
    db.packages[rural_pkg_id] = SurveyPackage(
        id=rural_pkg_id,
        campaign_id=campaign_id,
        group_id=group_id,
        sector_id=rural_sector_id,
        template_id=tpl_id,
        map_bundle_id=bundle_id,
        name="Paquete Rural Santa Elena",
        can_repeat=True,
        status=PackageStatus.ACTIVE,
        available_from=now - timedelta(days=1),
        available_until=None,
        package_version=1,
    )
    db.packages[unassigned_pkg_id] = SurveyPackage(
        id=unassigned_pkg_id,
        campaign_id=campaign_id,
        group_id=other_group_id,
        sector_id=urban_sector_id,
        template_id=tpl_id,
        map_bundle_id=bundle_id,
        name="Paquete Otro Grupo",
        can_repeat=True,
        status=PackageStatus.ACTIVE,
        available_from=now - timedelta(days=1),
        available_until=None,
        package_version=1,
    )

    meta = {
        "campaign_id": campaign_id,
        "group_id": group_id,
        "tpl_id": tpl_id,
        "urban_sector_id": urban_sector_id,
        "urban_pkg_id": urban_pkg_id,
        "rural_pkg_id": rural_pkg_id,
        "unassigned_pkg_id": unassigned_pkg_id,
    }
    return db, meta


@pytest.mark.asyncio
async def test_health_and_openapi_routes() -> None:
    app = create_app()
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        health = await client.get("/health")
        assert health.status_code == 200
        assert health.json()["status"] == "ok"

        openapi = await client.get("/openapi.json")
        assert openapi.status_code == 200
        paths = openapi.json()["paths"]
        assert "/api/v1/auth/register" in paths
        assert "/api/v1/packages" in paths
        assert "/api/v1/surveys/sync" in paths


@pytest.mark.asyncio
async def test_full_phase2_flow_register_packages_and_gzip_idempotent_sync() -> None:
    db, meta = _seed_db()
    app = create_app()

    async def override_get_db():
        yield db

    app.dependency_overrides[get_db] = override_get_db

    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        # 1. Token inexistente -> 404
        r404 = await client.post(
            "/api/v1/auth/register",
            json={
                "invitation_token": "ZZZZ99",
                "brigadista_name": "Juan Pérez",
                "device_model": "Xiaomi Redmi 14C",
                "os_version": "14",
                "app_version": "1.0.0",
            },
        )
        assert r404.status_code == 404
        assert r404.json()["code"] == "INVITATION_TOKEN_NOT_FOUND"

        # 2. Token expirado -> 410
        r410 = await client.post(
            "/api/v1/auth/register",
            json={
                "invitation_token": "exp123",
                "brigadista_name": "Juan Pérez",
                "device_model": "Xiaomi Redmi 14C",
                "os_version": "14",
                "app_version": "1.0.0",
            },
        )
        assert r410.status_code == 410
        assert r410.json()["code"] == "INVITATION_TOKEN_EXPIRED"

        # 3. Registro exitoso -> 201 + token de 40 chars
        reg = await client.post(
            "/api/v1/auth/register",
            json={
                "invitation_token": "a7k9m2",
                "brigadista_name": "María López",
                "device_model": "Xiaomi Redmi 14C",
                "os_version": "14",
                "app_version": "1.0.0",
            },
        )
        assert reg.status_code == 201
        reg_data = reg.json()
        bearer = reg_data["device_token"]
        assert len(bearer) == 40
        device_id = UUID(reg_data["device_id"])

        # Reusar token de 1 solo uso -> 410
        reg_reuse = await client.post(
            "/api/v1/auth/register",
            json={
                "invitation_token": "A7K9M2",
                "brigadista_name": "Otra Persona",
                "device_model": "Pixel 8",
                "os_version": "15",
                "app_version": "1.0.0",
            },
        )
        assert reg_reuse.status_code == 410
        assert reg_reuse.json()["code"] == "INVITATION_TOKEN_EXHAUSTED"

        # 4. Descarga de paquetes (sin auth -> 401)
        unauth = await client.get("/api/v1/packages")
        assert unauth.status_code == 401

        stale_pkg_id = str(uuid4())
        pkgs = await client.get(
            f"/api/v1/packages?known_package_ids={meta['urban_pkg_id']},{stale_pkg_id}",
            headers={"Authorization": f"Bearer {bearer}"},
        )
        assert pkgs.status_code == 200
        pkgs_data = pkgs.json()
        assert len(pkgs_data["packages"]) == 2
        zone_types = {p["sector"]["zone_type"] for p in pkgs_data["packages"]}
        assert zone_types == {"urban", "rural"}
        assert pkgs_data["revoked_package_ids"] == [stale_pkg_id]
        assert len(pkgs_data["templates"]) == 1
        assert len(pkgs_data["map_bundles"]) == 1

        # 5. Sync masivo con GZIP (1 sesión válida + 1 de otro grupo rechazada)
        valid_session_id = str(uuid4())
        rejected_session_id = str(uuid4())
        obs_id = str(uuid4())

        sync_payload = {
            "batch_id": str(uuid4()),
            "sent_at": "2026-12-08T18:15:00Z",
            "sessions": [
                {
                    "session_id": valid_session_id,
                    "package_id": str(meta["urban_pkg_id"]),
                    "template_id": str(meta["tpl_id"]),
                    "sector_id": str(meta["urban_sector_id"]),
                    "travel_mode": "walking",
                    "weather_code": "clear",
                    "started_at": "2026-12-08T17:40:00Z",
                    "ended_at": "2026-12-08T18:10:00Z",
                    "notes": "Censo urbano completado",
                    "client_app_version": "1.0.0",
                    "track_points": [
                        {
                            "seq_num": 0,
                            "lat": 22.39301,
                            "lon": -97.93950,
                            "altitude_m": 12.4,
                            "accuracy_m": 4.2,
                            "speed_mps": 1.1,
                            "on_route": True,
                            "is_new_segment": True,
                            "recorded_at": "2026-12-08T17:40:03Z",
                        },
                        {
                            "seq_num": 1,
                            "lat": 22.39391,
                            "lon": -97.93950,
                            "altitude_m": 12.6,
                            "accuracy_m": 3.5,
                            "speed_mps": 1.2,
                            "on_route": True,
                            "is_new_segment": False,
                            "recorded_at": "2026-12-08T17:41:03Z",
                        },
                    ],
                    "observations": [
                        {
                            "obs_id": obs_id,
                            "lat": 22.39391,
                            "lon": -97.93950,
                            "observer_lat": 22.39391,
                            "observer_lon": -97.93950,
                            "accuracy_m": 3.5,
                            "answers": {"species": "dog"},
                            "animal_count": 2,
                            "is_deleted": False,
                            "recorded_at": "2026-12-08T17:41:10Z",
                        }
                    ],
                },
                {
                    "session_id": rejected_session_id,
                    "package_id": str(meta["unassigned_pkg_id"]),
                    "template_id": str(meta["tpl_id"]),
                    "sector_id": str(meta["urban_sector_id"]),
                    "travel_mode": "walking",
                    "started_at": "2026-12-08T17:40:00Z",
                    "ended_at": "2026-12-08T17:45:00Z",
                    "client_app_version": "1.0.0",
                    "track_points": [],
                    "observations": [],
                },
            ],
        }

        gz_body = gzip.compress(json.dumps(sync_payload).encode("utf-8"))
        sync_resp = await client.post(
            "/api/v1/surveys/sync",
            content=gz_body,
            headers={
                "Authorization": f"Bearer {bearer}",
                "Content-Type": "application/json",
                "Content-Encoding": "gzip",
            },
        )
        assert sync_resp.status_code == 200
        res_map = {r["session_id"]: r for r in sync_resp.json()["results"]}
        assert res_map[valid_session_id]["status"] == "accepted", res_map[valid_session_id]
        assert res_map[valid_session_id]["observations_inserted"] == 1
        assert res_map[valid_session_id]["track_points_inserted"] == 2
        assert 95.0 <= res_map[valid_session_id]["computed_distance_m"] <= 105.0
        assert res_map[rejected_session_id]["status"] == "rejected"
        assert res_map[rejected_session_id]["error_code"] == "PACKAGE_NOT_ASSIGNED"

        # 6. Reintento idempotente del mismo batch -> duplicate
        sync_retry = await client.post(
            "/api/v1/surveys/sync",
            content=gz_body,
            headers={
                "Authorization": f"Bearer {bearer}",
                "Content-Type": "application/json",
                "Content-Encoding": "gzip",
            },
        )
        assert sync_retry.status_code == 200
        retry_map = {r["session_id"]: r for r in sync_retry.json()["results"]}
        assert retry_map[valid_session_id]["status"] == "duplicate"
        assert retry_map[valid_session_id]["observations_duplicated"] == 1

        # 7. Conflicto de propiedad si otro dispositivo intenta subir el mismo session_id
        other_token = "X" * 40
        other_dev_id = uuid4()
        db.devices[other_dev_id] = Device(
            id=other_dev_id,
            campaign_id=meta["campaign_id"],
            group_id=meta["group_id"],
            brigadista_name="Otro Brigadista",
            token_hash=hash_device_token(other_token),
            token_prefix="XXXXXXXX",
            device_model="Pixel 8",
            os_name="Android",
            os_version="14",
            app_version="1.0.0",
            status=DeviceStatus.ACTIVE,
        )
        conflict_payload = {
            **sync_payload,
            "batch_id": str(uuid4()),
            "sessions": [sync_payload["sessions"][0]],
        }
        conflict_resp = await client.post(
            "/api/v1/surveys/sync",
            json=conflict_payload,
            headers={"Authorization": f"Bearer {other_token}"},
        )
        assert conflict_resp.status_code == 200
        assert conflict_resp.json()["results"][0]["status"] == "rejected"
        assert conflict_resp.json()["results"][0]["error_code"] == "SESSION_OWNERSHIP_CONFLICT"

        # 8. Dispositivo revocado -> 410 en /packages
        db.devices[device_id].status = DeviceStatus.REVOKED
        revoked_resp = await client.get(
            "/api/v1/packages",
            headers={"Authorization": f"Bearer {bearer}"},
        )
        assert revoked_resp.status_code == 410
        assert revoked_resp.json()["code"] == "DEVICE_REVOKED"
