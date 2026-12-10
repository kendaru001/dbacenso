from __future__ import annotations

import re
from datetime import datetime, timezone
from typing import Any
from urllib.parse import quote
from uuid import UUID

from fastapi import APIRouter, Depends, Query, Request, Response, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.admin_auth import (
    AdminPrincipal,
    admin_token_revocations,
    authenticate_admin_login,
    create_admin_jwt,
    require_admin_role,
)
from app.core.config import Settings, get_settings
from app.core.exceptions import ApiException
from app.core.rate_limit import admin_account_lockout, admin_login_limiter, rate_limit_dependency
from app.db.session import get_db
from app.schemas.admin import (
    ActiveTemplateOut,
    AdminLoginRequest,
    AdminLoginResponse,
    AdminMeResponse,
    ColoniaReferenceOut,
    DashboardMapDataOut,
    DeviceOut,
    InegiImportRequest,
    SectorAnalyticsOut,
    SectorBulkConfigRequest,
    SectorBulkConfigResponse,
    SectorBulkGeoJsonImportRequest,
    SectorBulkImportResponse,
    SectorCreateRequest,
    SectorUpdateRequest,
    TokenCreateRequest,
    TokenOut,
)
from app.services.admin_service import (
    bulk_update_sector_config,
    create_invitation_token,
    create_sector_with_package,
    delete_sector,
    get_active_survey_template,
    get_dashboard_map_data,
    list_devices,
    list_tokens,
    revoke_invitation_token,
    update_sector,
)
from app.services.export_service import (
    build_excel_report_bytes,
    build_observations_geojson_bytes,
    build_qr_png_bytes,
    build_sectors_catalog_geojson_bytes,
)
from app.services.inegi_import_service import (
    import_inegi_altamira_sectors,
    import_sectors_from_geojson,
    load_altamira_colonia_reference,
)

router = APIRouter(prefix="/admin", tags=["admin"])


@router.post("/auth/login", response_model=AdminLoginResponse)
async def login_admin(
    payload: AdminLoginRequest,
    _rate_limit: None = Depends(rate_limit_dependency("admin_login", admin_login_limiter)),
    settings: Settings = Depends(get_settings),
) -> AdminLoginResponse:
    account_key = f"admin_user:{payload.username.strip().lower()}"
    admin_account_lockout.ensure_not_locked(account_key)
    try:
        principal = authenticate_admin_login(payload.username, payload.password, settings)
    except ApiException as exc:
        if exc.status_code == 401:
            admin_account_lockout.record_failure(account_key)
        raise

    admin_account_lockout.record_success(account_key)
    token = create_admin_jwt(
        subject=principal.subject,
        role=principal.role,
        secret_key=settings.admin_jwt_secret,
        ttl_seconds=settings.admin_jwt_ttl_seconds,
    )
    return AdminLoginResponse(
        access_token=token,
        expires_in=settings.admin_jwt_ttl_seconds,
        username=principal.subject,
        role=principal.role,
    )


@router.post("/auth/logout")
async def logout_admin(
    principal: AdminPrincipal = Depends(require_admin_role("viewer")),
) -> dict[str, Any]:
    if principal.jti:
        admin_token_revocations.revoke_jti(
            principal.jti,
            principal.exp or int(datetime.now(timezone.utc).timestamp()) + 3600,
        )
    return {"revoked": True, "username": principal.subject}


@router.post("/auth/revoke-all")
async def revoke_all_admin_sessions(
    _principal: AdminPrincipal = Depends(require_admin_role("coordinator")),
) -> dict[str, Any]:
    new_epoch = admin_token_revocations.revoke_all()
    return {"revoked_all": True, "session_epoch": new_epoch}


@router.get("/auth/me", response_model=AdminMeResponse)
async def get_admin_me(
    principal: AdminPrincipal = Depends(require_admin_role("viewer")),
) -> AdminMeResponse:
    return AdminMeResponse(
        username=principal.subject,
        role=principal.role,
        auth_method=principal.auth_method,
    )


