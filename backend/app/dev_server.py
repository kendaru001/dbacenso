from __future__ import annotations

import hashlib
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any
from uuid import UUID, uuid4

from geoalchemy2.shape import from_shape
from shapely.geometry import LineString, Point, Polygon
from sqlalchemy.dialects.postgresql.dml import Insert as PGInsert
from sqlalchemy.sql import Select
from sqlalchemy.sql.elements import TextClause

from app.api.v1.maps import get_static_maps_dir
from app.core.security import hash_device_token
from app.db.session import get_db
from app.main import create_app
from app.models.auth import Device, InvitationToken
from app.models.campaign import Campaign, FieldGroup
from app.models.enums import DeviceStatus, PackageStatus, SessionStatus, TravelMode, ZoneType
from app.models.sector import MapBundle, Sector, SurveyPackage
from app.models.survey_data import Observation, SurveySession
from app.models.survey_template import SurveyTemplate


class _DevResult:
    def __init__(self, rows: list[Any]) -> None:
        self._rows = rows

    def scalar_one_or_none(self) -> Any | None:
        return self._rows[0] if self._rows else None

    def scalars(self) -> _DevResult:
        return self

    def all(self) -> list[Any]:
        return self._rows


def _normalize_row(mapping: dict[Any, Any]) -> dict[str, Any]:
    return {
        (k.key if hasattr(k, "key") else str(k)): (v.value if hasattr(v, "value") else v)
        for k, v in mapping.items()
    }


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


