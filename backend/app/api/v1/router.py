from __future__ import annotations

from fastapi import APIRouter

from app.api.v1 import admin, auth, maps, packages, sync

api_v1_router = APIRouter(prefix="/api/v1")
api_v1_router.include_router(auth.router)
api_v1_router.include_router(packages.router)
api_v1_router.include_router(sync.router)
api_v1_router.include_router(maps.router)
api_v1_router.include_router(admin.router)
