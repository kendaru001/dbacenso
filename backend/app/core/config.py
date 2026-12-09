from __future__ import annotations

from functools import lru_cache
from typing import Any
from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


DEFAULT_DEV_JWT_SECRET = "dev_local_only_change_in_prod_altamira_32ch"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_env: str = Field(default="development")
    app_title: str = Field(default="dbacenso API")
    app_version: str = Field(default="1.0.0")
    min_supported_app_version: str = Field(default="1.0.0")
    database_url: str = Field(
        default="postgresql+asyncpg://dbacenso:changeme_local_dev@localhost:5432/dbacenso"
    )
    max_sync_decompressed_bytes: int = Field(default=26_214_400, ge=1024)
    cors_origins: list[str] = Field(
        default_factory=lambda: ["http://127.0.0.1:5173", "http://localhost:5173"]
    )

    # Autenticación y RBAC del Panel Web GIS / Coordinación
    admin_username: str = Field(default="admin")
    admin_password: str = Field(default="altamira_admin_2026")
    admin_password_hash: str = Field(default="")
    admin_jwt_secret: str = Field(default="dev_local_only_change_in_prod_altamira_32ch")
    admin_jwt_ttl_seconds: int = Field(default=28_800, ge=300)
    admin_api_key: str = Field(default="")
    admin_allow_dev_bypass: bool = Field(default=False)

    # Área operativa exclusiva: Municipio de Altamira, Tamaulipas (INEGI 28003)
    service_area_name: str = Field(default="Altamira, Tamaulipas")
    service_area_min_lat: float = Field(default=22.30)
    service_area_max_lat: float = Field(default=22.95)
    service_area_min_lon: float = Field(default=-98.45)
    service_area_max_lon: float = Field(default=-97.80)

    @field_validator("database_url", mode="before")
    @classmethod
    def normalize_database_url(cls, value: Any) -> Any:
        if isinstance(value, str):
            cleaned = value.strip()
            if cleaned.startswith("postgres://"):
                return "postgresql+asyncpg://" + cleaned.removeprefix("postgres://")
            if cleaned.startswith("postgresql://"):
                return "postgresql+asyncpg://" + cleaned.removeprefix("postgresql://")
        return value

    def validate_runtime_security(self) -> None:
        """Fail-closed en entornos no-development si existen secretos o bypasses inseguros."""
        if self.app_env.strip().lower() == "development":
            return
        if self.admin_allow_dev_bypass:
            raise RuntimeError("ADMIN_ALLOW_DEV_BYPASS debe permanecer desactivado fuera de development.")
        if (
            len(self.admin_jwt_secret) < 32
            or self.admin_jwt_secret == DEFAULT_DEV_JWT_SECRET
            or self.admin_jwt_secret.startswith("dev_local_only")
        ):
            raise RuntimeError("ADMIN_JWT_SECRET inseguro o por defecto para entorno no-development.")
        if not self.admin_password_hash and not self.admin_api_key:
            raise RuntimeError(
                "En producción debe configurarse ADMIN_PASSWORD_HASH o ADMIN_API_KEY."
            )


@lru_cache
def get_settings() -> Settings:
    return Settings()