class DevSeedDb:
    """Base en memoria con datos seed de Altamira para desarrollo móvil y Web GIS."""

    def __init__(self, seed: bool = True) -> None:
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
        if seed:
            self._seed()

    def _seed(self) -> None:
        now = datetime.now(timezone.utc)
        campaign_id = uuid4()
        group_id = uuid4()
        tpl_id = uuid4()
        urban_sector_id = uuid4()
        rural_sector_id = uuid4()
        peri_sector_id = uuid4()
        urban_pkg_id = uuid4()
        rural_pkg_id = uuid4()
        peri_pkg_id = uuid4()

        self.campaigns[campaign_id] = Campaign(
            id=campaign_id,
            code="DBA-2026-UR",
            name="Censo DBA Urbano y Rural 2026",
            municipality="Altamira, Tamaulipas",
            starts_at=now - timedelta(days=7),
            is_active=True,
        )
        self.groups[group_id] = FieldGroup(
            id=group_id,
            campaign_id=campaign_id,
            name="Brigada Piloto Altamira",
        )
        self.tokens["A7K9M2"] = InvitationToken(
            id=uuid4(),
            campaign_id=campaign_id,
            group_id=group_id,
            token_code="A7K9M2",
            label="Token piloto móvil",
            max_uses=20,
            used_count=1,
            expires_at=now + timedelta(days=30),
            revoked_at=None,
            created_by="dev_seed",
            created_at=now - timedelta(days=2),
        )

        # Mapa base .pmtiles offline de Altamira si ya fue extraído
        bundle_id: UUID | None = None
        pmtiles_path = get_static_maps_dir() / "altamira_28003.pmtiles"
        if pmtiles_path.is_file():
            bundle_id = uuid4()
            self.bundles[bundle_id] = MapBundle(
                id=bundle_id,
                campaign_id=campaign_id,
                name="Altamira Base Vectorial (OSM)",
                format="pmtiles",
                file_url="/api/v1/maps/altamira_28003.pmtiles",
                file_size_bytes=pmtiles_path.stat().st_size,
                sha256=_sha256_file(pmtiles_path),
                min_zoom=9,
                max_zoom=15,
                bounds_geom=from_shape(
                    Polygon([
                        (-98.45, 22.30),
                        (-97.80, 22.30),
                        (-97.80, 22.95),
                        (-98.45, 22.95),
                        (-98.45, 22.30),
                    ]),
                    srid=4326,
                ),
                version=1,
            )

        self.templates[tpl_id] = SurveyTemplate(
            id=tpl_id,
            campaign_id=campaign_id,
            slug="dba_urbano_rural",
            version=1,
            title="Avistamiento DBA Urbano y Rural",
            schema_sha256="e" * 64,
            is_active=True,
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
                            {"value": "dog", "label": "Perro", "icon_key": "ic_dog", "color_hex": "#2E7D32"},
                            {"value": "cat", "label": "Gato", "icon_key": "ic_cat", "color_hex": "#1565C0"},
                        ],
                    },
                    {
                        "id": "age_group",
                        "order": 2,
                        "title": "Etapa de vida",
                        "type": "single_choice",
                        "auto_advance": True,
                        "visible_if": "species in ['dog', 'cat']",
                        "required_if": "true",
                        "options": [
                            {"value": "adult", "label": "Adulto", "icon_key": "ic_adult"},
                            {"value": "juvenile", "label": "Cachorro", "icon_key": "ic_puppy"},
                        ],
                    },
                    {
                        "id": "sex_repro",
                        "order": 3,
                        "title": "Sexo y estado reproductivo",
                        "type": "single_choice",
                        "auto_advance": True,
                        "visible_if": "age_group == 'adult'",
                        "required_if": "age_group == 'adult'",
                        "options": [
                            {"value": "male", "label": "Macho", "icon_key": "ic_male"},
                            {"value": "female", "label": "Hembra", "icon_key": "ic_female"},
                            {"value": "female_lactating", "label": "Lactando / Gestante", "icon_key": "ic_lactating"},
                            {"value": "unknown", "label": "No visible", "icon_key": "ic_unknown"},
                        ],
                    },
                    {
                        "id": "body_condition",
                        "order": 4,
                        "title": "Condición corporal",
                        "type": "single_choice",
                        "auto_advance": True,
                        "visible_if": "species in ['dog', 'cat']",
                        "required_if": "true",
                        "options": [
                            {"value": "thin", "label": "Delgado", "icon_key": "ic_dog"},
                            {"value": "normal", "label": "Normal", "icon_key": "ic_check"},
                            {"value": "overweight", "label": "Sobrepeso", "icon_key": "ic_dog"},
                        ],
                    },
                    {
                        "id": "indicators",
                        "order": 5,
                        "title": "Indicadores visuales",
                        "type": "multi_choice",
                        "auto_advance": False,
                        "visible_if": "species in ['dog', 'cat']",
                        "required_if": "false",
                        "options": [
                            {"value": "collar", "label": "Tiene collar", "icon_key": "ic_collar"},
                            {"value": "ear_tip", "label": "Muesca oreja (TNR)", "icon_key": "ic_ear_tip"},
                            {"value": "skin_lesion", "label": "Lesión / sarna", "icon_key": "ic_lesion"},
                        ],
                    },
                ]
            },
        )

        self.sectors[urban_sector_id] = Sector(
            id=urban_sector_id,
            campaign_id=campaign_id,
            code="URB-01",
            name="Colonia Centro - Altamira",
            zone_type=ZoneType.URBAN,
            locality="Altamira Centro",
            geom=from_shape(
                Polygon([
                    (-97.9430, 22.3910),
                    (-97.9325, 22.3910),
                    (-97.9325, 22.3995),
                    (-97.9430, 22.3995),
                    (-97.9430, 22.3910),
                ]),
                srid=4326,
            ),
            route_buffer_m=30.0,
            gps_min_interval_s=3,
            gps_min_distance_m=4.0,
            require_manual_pin=False,
            max_sighting_distance_m=100.0,
        )

        self.sectors[peri_sector_id] = Sector(
            id=peri_sector_id,
            campaign_id=campaign_id,
            code="PER-03",
            name="Monte Alto - Tampico-Mante",
            zone_type=ZoneType.PERIURBAN,
            locality="Monte Alto",
            geom=from_shape(
                Polygon([
                    (-97.9620, 22.3710),
                    (-97.9510, 22.3710),
                    (-97.9510, 22.3805),
                    (-97.9620, 22.3805),
                    (-97.9620, 22.3710),
                ]),
                srid=4326,
            ),
            route_buffer_m=35.0,
            gps_min_interval_s=3,
            gps_min_distance_m=5.0,
            require_manual_pin=False,
            max_sighting_distance_m=120.0,
        )

        self.sectors[rural_sector_id] = Sector(
            id=rural_sector_id,
            campaign_id=campaign_id,
            code="RUR-07",
            name="Ruta Rural Ejido Santa Elena",
            zone_type=ZoneType.RURAL,
            locality="Ejido Santa Elena",
            geom=from_shape(
                LineString([
                    (-97.9810, 22.4210),
                    (-97.9750, 22.4265),
                ]),
                srid=4326,
            ),
            route_buffer_m=40.0,
            gps_min_interval_s=5,
            gps_min_distance_m=8.0,
            require_manual_pin=True,
            max_sighting_distance_m=150.0,
        )

        self.packages[urban_pkg_id] = SurveyPackage(
            id=urban_pkg_id,
            campaign_id=campaign_id,
            group_id=group_id,
            sector_id=urban_sector_id,
            template_id=tpl_id,
            map_bundle_id=bundle_id,
            name="Colonia Centro - Altamira",
            can_repeat=True,
            status=PackageStatus.ACTIVE,
            available_from=now - timedelta(days=5),
            available_until=now + timedelta(days=30),
            package_version=1,
        )

        self.packages[peri_pkg_id] = SurveyPackage(
            id=peri_pkg_id,
            campaign_id=campaign_id,
            group_id=group_id,
            sector_id=peri_sector_id,
            template_id=tpl_id,
            map_bundle_id=bundle_id,
            name="Monte Alto - Tampico-Mante",
            can_repeat=True,
            status=PackageStatus.ACTIVE,
            available_from=now - timedelta(days=5),
            available_until=now + timedelta(days=30),
            package_version=1,
        )

        self.packages[rural_pkg_id] = SurveyPackage(
            id=rural_pkg_id,
            campaign_id=campaign_id,
            group_id=group_id,
            sector_id=rural_sector_id,
            template_id=tpl_id,
            map_bundle_id=bundle_id,
            name="Ruta Rural Ejido Santa Elena",
            can_repeat=True,
            status=PackageStatus.ACTIVE,
            available_from=now - timedelta(days=5),
            available_until=None,
            package_version=1,
        )

        # Datos de muestreo piloto en Altamira para visualización inmediata en Panel Web GIS
        demo_device_id = uuid4()
        self.devices[demo_device_id] = Device(
            id=demo_device_id,
            campaign_id=campaign_id,
            group_id=group_id,
            invitation_token_id=self.tokens["A7K9M2"].id,
            brigadista_name="Brigadista Piloto (Altamira)",
            token_hash=hash_device_token("demo_seed_altamira_token_readonly_0001"),
            token_prefix="demoseed",
            device_model="Xiaomi Redmi 14C",
            os_name="Android",
            os_version="14",
            app_version="1.0.0",
            status=DeviceStatus.ACTIVE,
            registered_at=now - timedelta(days=2),
            last_sync_at=now - timedelta(hours=3),
        )

        s1_id = uuid4()
        self.sessions[s1_id] = SurveySession(
            session_id=s1_id,
            package_id=urban_pkg_id,
            device_id=demo_device_id,
            template_id=tpl_id,
            sector_id=urban_sector_id,
            travel_mode=TravelMode.WALKING,
            weather_code="clear",
            started_at=now - timedelta(hours=5),
            ended_at=now - timedelta(hours=4, minutes=15),
            notes="Barrido matutino alrededor de Plaza Constitución Altamira",
            track_geom=from_shape(
                LineString([
                    (-97.9408, 22.3930),
                    (-97.9390, 22.3932),
                    (-97.9374, 22.3948),
                    (-97.9355, 22.3962),
                    (-97.9338, 22.3976),
                ]),
                srid=4326,
            ),
            track_distance_m=1420.0,
            on_route_ratio=0.96,
            observation_count=6,
            status=SessionStatus.COMPLETED,
            client_app_version="1.0.0",
            synced_at=now - timedelta(hours=4),
        )

        s2_id = uuid4()
        self.sessions[s2_id] = SurveySession(
            session_id=s2_id,
            package_id=rural_pkg_id,
            device_id=demo_device_id,
            template_id=tpl_id,
            sector_id=rural_sector_id,
            travel_mode=TravelMode.WALKING,
            weather_code="cloudy",
            started_at=now - timedelta(hours=3, minutes=30),
            ended_at=now - timedelta(hours=2, minutes=50),
            notes="Recorrido por acceso principal a Ejido Santa Elena",
            track_geom=from_shape(
                LineString([
                    (-97.9808, 22.4212),
                    (-97.9791, 22.4229),
                    (-97.9773, 22.4246),
                    (-97.9752, 22.4264),
                ]),
                srid=4326,
            ),
            track_distance_m=890.0,
            on_route_ratio=0.92,
            observation_count=4,
            status=SessionStatus.COMPLETED,
            client_app_version="1.0.0",
            synced_at=now - timedelta(hours=2),
        )

        seed_obs = [
            (s1_id, -97.9402, 22.3931, {"species": "dog", "age_group": "adult", "sex_repro": "male", "body_condition": "normal", "indicators": ["collar"]}, 1, "Perro con collar en esquina", 280),
            (s1_id, -97.9389, 22.3935, {"species": "dog", "age_group": "adult", "sex_repro": "female", "body_condition": "thin", "indicators": []}, 2, "Dos perros junto a mercado", 274),
            (s1_id, -97.9372, 22.3949, {"species": "cat", "age_group": "adult", "sex_repro": "female", "body_condition": "normal", "indicators": ["ear_tip"]}, 1, "Gata con muesca TNR", 268),
            (s1_id, -97.9361, 22.3958, {"species": "dog", "age_group": "juvenile", "body_condition": "normal", "indicators": []}, 1, "Cachorro frente a escuela", 262),
            (s1_id, -97.9349, 22.3965, {"species": "cat", "age_group": "adult", "sex_repro": "unknown", "body_condition": "thin", "indicators": ["ear_tip", "skin_lesion"]}, 1, "Gato con lesión en oreja", 258),
            (s1_id, -97.9339, 22.3975, {"species": "dog", "age_group": "adult", "sex_repro": "female_lactating", "body_condition": "thin", "indicators": []}, 1, "Hembra lactando", 252),
            (s2_id, -97.9804, 22.4216, {"species": "dog", "age_group": "adult", "sex_repro": "male", "body_condition": "normal", "indicators": ["collar"]}, 1, "Perro en predio ejidal", 205),
            (s2_id, -97.9788, 22.4231, {"species": "dog", "age_group": "adult", "sex_repro": "male", "body_condition": "thin", "indicators": ["skin_lesion"]}, 2, "Dos perros en camino rural", 195),
            (s2_id, -97.9771, 22.4247, {"species": "cat", "age_group": "adult", "sex_repro": "female", "body_condition": "normal", "indicators": ["ear_tip"]}, 1, "Gata esterilizada", 185),
            (s2_id, -97.9756, 22.4261, {"species": "dog", "age_group": "adult", "sex_repro": "unknown", "body_condition": "normal", "indicators": ["collar"]}, 1, "Avistamiento a 35m pin manual", 178),
        ]
        for sid, lon, lat, ans, cnt, notes, mins_ago in seed_obs:
            oid = uuid4()
            self.observations[oid] = {
                "obs_id": oid,
                "session_id": sid,
                "geom": from_shape(Point(lon, lat), srid=4326),
                "observer_geom": from_shape(Point(lon, lat), srid=4326),
                "accuracy_m": 6.0,
                "answers": ans,
                "animal_count": cnt,
                "notes": notes,
                "is_deleted": False,
                "recorded_at": now - timedelta(minutes=mins_ago),
            }

    def add(self, obj: Any) -> None:
        if isinstance(obj, Campaign):
            if obj.id is None:
                obj.id = uuid4()
            self.campaigns[obj.id] = obj
        elif isinstance(obj, FieldGroup):
            if obj.id is None:
                obj.id = uuid4()
            self.groups[obj.id] = obj
        elif isinstance(obj, SurveyTemplate):
            if obj.id is None:
                obj.id = uuid4()
            self.templates[obj.id] = obj
        elif isinstance(obj, MapBundle):
            if obj.id is None:
                obj.id = uuid4()
            self.bundles[obj.id] = obj
        elif isinstance(obj, Device):
            if obj.id is None:
                obj.id = uuid4()
            self.devices[obj.id] = obj
        elif isinstance(obj, Sector):
            if obj.id is None:
                obj.id = uuid4()
            self.sectors[obj.id] = obj
        elif isinstance(obj, SurveyPackage):
            if obj.id is None:
                obj.id = uuid4()
            self.packages[obj.id] = obj
        elif isinstance(obj, InvitationToken):
            if obj.id is None:
                obj.id = uuid4()
            self.tokens[obj.token_code] = obj

    async def delete(self, obj: Any) -> None:
        if isinstance(obj, Sector):
            self.sectors.pop(obj.id, None)
        elif isinstance(obj, SurveyPackage):
            self.packages.pop(obj.id, None)
        elif isinstance(obj, SurveySession):
            sid = obj.session_id
            self.sessions.pop(sid, None)
            for oid in [k for k, v in self.observations.items() if v.get("session_id") == sid]:
                self.observations.pop(oid, None)
            for tp_key in [k for k in self.track_points if k[0] == sid]:
                self.track_points.pop(tp_key, None)
        elif isinstance(obj, InvitationToken):
            self.tokens.pop(obj.token_code, None)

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

    async def execute(self, stmt: Any) -> _DevResult:
        if isinstance(stmt, TextClause):
            return _DevResult([1])

        if isinstance(stmt, PGInsert):
            table_name = stmt.table.name
            raw_rows: list[dict[str, Any]] = []
            if stmt._multi_values:
                for batch in stmt._multi_values:
                    for item in batch:
                        raw_rows.append(_normalize_row(item))
            elif stmt._values:
                raw_rows.append(_normalize_row(stmt._values))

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
                return _DevResult([])

            if table_name == "track_points":
                inserted_seqs: list[int] = []
                for row in raw_rows:
                    key = (row["session_id"], row["seq_num"])
                    if key not in self.track_points:
                        self.track_points[key] = row
                        inserted_seqs.append(row["seq_num"])
                return _DevResult(inserted_seqs)

            if table_name == "observations":
                inserted_ids: list[UUID] = []
                for row in raw_rows:
                    oid = row["obs_id"]
                    if oid not in self.observations:
                        self.observations[oid] = row
                        inserted_ids.append(oid)
                return _DevResult(inserted_ids)

            raise AssertionError(f"Unhandled PGInsert table: {table_name}")

        if isinstance(stmt, Select):
            entity = stmt.column_descriptions[0]["entity"]
            filters = self._extract_eq_filters(stmt)

            if entity is Campaign:
                return _DevResult(list(self.campaigns.values()))

            if entity is FieldGroup:
                return _DevResult(list(self.groups.values()))

            if entity is SurveyTemplate:
                return _DevResult(list(self.templates.values()))

            if entity is MapBundle:
                return _DevResult(list(self.bundles.values()))

            if entity is Sector:
                if "id" in filters:
                    sec = self.sectors.get(filters["id"])
                    return _DevResult([sec] if sec is not None else [])
                return _DevResult(list(self.sectors.values()))

            if entity is InvitationToken:
                if "token_code" in filters:
                    code = filters.get("token_code")
                    tok = self.tokens.get(code)
                    if tok is not None:
                        tok.campaign = self.campaigns[tok.campaign_id]
                        tok.group = self.groups[tok.group_id]
                        return _DevResult([tok])
                    return _DevResult([])
                return _DevResult(list(self.tokens.values()))

            if entity is Device:
                if "token_hash" in filters:
                    thash = filters.get("token_hash")
                    matches = [d for d in self.devices.values() if d.token_hash == thash]
                    return _DevResult(matches)
                return _DevResult(list(self.devices.values()))

            if entity is SurveyPackage:
                if "id" in filters:
                    pkg = self.packages.get(filters["id"])
                    return _DevResult([pkg] if pkg is not None else [])
                if "group_id" in filters and "campaign_id" in filters:
                    group_id = filters["group_id"]
                    campaign_id = filters["campaign_id"]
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
                    return _DevResult(matches)
                return _DevResult(list(self.packages.values()))

            if entity is SurveySession:
                if "session_id" in filters:
                    sid = filters.get("session_id")
                    sess = self.sessions.get(sid)
                    return _DevResult([sess] if sess is not None else [])
                return _DevResult(list(self.sessions.values()))

            if entity is Observation:
                return _DevResult(list(self.observations.values()))

        raise AssertionError(f"Unhandled statement in DevSeedDb: {stmt}")


