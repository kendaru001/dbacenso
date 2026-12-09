from __future__ import annotations

from datetime import datetime, timezone
from uuid import UUID

from sqlalchemy import or_, select
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import selectinload

from app.core.config import Settings
from app.models.auth import Device
from app.models.enums import PackageStatus
from app.models.sector import MapBundle, SurveyPackage
from app.models.survey_template import SurveyTemplate
from app.schemas.packages import (
    MapBundlePayload,
    PackagesDownloadResponse,
    SectorPayload,
    SurveyPackageItem,
    SurveyTemplatePayload,
)
from app.services.geo_utils import wkb_to_geojson


async def get_device_packages(
    db: AsyncSession,
    device: Device,
    known_package_ids: list[UUID],
    settings: Settings,
) -> PackagesDownloadResponse:
    now = datetime.now(timezone.utc)

    stmt = (
        select(SurveyPackage)
        .options(
            selectinload(SurveyPackage.sector),
            selectinload(SurveyPackage.template),
            selectinload(SurveyPackage.map_bundle),
            selectinload(SurveyPackage.campaign),
            selectinload(SurveyPackage.group),
        )
        .where(
            SurveyPackage.group_id == device.group_id,
            SurveyPackage.campaign_id == device.campaign_id,
            SurveyPackage.status == PackageStatus.ACTIVE,
            or_(
                SurveyPackage.available_until.is_(None),
                SurveyPackage.available_until > now,
            ),
        )
        .order_by(SurveyPackage.available_from.asc(), SurveyPackage.name.asc())
    )
    result = await db.execute(stmt)
    active_packages = list(result.scalars().all())

    active_ids = {pkg.id for pkg in active_packages}
    revoked_package_ids = [pid for pid in known_package_ids if pid not in active_ids]

    templates_by_id: dict[UUID, SurveyTemplate] = {}
    bundles_by_id: dict[UUID, MapBundle] = {}
    package_items: list[SurveyPackageItem] = []

    campaign_name = ""
    group_name = ""

    for pkg in active_packages:
        if not campaign_name and pkg.campaign is not None:
            campaign_name = pkg.campaign.name
        if not group_name and pkg.group is not None:
            group_name = pkg.group.name

        templates_by_id[pkg.template.id] = pkg.template
        if pkg.map_bundle is not None:
            bundles_by_id[pkg.map_bundle.id] = pkg.map_bundle

        sector = pkg.sector
        package_items.append(
            SurveyPackageItem(
                id=pkg.id,
                name=pkg.name,
                package_version=pkg.package_version,
                can_repeat=pkg.can_repeat,
                available_from=pkg.available_from,
                available_until=pkg.available_until,
                template_id=pkg.template_id,
                map_bundle_id=pkg.map_bundle_id,
                sector=SectorPayload.model_validate(
                    {
                        "id": sector.id,
                        "code": sector.code,
                        "name": sector.name,
                        "zone_type": sector.zone_type.value,
                        "locality": sector.locality,
                        "geom": wkb_to_geojson(sector.geom),
                        "route_buffer_m": sector.route_buffer_m,
                        "gps_min_interval_s": sector.gps_min_interval_s,
                        "gps_min_distance_m": sector.gps_min_distance_m,
                        "require_manual_pin": sector.require_manual_pin,
                        "max_sighting_distance_m": sector.max_sighting_distance_m,
                    }
                ),
            )
        )

    if not campaign_name or not group_name:
        await db.refresh(device, attribute_names=["campaign", "group"])
        campaign_name = device.campaign.name
        group_name = device.group.name

    templates_out = [
        SurveyTemplatePayload.model_validate(
            {
                "id": tpl.id,
                "slug": tpl.slug,
                "version": tpl.version,
                "title": tpl.title,
                "schema_sha256": tpl.schema_sha256,
                "questions": tpl.schema_json.get("questions", []),
            }
        )
        for tpl in templates_by_id.values()
    ]

    bundles_out = [
        MapBundlePayload.model_validate(
            {
                "id": mb.id,
                "name": mb.name,
                "format": mb.format,
                "file_url": mb.file_url,
                "file_size_bytes": mb.file_size_bytes,
                "sha256": mb.sha256,
                "min_zoom": mb.min_zoom,
                "max_zoom": mb.max_zoom,
                "version": mb.version,
                "bounds": wkb_to_geojson(mb.bounds_geom),
            }
        )
        for mb in bundles_by_id.values()
    ]

    return PackagesDownloadResponse(
        server_time=now,
        min_supported_app_version=settings.min_supported_app_version,
        campaign_name=campaign_name,
        group_name=group_name,
        packages=package_items,
        revoked_package_ids=revoked_package_ids,
        templates=templates_out,
        map_bundles=bundles_out,
    )
