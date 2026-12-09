from __future__ import annotations

import base64
import hashlib
import hmac
import json
import secrets
import time
from dataclasses import dataclass
from typing import Literal

from fastapi import Depends, Header
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from app.core.config import Settings, get_settings
from app.core.exceptions import ApiException

AdminRole = Literal["viewer", "coordinator", "superadmin"]
ROLE_RANK: dict[AdminRole, int] = {
    "viewer": 1,
    "coordinator": 2,
    "superadmin": 3,
}

_PBKDF2_ITERATIONS = 310_000
_admin_bearer = HTTPBearer(auto_error=False)


@dataclass(frozen=True, slots=True)
class AdminPrincipal:
    subject: str
    role: AdminRole
    auth_method: Literal["jwt", "api_key", "dev_bypass"]


def _b64url_encode(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def _b64url_decode(encoded: str) -> bytes:
    padding = "=" * (-len(encoded) % 4)
    return base64.urlsafe_b64decode(encoded + padding)


def hash_password(plain_password: str, salt: bytes | None = None) -> str:
    """Deriva un hash seguro PBKDF2-HMAC-SHA256 listo para configurar ADMIN_PASSWORD_HASH."""
    if len(plain_password) < 10:
        raise ValueError("La contraseña de coordinador debe tener al menos 10 caracteres.")
    salt_bytes = salt or secrets.token_bytes(16)
    dk = hashlib.pbkdf2_hmac(
        "sha256",
        plain_password.encode("utf-8"),
        salt_bytes,
        _PBKDF2_ITERATIONS,
    )
    return f"pbkdf2_sha256${_PBKDF2_ITERATIONS}${_b64url_encode(salt_bytes)}${_b64url_encode(dk)}"


def verify_password(plain_password: str, stored_hash: str) -> bool:
    """Verifica una contraseña en tiempo constante contra un hash PBKDF2-HMAC-SHA256."""
    try:
        scheme, iter_str, salt_b64, dk_b64 = stored_hash.split("$", 3)
        if scheme != "pbkdf2_sha256":
            return False
        iterations = int(iter_str)
        salt = _b64url_decode(salt_b64)
        expected = _b64url_decode(dk_b64)
    except (ValueError, TypeError):
        return False

    candidate = hashlib.pbkdf2_hmac(
        "sha256",
        plain_password.encode("utf-8"),
        salt,
        iterations,
    )
    return hmac.compare_digest(candidate, expected)


def create_admin_jwt(
    subject: str,
    role: AdminRole,
    secret_key: str,
    ttl_seconds: int = 28_800,
) -> str:
    """Emite un JWT compacto HS256 con expiración explícita."""
    if len(secret_key) < 32:
        raise RuntimeError("ADMIN_JWT_SECRET debe tener al menos 32 caracteres.")
    now = int(time.time())
    header = {"alg": "HS256", "typ": "JWT"}
    payload = {
        "sub": subject,
        "role": role,
        "iat": now,
        "exp": now + ttl_seconds,
        "iss": "dbacenso-api",
    }
    signing_input = (
        f"{_b64url_encode(json.dumps(header, separators=(',', ':')).encode('utf-8'))}."
        f"{_b64url_encode(json.dumps(payload, separators=(',', ':')).encode('utf-8'))}"
    )
    sig = hmac.new(
        secret_key.encode("utf-8"),
        signing_input.encode("ascii"),
        hashlib.sha256,
    ).digest()
    return f"{signing_input}.{_b64url_encode(sig)}"


def decode_admin_jwt(token: str, secret_key: str) -> AdminPrincipal:
    """Valida firma HS256, expiración y rol en tiempo constante."""
    parts = token.split(".")
    if len(parts) != 3:
        raise ApiException(status_code=401, code="INVALID_ADMIN_TOKEN", message="Token JWT mal formado.")

    signing_input = f"{parts[0]}.{parts[1]}"
    expected_sig = hmac.new(
        secret_key.encode("utf-8"),
        signing_input.encode("ascii"),
        hashlib.sha256,
    ).digest()

    try:
        provided_sig = _b64url_decode(parts[2])
        header = json.loads(_b64url_decode(parts[0]))
        payload = json.loads(_b64url_decode(parts[1]))
    except Exception as exc:
        raise ApiException(status_code=401, code="INVALID_ADMIN_TOKEN", message="Token JWT ilegible.") from exc

    if header.get("alg") != "HS256" or not hmac.compare_digest(expected_sig, provided_sig):
        raise ApiException(status_code=401, code="INVALID_ADMIN_TOKEN", message="Firma de token inválida.")

    exp = payload.get("exp")
    if not isinstance(exp, int) or exp < int(time.time()):
        raise ApiException(status_code=401, code="ADMIN_TOKEN_EXPIRED", message="La sesión administrativa expiró.")

    role = payload.get("role")
    subject = payload.get("sub")
    if role not in ROLE_RANK or not isinstance(subject, str) or not subject:
        raise ApiException(status_code=401, code="INVALID_ADMIN_CLAIMS", message="Claims administrativos inválidos.")

    return AdminPrincipal(subject=subject, role=role, auth_method="jwt")


def authenticate_admin_login(
    username: str,
    password: str,
    settings: Settings,
) -> AdminPrincipal:
    """Autentica al coordinador contra ADMIN_PASSWORD_HASH (PBKDF2) o ADMIN_PASSWORD en dev."""
    clean_user = username.strip()
    user_ok = hmac.compare_digest(clean_user, settings.admin_username)

    if settings.admin_password_hash:
        pass_ok = verify_password(password, settings.admin_password_hash)
    elif settings.app_env == "development" and settings.admin_password:
        pass_ok = hmac.compare_digest(password, settings.admin_password)
    else:
        pass_ok = False

    if not (user_ok and pass_ok):
        raise ApiException(
            status_code=401,
            code="INVALID_ADMIN_CREDENTIALS",
            message="Usuario o contraseña incorrectos.",
        )

    return AdminPrincipal(subject=clean_user, role="coordinator", auth_method="jwt")


def require_admin_role(min_role: AdminRole = "coordinator"):
    """Dependencia FastAPI fail-closed para proteger endpoints /api/v1/admin/*."""

    async def _dependency(
        credentials: HTTPAuthorizationCredentials | None = Depends(_admin_bearer),
        x_admin_key: str | None = Header(default=None, alias="X-Admin-Key"),
        settings: Settings = Depends(get_settings),
    ) -> AdminPrincipal:
        principal: AdminPrincipal | None = None

        if x_admin_key and settings.admin_api_key and hmac.compare_digest(x_admin_key.strip(), settings.admin_api_key):
            principal = AdminPrincipal(subject="service-api-key", role="superadmin", auth_method="api_key")
        elif credentials is not None and credentials.scheme.lower() == "bearer":
            if len(settings.admin_jwt_secret) < 32:
                raise ApiException(
                    status_code=500,
                    code="ADMIN_AUTH_MISCONFIGURED",
                    message="ADMIN_JWT_SECRET no está configurado con al menos 32 caracteres.",
                )
            principal = decode_admin_jwt(credentials.credentials.strip(), settings.admin_jwt_secret)
        elif (
            settings.app_env == "development"
            and settings.admin_allow_dev_bypass
            and not settings.admin_api_key
        ):
            principal = AdminPrincipal(subject="local-dev", role="superadmin", auth_method="dev_bypass")

        if principal is None:
            raise ApiException(
                status_code=401,
                code="ADMIN_AUTH_REQUIRED",
                message="Se requiere autenticación de coordinador (Bearer JWT o X-Admin-Key).",
            )

        if ROLE_RANK[principal.role] < ROLE_RANK[min_role]:
            raise ApiException(
                status_code=403,
                code="INSUFFICIENT_ADMIN_ROLE",
                message=f"Se requiere rol '{min_role}' o superior para esta operación.",
            )

        return principal

    return _dependency