@router.get("/map-data", response_model=DashboardMapDataOut)
async def fetch_dashboard_map_data(
    species: str | None = Query(default=None, description="Filtrar especie: dog | cat | all"),
    zone_type: str | None = Query(default=None, description="Filtrar zona: urban | rural | periurban"),
    sector_id: UUID | None = Query(default=None),
    date_from: datetime | None = Query(default=None),
    date_to: datetime | None = Query(default=None),
    indicator: str | None = Query(default=None, description="Filtrar condición: collar | sterilized | lesion"),
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> DashboardMapDataOut:
    return await get_dashboard_map_data(
        db=db,
        settings=settings,
        species=species,
        zone_type=zone_type,
        sector_id=sector_id,
        date_from=date_from,
        date_to=date_to,
        indicator=indicator,
    )


@router.get("/sectors", response_model=list[SectorAnalyticsOut])
async def fetch_sectors(
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> list[SectorAnalyticsOut]:
    data = await get_dashboard_map_data(db=db, settings=settings)
    return data.sectors


@router.get("/reference/colonias", response_model=list[ColoniaReferenceOut])
async def fetch_official_colonias_reference(
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
) -> list[ColoniaReferenceOut]:
    ref = load_altamira_colonia_reference()
    return [ColoniaReferenceOut(**item) for item in ref.get("official_colonias", [])]


@router.post("/sectors", response_model=SectorAnalyticsOut, status_code=status.HTTP_201_CREATED)
async def create_sector(
    payload: SectorCreateRequest,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> SectorAnalyticsOut:
    return await create_sector_with_package(db=db, payload=payload, settings=settings)


@router.post("/sectors/import-inegi", response_model=SectorBulkImportResponse)
async def import_sectors_inegi_altamira(
    payload: InegiImportRequest,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> SectorBulkImportResponse:
    return await import_inegi_altamira_sectors(db=db, settings=settings, payload=payload)


@router.post("/sectors/import-geojson", response_model=SectorBulkImportResponse)
async def import_sectors_geojson_collection(
    payload: SectorBulkGeoJsonImportRequest,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> SectorBulkImportResponse:
    return await import_sectors_from_geojson(db=db, settings=settings, payload=payload)


@router.get("/sectors/catalog-geojson")
async def export_sectors_catalog_geojson(
    zone_type: str | None = Query(default=None, description="Filtrar zona: urban | rural | periurban"),
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Response:
    data = await get_dashboard_map_data(db=db, settings=settings, zone_type=zone_type)
    geojson_bytes = build_sectors_catalog_geojson_bytes(data)
    return Response(
        content=geojson_bytes,
        media_type="application/geo+json",
        headers={
            "Content-Disposition": 'attachment; filename="dbacenso_altamira_sectores_qgis.geojson"',
        },
    )


@router.patch("/sectors/bulk-config", response_model=SectorBulkConfigResponse)
async def patch_sectors_bulk_config(
    payload: SectorBulkConfigRequest,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
) -> SectorBulkConfigResponse:
    return await bulk_update_sector_config(db=db, payload=payload)


@router.get("/template", response_model=ActiveTemplateOut)
async def fetch_active_template(
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
) -> ActiveTemplateOut:
    return await get_active_survey_template(db=db)


@router.patch("/sectors/{sector_id}", response_model=SectorAnalyticsOut)
async def patch_sector(
    sector_id: UUID,
    payload: SectorUpdateRequest,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> SectorAnalyticsOut:
    return await update_sector(db=db, sector_id=sector_id, payload=payload, settings=settings)


@router.delete("/sectors/{sector_id}", status_code=status.HTTP_204_NO_CONTENT)
async def remove_sector(
    sector_id: UUID,
    force: bool = Query(
        default=False,
        description="Si es true, elimina también los recorridos y avistamientos asociados.",
    ),
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
) -> Response:
    await delete_sector(db=db, sector_id=sector_id, force=force)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/tokens", response_model=list[TokenOut])
async def fetch_tokens(
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
) -> list[TokenOut]:
    return await list_tokens(db)


@router.post("/tokens", response_model=TokenOut, status_code=status.HTTP_201_CREATED)
async def generate_token(
    payload: TokenCreateRequest,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
) -> TokenOut:
    return await create_invitation_token(db, payload)


@router.delete("/tokens/{token_code}", response_model=TokenOut)
async def cancel_token(
    token_code: str,
    _admin: AdminPrincipal = Depends(require_admin_role("coordinator")),
    db: AsyncSession = Depends(get_db),
) -> TokenOut:
    return await revoke_invitation_token(db, token_code)


def build_qr_deep_link(token_code: str, request: Request | None = None) -> str:
    """Construye deep link para QR incluyendo &api=<public_origin> cuando se sirve en HTTPS público."""
    base_link = f"censo://reg?token={token_code}"
    if request is None:
        return base_link

    proto = (
        request.headers.get("x-forwarded-proto")
        or request.url.scheme
        or ""
    ).split(",")[0].strip().lower()
    host = (
        request.headers.get("x-forwarded-host")
        or request.headers.get("host")
        or request.url.netloc
        or ""
    ).split(",")[0].strip()

    if proto == "https" and host and not host.startswith(("test", "127.0.0.1", "localhost")):
        public_origin = f"https://{host}".rstrip("/")
        return f"{base_link}&api={quote(public_origin, safe='')}"
    return base_link


@router.get("/tokens/{token_code}/qr")
async def download_token_qr_png(
    token_code: str,
    request: Request,
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
) -> Response:
    clean = token_code.strip().upper()
    if not re.match(r"^[A-Z0-9]{6}$", clean):
        raise ApiException(
            status_code=422,
            code="INVALID_TOKEN_FORMAT",
            message="El token debe tener 6 caracteres alfanuméricos.",
        )
    png_bytes = build_qr_png_bytes(build_qr_deep_link(clean, request=request))
    return Response(
        content=png_bytes,
        media_type="image/png",
        headers={"Content-Disposition": f'inline; filename="qr_{clean}.png"'},
    )


@router.get("/devices", response_model=list[DeviceOut])
async def fetch_devices(
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
) -> list[DeviceOut]:
    return await list_devices(db)


@router.get("/exports/geojson")
async def export_observations_geojson(
    species: str | None = Query(default=None),
    zone_type: str | None = Query(default=None),
    sector_id: UUID | None = Query(default=None),
    date_from: datetime | None = Query(default=None),
    date_to: datetime | None = Query(default=None),
    indicator: str | None = Query(default=None),
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Response:
    data = await get_dashboard_map_data(
        db=db,
        settings=settings,
        species=species,
        zone_type=zone_type,
        sector_id=sector_id,
        date_from=date_from,
        date_to=date_to,
        indicator=indicator,
    )
    geojson_bytes = build_observations_geojson_bytes(data)
    return Response(
        content=geojson_bytes,
        media_type="application/geo+json",
        headers={
            "Content-Disposition": 'attachment; filename="dbacenso_altamira_avistamientos.geojson"',
        },
    )


@router.get("/exports/excel")
async def export_excel_report(
    species: str | None = Query(default=None),
    zone_type: str | None = Query(default=None),
    sector_id: UUID | None = Query(default=None),
    date_from: datetime | None = Query(default=None),
    date_to: datetime | None = Query(default=None),
    indicator: str | None = Query(default=None),
    _admin: AdminPrincipal = Depends(require_admin_role("viewer")),
    db: AsyncSession = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Response:
    data = await get_dashboard_map_data(
        db=db,
        settings=settings,
        species=species,
        zone_type=zone_type,
        sector_id=sector_id,
        date_from=date_from,
        date_to=date_to,
        indicator=indicator,
    )
    xlsx_bytes = build_excel_report_bytes(data)
    return Response(
        content=xlsx_bytes,
        media_type="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        headers={
            "Content-Disposition": 'attachment; filename="dbacenso_altamira_reporte.xlsx"',
        },
    )
