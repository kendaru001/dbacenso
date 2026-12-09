from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import secrets
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any
from uuid import uuid4

from geoalchemy2.shape import from_shape
from shapely.geometry import Polygon
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.api.v1.maps import get_static_maps_dir  # noqa: E402
from app.core.config import Settings, get_settings  # noqa: E402
from app.db.session import AsyncSessionLocal  # noqa: E402
from app.models.auth import InvitationToken  # noqa: E402
from app.models.campaign import Campaign, FieldGroup  # noqa: E402
from app.models.sector import MapBundle, Sector  # noqa: E402
from app.models.survey_template import SurveyTemplate  # noqa: E402
from app.schemas.admin import InegiImportRequest  # noqa: E402
from app.services.admin_service import compute_geometry_area_km2  # noqa: E402
from app.services.inegi_import_service import import_inegi_altamira_sectors  # noqa: E402

TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

DEFAULT_SURVEY_QUESTIONS: list[dict[str, Any]] = [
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


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


async def bootstrap_database(
    db: AsyncSession,
    settings: Settings,
    create_initial_token: bool = False,
    import_inegi: bool = False,
    prefer_local_snapshot: bool = True,
) -> dict[str, Any]:
    """Inicializa campaña, brigada, plantilla DBA, mapa base Altamira y opcionalmente sectores INEGI."""
    now = datetime.now(timezone.utc)
    created_resources: list[str] = []

    campaigns = list((await db.execute(select(Campaign))).scalars().all())
    campaign = next((c for c in campaigns if c.code == "DBA-2026-UR" or c.is_active), None)
    if campaign is None:
        campaign = Campaign(
            id=uuid4(),
            code="DBA-2026-UR",
            name="Censo DBA Urbano y Rural 2026",
            municipality=settings.service_area_name,
            starts_at=now,
            is_active=True,
        )
        db.add(campaign)
        created_resources.append("campaign")

    groups = list((await db.execute(select(FieldGroup))).scalars().all())
    group = next((g for g in groups if g.campaign_id == campaign.id), None)
    if group is None:
        group = FieldGroup(
            id=uuid4(),
            campaign_id=campaign.id,
            name="Brigada Altamira",
        )
        db.add(group)
        created_resources.append("group")

    templates = list((await db.execute(select(SurveyTemplate))).scalars().all())
    template = next(
        (t for t in templates if t.campaign_id == campaign.id and t.slug == "dba_urbano_rural"),
        None,
    )
    if template is None:
        schema_json = {"questions": DEFAULT_SURVEY_QUESTIONS}
        schema_sha = hashlib.sha256(
            json.dumps(schema_json, sort_keys=True, separators=(",", ":")).encode("utf-8")
        ).hexdigest()
        template = SurveyTemplate(
            id=uuid4(),
            campaign_id=campaign.id,
            slug="dba_urbano_rural",
            version=1,
            title="Avistamiento DBA Urbano y Rural",
            schema_sha256=schema_sha,
            schema_json=schema_json,
            is_active=True,
        )
        db.add(template)
        created_resources.append("template")

    bundle_id: str | None = None
    pmtiles_path = get_static_maps_dir() / "altamira_28003.pmtiles"
    if pmtiles_path.is_file():
        file_sha = _sha256_file(pmtiles_path)
        file_size = pmtiles_path.stat().st_size
        bundles = list((await db.execute(select(MapBundle))).scalars().all())
        bundle = next(
            (b for b in bundles if b.campaign_id == campaign.id and b.file_url.endswith("altamira_28003.pmtiles")),
            None,
        )
        if bundle is None:
            bundle = MapBundle(
                id=uuid4(),
                campaign_id=campaign.id,
                name="Altamira Base Vectorial (OSM)",
                format="pmtiles",
                file_url="/api/v1/maps/altamira_28003.pmtiles",
                file_size_bytes=file_size,
                sha256=file_sha,
                min_zoom=9,
                max_zoom=15,
                bounds_geom=from_shape(
                    Polygon([
                        (settings.service_area_min_lon, settings.service_area_min_lat),
                        (settings.service_area_max_lon, settings.service_area_min_lat),
                        (settings.service_area_max_lon, settings.service_area_max_lat),
                        (settings.service_area_min_lon, settings.service_area_max_lat),
                        (settings.service_area_min_lon, settings.service_area_min_lat),
                    ]),
                    srid=4326,
                ),
                version=1,
            )
            db.add(bundle)
            created_resources.append("map_bundle")
        elif bundle.sha256 != file_sha or bundle.file_size_bytes != file_size:
            bundle.sha256 = file_sha
            bundle.file_size_bytes = file_size
            bundle.version = int(bundle.version or 1) + 1
            created_resources.append("map_bundle_updated")
        bundle_id = str(bundle.id)

    initial_token_code: str | None = None
    if create_initial_token:
        tokens = list((await db.execute(select(InvitationToken))).scalars().all())
        active_tok = next(
            (t for t in tokens if t.campaign_id == campaign.id and t.revoked_at is None and t.used_count < t.max_uses),
            None,
        )
        if active_tok is None:
            existing_codes = {t.token_code for t in tokens}
            code = "".join(secrets.choice(TOKEN_ALPHABET) for _ in range(6))
            while code in existing_codes:
                code = "".join(secrets.choice(TOKEN_ALPHABET) for _ in range(6))
            tok = InvitationToken(
                id=uuid4(),
                campaign_id=campaign.id,
                group_id=group.id,
                token_code=code,
                label="Brigada Inicial Altamira",
                max_uses=25,
                used_count=0,
                expires_at=now + timedelta(days=30),
                created_by="bootstrap",
            )
            db.add(tok)
            initial_token_code = code
            created_resources.append("initial_token")

    await db.commit()

    inegi_summary: dict[str, Any] | None = None
    territorial_summary: dict[str, Any] | None = None
    if import_inegi:
        inegi_res = await import_inegi_altamira_sectors(
            db=db,
            settings=settings,
            payload=InegiImportRequest(
                scope="all",
                only_populated=False,
                create_packages=True,
                update_existing=True,
                prefer_local_snapshot=prefer_local_snapshot,
            ),
        )
        inegi_summary = inegi_res.model_dump(mode="json")
        campaign_sectors = [
            s
            for s in (await db.execute(select(Sector))).scalars().all()
            if s.campaign_id == campaign.id
        ]
        urban_sectors = 0
        rural_sectors = 0
        periurban_sectors = 0
        total_area_km2 = 0.0
        for sec in campaign_sectors:
            zone_val = sec.zone_type.value if hasattr(sec.zone_type, "value") else str(sec.zone_type)
            if zone_val == "urban":
                urban_sectors += 1
            elif zone_val == "rural":
                rural_sectors += 1
            elif zone_val == "periurban":
                periurban_sectors += 1
            total_area_km2 += compute_geometry_area_km2(sec.geom)
        territorial_summary = {
            "total_sectors": len(campaign_sectors),
            "urban_sectors": urban_sectors,
            "rural_sectors": rural_sectors,
            "periurban_sectors": periurban_sectors,
            "total_area_km2": round(total_area_km2, 4),
        }

    return {
        "campaign_id": str(campaign.id),
        "group_id": str(group.id),
        "template_id": str(template.id),
        "map_bundle_id": bundle_id,
        "created_resources": created_resources,
        "initial_token_code": initial_token_code,
        "inegi_imported": inegi_summary,
        "territorial_summary": territorial_summary,
    }


async def _run_cli(
    create_initial_token: bool,
    import_inegi: bool,
    prefer_local_snapshot: bool,
) -> None:
    settings = get_settings()
    async with AsyncSessionLocal() as db:
        summary = await bootstrap_database(
            db=db,
            settings=settings,
            create_initial_token=create_initial_token,
            import_inegi=import_inegi,
            prefer_local_snapshot=prefer_local_snapshot,
        )
    print(json.dumps(summary, ensure_ascii=False, indent=2))


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Inicializa campaña base, plantilla y mapa offline en PostgreSQL/PostGIS."
    )
    parser.add_argument(
        "--create-initial-token",
        action="store_true",
        help="Genera un token inicial de 6 caracteres para vincular dispositivos si no existe uno activo.",
    )
    parser.add_argument(
        "--import-inegi",
        action="store_true",
        help="Importa los 194 sectores oficiales de Altamira (INEGI 28003).",
    )
    parser.add_argument(
        "--refresh-live-inegi",
        action="store_true",
        help="Fuerza descarga en vivo desde WSCATGEO INEGI en lugar de usar el snapshot local.",
    )
    args = parser.parse_args()
    asyncio.run(
        _run_cli(
            args.create_initial_token,
            args.import_inegi,
            prefer_local_snapshot=not args.refresh_live_inegi,
        )
    )


if __name__ == "__main__":
    main()
