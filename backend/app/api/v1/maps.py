from __future__ import annotations

import mimetypes
import re
from pathlib import Path

from fastapi import APIRouter, Header
from fastapi.responses import FileResponse

from app.core.exceptions import ApiException

router = APIRouter(prefix="/maps", tags=["maps"])

STATIC_MAPS_DIR = Path(__file__).resolve().parents[3] / "static" / "maps"
_SAFE_MAP_FILENAME_RE = re.compile(r"^[A-Za-z0-9._-]+\.(pmtiles|mbtiles)$")
_SINGLE_RANGE_RE = re.compile(r"^bytes=(\d*)-(\d*)$")
_MAX_RANGE_HEADER_LEN = 128


def get_static_maps_dir() -> Path:
    STATIC_MAPS_DIR.mkdir(parents=True, exist_ok=True)
    return STATIC_MAPS_DIR


def _validate_single_http_range(range_header: str, file_size: int) -> None:
    """Previene ataques Range-bomb / headers Range malformados antes de delegar en FileResponse."""
    clean = range_header.strip()
    content_range = f"bytes */{file_size}"
    if len(clean) > _MAX_RANGE_HEADER_LEN or "," in clean:
        raise ApiException(
            status_code=416,
            code="INVALID_RANGE_HEADER",
            message="Header Range múltiple o demasiado largo no permitido.",
            details={"content_range": content_range},
        )

    match = _SINGLE_RANGE_RE.fullmatch(clean)
    if match is None:
        raise ApiException(
            status_code=416,
            code="INVALID_RANGE_HEADER",
            message="Sintaxis de header HTTP Range inválida.",
            details={"content_range": content_range},
        )

    start_raw, end_raw = match.groups()
    if not start_raw and not end_raw:
        raise ApiException(
            status_code=416,
            code="INVALID_RANGE_HEADER",
            message="Rango de bytes vacío.",
            details={"content_range": content_range},
        )

    if file_size <= 0:
        raise ApiException(
            status_code=416,
            code="INVALID_RANGE_HEADER",
            message="Archivo vacío.",
            details={"content_range": content_range},
        )

    if not start_raw:
        # Sufijo: bytes=-N (N debe ser >= 1)
        suffix_len = int(end_raw)
        if suffix_len <= 0:
            raise ApiException(
                status_code=416,
                code="INVALID_RANGE_HEADER",
                message="Sufijo de rango inválido.",
                details={"content_range": content_range},
            )
        return

    start = int(start_raw)
    if start >= file_size:
        raise ApiException(
            status_code=416,
            code="INVALID_RANGE_HEADER",
            message="Inicio de rango fuera de los límites del archivo.",
            details={"content_range": content_range},
        )
    if end_raw:
        end = int(end_raw)
        if end < start:
            raise ApiException(
                status_code=416,
                code="INVALID_RANGE_HEADER",
                message="Fin de rango menor al inicio.",
                details={"content_range": content_range},
            )


@router.get("/{filename}")
async def download_offline_map_bundle(
    filename: str,
    range_header: str | None = Header(default=None, alias="Range"),
) -> FileResponse:
    """Sirve archivos cartográficos offline (.pmtiles / .mbtiles) con protección anti Range-bomb."""
    if (
        "/" in filename
        or "\\" in filename
        or ".." in filename
        or "\x00" in filename
        or not _SAFE_MAP_FILENAME_RE.fullmatch(filename)
    ):
        raise ApiException(
            status_code=400,
            code="INVALID_MAP_FILENAME",
            message="Nombre de archivo cartográfico inválido.",
        )

    maps_root = get_static_maps_dir().resolve()
    target = (maps_root / filename).resolve()
    if maps_root not in target.parents or not target.is_file():
        raise ApiException(
            status_code=404,
            code="MAP_BUNDLE_NOT_FOUND",
            message=f"Mapa offline no encontrado: {filename}",
        )

    if range_header is not None:
        _validate_single_http_range(range_header, target.stat().st_size)

    media_type, _ = mimetypes.guess_type(str(target))
    if not media_type:
        media_type = "application/vnd.pmtiles" if filename.endswith(".pmtiles") else "application/x-sqlite3"

    return FileResponse(
        path=target,
        media_type=media_type,
        filename=filename,
    )
