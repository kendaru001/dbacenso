from __future__ import annotations

import base64
import hashlib
import hmac
import json
import secrets
import threading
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
_JWT_ISSUER = "dbacenso-api"
_JWT_AUDIENCE = "dbacenso-admin"
_CLOCK_SKEW_SECONDS = 30
_admin_bearer = HTTPBearer(auto_error=False)


class AdminTokenRevocationStore:
    """Registro en memoria thread-safe para revocación inmediata de JWT (jti) y corte de época."""

    def __init__(self, max_entries: int = 10_000) -> None:
        self._max_entries = max_entries
        self._lock = threading.Lock()
        self._revoked_jtis: dict[str, int] = {}
        self._epoch: int = 1

    def current_epoch(self) -> int:
        with self._lock:
            return self._epoch

    def revoke_jti(self, jti: str, exp: int) -> None:
        now = int(time.time())
        with self._lock:
            self._prune_expired_locked(now)
            if len(self._revoked_jtis) >= self._max_entries:
                oldest_key = next(iter(self._revoked_jtis), None)
                if oldest_key is not None:
                    self._revoked_jtis.pop(oldest_key, None)
            self._revoked_jtis[jti] = max(exp, now + 60)

    def revoke_all(self) -> int:
        with self._lock:
            self._epoch += 1
            self._revoked_jtis.clear()
            return self._epoch

    def is_revoked(self, jti: str | None, ver: int | None) -> bool:
        now = int(time.time())
        with self._lock:
            self._prune_expired_locked(now)
            if not isinstance(ver, int) or isinstance(ver, bool) or ver != self._epoch:
                return True
            if not jti:
                return True
            exp = self._revoked_jtis.get(jti)
            return exp is not None and exp >= now

    def reset(self) -> None:
        with self._lock:
            self._revoked_jtis.clear()
            self._epoch = 1

    def _prune_expired_locked(self, now: int) -> None:
        expired = [k for k, exp in self._revoked_jtis.items() if exp < now]
        for k in expired:
            self._revoked_jtis.pop(k, None)


admin_token_revocations = AdminTokenRevocationStore()


@dataclass(frozen=True, slots=True)
class AdminPrincipal:
    subject: str
    role: AdminRole
    auth_method: Literal["jwt", "api_key", "dev_bypass"]
    jti: str | None = None
    exp: int | None = None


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
    """Emite un JWT compacto HS256 con jti, nbf, aud, iss y época revocable."""
    if len(secret_key) < 32:
        raise RuntimeError("ADMIN_JWT_SECRET debe tener al menos 32 caracteres.")
    now = int(time.time())
    header = {"alg": "HS256", "typ": "JWT"}
    payload = {
        "sub": subject,
        "role": role,
        "iat": now,
        "nbf": now - 5,
        "exp": now + ttl_seconds,
        "iss": _JWT_ISSUER,
        "aud": _JWT_AUDIENCE,
        "jti": secrets.token_hex(16),
        "ver": admin_token_revocations.current_epoch(),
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
    """Valida firma HS256, iss, aud, nbf, expiración, revocación y rol en tiempo constante."""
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

    if not isinstance(header, dict) or not isinstance(payload, dict):
        raise ApiException(status_code=401, code="INVALID_ADMIN_TOKEN", message="Token JWT inválido.")

    if header.get("alg") != "HS256" or not hmac.compare_digest(expected_sig, provided_sig):
        raise ApiException(status_code=401, code="INVALID_ADMIN_TOKEN", message="Firma de token inválida.")

    now = int(time.time())
    if payload.get("iss") != _JWT_ISSUER or payload.get("aud") != _JWT_AUDIENCE:
        raise ApiException(status_code=401, code="INVALID_ADMIN_CLAIMS", message="Emisor o audiencia JWT inválidos.")

    exp = payload.get("exp")
    if not isinstance(exp, int) or isinstance(exp, bool) or exp <= now:
        raise ApiException(status_code=401, code="ADMIN_TOKEN_EXPIRED", message="La sesión administrativa expiró.")

    nbf = payload.get("nbf")
    if not isinstance(nbf, int) or isinstance(nbf, bool) or nbf > now + _CLOCK_SKEW_SECONDS:
        raise ApiException(status_code=401, code="INVALID_ADMIN_CLAIMS", message="Token aún no válido (nbf).")

    jti = payload.get("jti")
    ver = payload.get("ver")
    if not isinstance(jti, str) or admin_token_revocations.is_revoked(jti, ver):
        raise ApiException(status_code=401, code="ADMIN_TOKEN_REVOKED", message="La sesión administrativa fue revocada.")

    role = payload.get("role")
    subject = payload.get("sub")
    if role not in ROLE_RANK or not isinstance(subject, str) or not subject:
        raise ApiException(status_code=401, code="INVALID_ADMIN_CLAIMS", message="Claims administrativos inválidos.")

    return AdminPrincipal(subject=subject, role=role, auth_method="jwt", jti=jti, exp=exp)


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
