from __future__ import annotations

import argparse
import os
import secrets
import string
import sys
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.core.admin_auth import hash_password  # noqa: E402
from app.core.config import Settings  # noqa: E402


def _random_password(length: int = 20) -> str:
    alphabet = string.ascii_letters + string.digits + "!@#%_-+="
    return "".join(secrets.choice(alphabet) for _ in range(length))


def _random_db_password(length: int = 32) -> str:
    alphabet = string.ascii_letters + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def build_production_env_dict(
    domain: str,
    admin_username: str = "admin",
    admin_password: str | None = None,
    postgres_user: str = "dbacenso",
    postgres_db: str = "dbacenso",
) -> tuple[dict[str, str], str]:
    clean_domain = domain.strip().removeprefix("https://").removeprefix("http://").strip("/")
    if not clean_domain:
        raise ValueError("El dominio de producción no puede estar vacío.")

    plain_admin_password = admin_password or _random_password(20)
    if len(plain_admin_password) < 10:
        raise ValueError("La contraseña de administrador debe tener al menos 10 caracteres.")

    pg_password = _random_db_password(32)
    jwt_secret = secrets.token_urlsafe(48)
    api_key = secrets.token_urlsafe(36)
    password_hash = hash_password(plain_admin_password)
    cors_list = [f"https://{clean_domain}"]

    # Validar estrictamente con Settings antes de escribir
    Settings(
        app_env="production",
        database_url=f"postgresql+asyncpg://{postgres_user}:{pg_password}@postgres:5432/{postgres_db}",
        cors_origins=cors_list,
        admin_username=admin_username.strip(),
        admin_password="",
        admin_password_hash=password_hash,
        admin_jwt_secret=jwt_secret,
        admin_api_key=api_key,
        admin_allow_dev_bypass=False,
    ).validate_runtime_security()

    env_map: dict[str, str] = {
        "DOMAIN": clean_domain,
        "APP_ENV": "production",
        "POSTGRES_DB": postgres_db,
        "POSTGRES_USER": postgres_user,
        "POSTGRES_PASSWORD": pg_password,
        "POSTGRES_PORT": "5432",
        "DATABASE_URL": f"postgresql+asyncpg://{postgres_user}:{pg_password}@postgres:5432/{postgres_db}",
        "MIN_SUPPORTED_APP_VERSION": "1.0.0",
        "API_WORKERS": "2",
        "AUTO_BOOTSTRAP": "true",
        "FORWARDED_ALLOW_IPS": "127.0.0.1,172.16.0.0/12,10.0.0.0/8",
        "CORS_ORIGINS": f'["https://{clean_domain}"]',
        "ADMIN_USERNAME": admin_username.strip(),
        "ADMIN_PASSWORD": "",
        "ADMIN_PASSWORD_HASH": password_hash,
        "ADMIN_JWT_SECRET": jwt_secret,
        "ADMIN_JWT_TTL_SECONDS": "28800",
        "ADMIN_API_KEY": api_key,
        "ADMIN_ALLOW_DEV_BYPASS": "false",
        "SERVICE_AREA_NAME": "Altamira, Tamaulipas",
        "SERVICE_AREA_MIN_LAT": "22.30",
        "SERVICE_AREA_MAX_LAT": "22.95",
        "SERVICE_AREA_MIN_LON": "-98.45",
        "SERVICE_AREA_MAX_LON": "-97.80",
    }
    return env_map, plain_admin_password


def format_env_file(env_map: dict[str, str]) -> str:
    lines = [
        "# Archivo generado automáticamente para despliegue productivo dbacenso (Altamira, Tamaulipas)",
        "# No subir este archivo al control de versiones.",
        "",
    ]
    for key, value in env_map.items():
        lines.append(f"{key}={value}")
    lines.append("")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Genera .env de producción endurecido con secretos aleatorios y hash PBKDF2."
    )
    parser.add_argument("--domain", required=True, help="Dominio HTTPS público (ej. censo.altamira.gob.mx)")
    parser.add_argument("--admin-username", default="admin", help="Usuario coordinador (default: admin)")
    parser.add_argument(
        "--admin-password",
        default=None,
        help="Contraseña del coordinador (>=10 chars). Si se omite, se genera una aleatoria de 20 caracteres.",
    )
    parser.add_argument(
        "--output",
        default=str(BACKEND_ROOT.parent / ".env.production"),
        help="Ruta de salida del archivo .env",
    )
    parser.add_argument("--force", action="store_true", help="Sobrescribir el archivo si ya existe.")
    args = parser.parse_args()

    out_path = Path(args.output).resolve()
    if out_path.exists() and not args.force:
        raise SystemExit(f"El archivo {out_path} ya existe. Usa --force para sobrescribirlo.")

    env_map, plain_password = build_production_env_dict(
        domain=args.domain,
        admin_username=args.admin_username,
        admin_password=args.admin_password,
    )
    out_path.write_text(format_env_file(env_map), encoding="utf-8")
    if os.name != "nt":
        os.chmod(out_path, 0o600)

    print(f"Archivo productivo generado en: {out_path}")
    print(f"Dominio TLS: https://{env_map['DOMAIN']}")
    print(f"Usuario Web GIS: {env_map['ADMIN_USERNAME']}")
    print(f"Contraseña generada (guárdala en un gestor de secretos): {plain_password}")


if __name__ == "__main__":
    main()
