from __future__ import annotations

import mimetypes
from pathlib import Path

from fastapi import APIRouter
from fastapi.responses import FileResponse

from app.core.exceptions import ApiException

router = APIRouter(prefix="/maps", tags=["maps"])

STATIC_MAPS_DIR = Path(__file__).resolve().parents[3] / "static" / "maps"


def get_static_maps_dir() -> Path:
    STATIC_MAPS_DIR.mkdir(parents=True, exist_ok=True)
    return STATIC_MAPS_DIR


@router.get("/{filename}")
async def download_offline_map_bundle(filename: str) -> FileResponse:
    """Sirve archivos cartográficos offline (.pmtiles / .mbtiles) con soporte Range/ETag."""
    if "/" in filename or "\\" in filename or ".." in filename or not filename.endswith((".pmtiles", ".mbtiles")):
        raise ApiException(
            status_code=400,
            code="INVALID_MAP_FILENAME",
            message="Nombre de archivo cartográfico inválido.",
        )

    target = (get_static_maps_dir() / filename).resolve()
    maps_root = get_static_maps_dir().resolve()
    if maps_root not in target.parents or not target.is_file():
        raise ApiException(
            status_code=404,
            code="MAP_BUNDLE_NOT_FOUND",
            message=f"Mapa offline no encontrado: {filename}",
        )

    media_type, _ = mimetypes.guess_type(str(target))
    if not media_type:
        media_type = "application/vnd.pmtiles" if filename.endswith(".pmtiles") else "application/x-sqlite3"

    return FileResponse(
        path=target,
        media_type=media_type,
        filename=filename,
    )