_dev_db = DevSeedDb()


def create_dev_app():
    application = create_app()

    async def override_get_db():
        yield _dev_db

    application.dependency_overrides[get_db] = override_get_db

    @application.get("/dev/summary", tags=["dev"])
    async def dev_summary() -> dict[str, Any]:
        return {
            "mode": "dev-seed-in-memory",
            "seed_invitation_token": "A7K9M2",
            "map_bundles": [
                {
                    "id": str(b.id),
                    "name": b.name,
                    "format": b.format,
                    "file_url": b.file_url,
                    "file_size_bytes": b.file_size_bytes,
                    "sha256": b.sha256,
                }
                for b in _dev_db.bundles.values()
            ],
            "devices_registered": [
                {
                    "device_id": str(d.id),
                    "brigadista_name": d.brigadista_name,
                    "device_model": d.device_model,
                    "registered_at": d.registered_at.isoformat() if d.registered_at else None,
                    "last_sync_at": d.last_sync_at.isoformat() if d.last_sync_at else None,
                }
                for d in _dev_db.devices.values()
            ],
            "packages_count": len(_dev_db.packages),
            "sessions_synced": [
                {
                    "session_id": str(s.session_id),
                    "sector_id": str(s.sector_id),
                    "travel_mode": s.travel_mode.value if hasattr(s.travel_mode, "value") else str(s.travel_mode),
                    "track_distance_m": s.track_distance_m,
                    "on_route_ratio": s.on_route_ratio,
                    "observation_count": s.observation_count,
                    "synced_at": s.synced_at.isoformat() if s.synced_at else None,
                }
                for s in _dev_db.sessions.values()
            ],
            "track_points_count": len(_dev_db.track_points),
            "observations_count": len(_dev_db.observations),
        }

    return application


dev_app = create_dev_app()
