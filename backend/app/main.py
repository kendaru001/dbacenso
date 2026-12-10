from __future__ import annotations

from typing import Any

from fastapi import Depends, FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import JSONResponse
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.v1.router import api_v1_router
from app.core.config import get_settings
from app.core.exceptions import ApiException
from app.core.gzip_middleware import GZipRequestMiddleware
from app.db.session import get_db
from app.schemas.common import ApiErrorResponse

_VALIDATION_FIELD_LABELS: dict[str, str] = {
    "code": "Código",
    "name": "Nombre",
    "locality": "Localidad",
    "zone_type": "Tipo de zona",
    "geom": "Geometría",
    "coordinates": "Coordenadas",
    "route_buffer_m": "Buffer de ruta (m)",
    "gps_min_interval_s": "Intervalo GPS (s)",
    "gps_min_distance_m": "Distancia mínima GPS (m)",
    "token_code": "Código de invitación",
}


def _format_validation_error(err: dict[str, Any]) -> str:
    loc_parts = [str(part) for part in err.get("loc", ()) if str(part) not in ("body", "query", "path")]
    label = next(
        (_VALIDATION_FIELD_LABELS[part] for part in reversed(loc_parts) if part in _VALIDATION_FIELD_LABELS),
        loc_parts[-1] if loc_parts else "Solicitud",
    )
    err_type = str(err.get("type", ""))
    ctx = err.get("ctx") or {}
    raw_msg = str(err.get("msg", "valor inválido"))

    if err_type == "string_pattern_mismatch" and "code" in loc_parts:
        detail = "solo letras, números, guion (-) o guion bajo (_), sin espacios"
    elif err_type == "string_pattern_mismatch":
        detail = "formato inválido"
    elif err_type == "string_too_short":
        min_len = ctx.get("min_length")
        detail = f"debe tener al menos {min_len} caracteres" if min_len is not None else "es demasiado corto"
    elif err_type == "string_too_long":
        max_len = ctx.get("max_length")
        detail = f"no debe exceder {max_len} caracteres" if max_len is not None else "es demasiado largo"
    elif err_type == "greater_than_equal":
        detail = f"debe ser mayor o igual a {ctx.get('ge')}"
    elif err_type == "greater_than":
        detail = f"debe ser mayor que {ctx.get('gt')}"
    elif err_type == "less_than_equal":
        detail = f"debe ser menor o igual a {ctx.get('le')}"
    elif err_type == "less_than":
        detail = f"debe ser menor que {ctx.get('lt')}"
    elif err_type == "missing":
        detail = "es obligatorio"
    elif err_type == "extra_forbidden":
        detail = "contiene campos no permitidos"
    elif err_type == "value_error":
        detail = raw_msg.removeprefix("Value error, ").strip()
    else:
        detail = raw_msg

    return f"Campo '{label}': {detail}"


def create_app() -> FastAPI:
    settings = get_settings()
    settings.validate_runtime_security()

    application = FastAPI(
        title=settings.app_title,
        version=settings.app_version,
        description="API GIS offline-first para censo y monitoreo en campo de DBA Urbano y Rural (dbacenso).",
    )

    allow_credentials = "*" not in settings.cors_origins
    application.add_middleware(
        CORSMiddleware,
        allow_origins=settings.cors_origins,
        allow_credentials=allow_credentials,
        allow_methods=["*"],
        allow_headers=["*"],
        expose_headers=[
            "Content-Disposition",
            "Content-Range",
            "Accept-Ranges",
            "Content-Length",
            "ETag",
            "Retry-After",
        ],
    )
    @application.middleware("http")
    async def security_headers_middleware(request: Request, call_next: Any):
        response = await call_next(request)
        response.headers.setdefault("X-Content-Type-Options", "nosniff")
        response.headers.setdefault("X-Frame-Options", "DENY")
        response.headers.setdefault("Referrer-Policy", "no-referrer")
        response.headers.setdefault("Permissions-Policy", "geolocation=(), camera=(), microphone=()")
        if request.url.path.startswith(("/api/v1/auth", "/api/v1/admin")):
            response.headers.setdefault("Cache-Control", "no-store")
        return response

    application.add_middleware(GZipMiddleware, minimum_size=1024)
    application.add_middleware(
        GZipRequestMiddleware,
        max_decompressed_bytes=settings.max_sync_decompressed_bytes,
    )

    @application.exception_handler(ApiException)
    async def api_exception_handler(_request: Request, exc: ApiException) -> JSONResponse:
        body = ApiErrorResponse(
            code=exc.code,
            message=exc.message,
            details=exc.details,
        ).model_dump(mode="json")
        headers: dict[str, str] | None = None
        if exc.status_code == 429 and isinstance(exc.details, dict) and "retry_after_seconds" in exc.details:
            headers = {"Retry-After": str(exc.details["retry_after_seconds"])}
        elif exc.status_code == 416 and isinstance(exc.details, dict) and "content_range" in exc.details:
            headers = {"Content-Range": str(exc.details["content_range"])}
        return JSONResponse(status_code=exc.status_code, content=body, headers=headers)

    @application.exception_handler(RequestValidationError)
    async def validation_exception_handler(_request: Request, exc: RequestValidationError) -> JSONResponse:
        raw_errors = exc.errors()
        safe_errors = [
            {
                "loc": [part if isinstance(part, (str, int)) else str(part) for part in err.get("loc", ())],
                "msg": str(err.get("msg", "")),
                "type": str(err.get("type", "")),
            }
            for err in raw_errors
        ]
        messages = list(dict.fromkeys(_format_validation_error(err) for err in raw_errors))
        body = ApiErrorResponse(
            code="VALIDATION_ERROR",
            message="; ".join(messages) or "Datos de entrada inválidos.",
            details={"errors": safe_errors},
        ).model_dump(mode="json")
        return JSONResponse(status_code=422, content=body)

    @application.get("/health", tags=["health"])
    async def healthcheck() -> dict[str, str]:
        return {
            "status": "ok",
            "service": "dbacenso-api",
            "version": settings.app_version,
        }

    @application.get("/health/ready", tags=["health"])
    async def readiness_check(db: AsyncSession = Depends(get_db)) -> dict[str, str]:
        try:
            await db.execute(text("SELECT 1"))
        except (SQLAlchemyError, TimeoutError, OSError) as exc:
            raise ApiException(
                status_code=503,
                code="DATABASE_UNAVAILABLE",
                message="Base de datos no disponible.",
            ) from exc
        return {
            "status": "ready",
            "database": "ok",
            "service": "dbacenso-api",
            "version": settings.app_version,
        }

    application.include_router(api_v1_router)
    return application


app = create_app()
