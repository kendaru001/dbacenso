from __future__ import annotations

import gzip
import json
from types import SimpleNamespace
from uuid import uuid4

import httpx
import pytest
from fastapi import FastAPI, Request
from fastapi.security import HTTPAuthorizationCredentials

from app.core.exceptions import ApiException
from app.core.gzip_middleware import GZipRequestMiddleware
from app.core.security import (
    DEVICE_TOKEN_LENGTH,
    generate_device_token,
    get_current_device,
    hash_device_token,
    token_prefix,
)
from app.models.enums import DeviceStatus


class _ScalarResult:
    def __init__(self, obj: object | None) -> None:
        self._obj = obj

    def scalar_one_or_none(self) -> object | None:
        return self._obj


class _FakeDb:
    def __init__(self, device: object | None) -> None:
        self._device = device

    async def execute(self, _stmt: object) -> _ScalarResult:
        return _ScalarResult(self._device)


def test_device_token_generation_and_hashing() -> None:
    token = generate_device_token()
    assert len(token) == DEVICE_TOKEN_LENGTH
    assert token.isalnum()
    digest = hash_device_token(token)
    assert len(digest) == 64
    assert digest == hash_device_token(token)
    assert token_prefix(token) == token[:8]


@pytest.mark.asyncio
async def test_get_current_device_states() -> None:
    raw = generate_device_token()
    active_dev = SimpleNamespace(
        id=uuid4(),
        token_hash=hash_device_token(raw),
        status=DeviceStatus.ACTIVE,
    )
    revoked_dev = SimpleNamespace(
        id=uuid4(),
        token_hash=hash_device_token(raw),
        status=DeviceStatus.REVOKED,
    )

    # Missing header -> 401
    with pytest.raises(ApiException) as exc_missing:
        await get_current_device(None, _FakeDb(active_dev))  # type: ignore[arg-type]
    assert exc_missing.value.status_code == 401

    # Short token -> 401
    with pytest.raises(ApiException) as exc_short:
        await get_current_device(
            HTTPAuthorizationCredentials(scheme="Bearer", credentials="too_short"),
            _FakeDb(active_dev),  # type: ignore[arg-type]
        )
    assert exc_short.value.status_code == 401

    # Unknown token -> 401
    with pytest.raises(ApiException) as exc_unknown:
        await get_current_device(
            HTTPAuthorizationCredentials(scheme="Bearer", credentials=raw),
            _FakeDb(None),  # type: ignore[arg-type]
        )
    assert exc_unknown.value.status_code == 401

    # Revoked device -> 410
    with pytest.raises(ApiException) as exc_revoked:
        await get_current_device(
            HTTPAuthorizationCredentials(scheme="Bearer", credentials=raw),
            _FakeDb(revoked_dev),  # type: ignore[arg-type]
        )
    assert exc_revoked.value.status_code == 410

    # Active device -> ok
    dev = await get_current_device(
        HTTPAuthorizationCredentials(scheme="Bearer", credentials=raw),
        _FakeDb(active_dev),  # type: ignore[arg-type]
    )
    assert dev is active_dev


@pytest.mark.asyncio
async def test_gzip_request_middleware_valid_corrupt_and_oversized() -> None:
    mini_app = FastAPI()

    @mini_app.post("/echo")
    async def echo(request: Request) -> dict[str, object]:
        data = await request.json()
        return {"received": data}

    mini_app.add_middleware(GZipRequestMiddleware, max_decompressed_bytes=512)

    transport = httpx.ASGITransport(app=mini_app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        # Valid gzip JSON
        compressed = gzip.compress(json.dumps({"hello": "dbacenso"}).encode("utf-8"))
        resp_ok = await client.post(
            "/echo",
            content=compressed,
            headers={"Content-Type": "application/json", "Content-Encoding": "gzip"},
        )
        assert resp_ok.status_code == 200
        assert resp_ok.json() == {"received": {"hello": "dbacenso"}}

        # Corrupt gzip -> 400
        resp_bad = await client.post(
            "/echo",
            content=b"not-a-valid-gzip-stream",
            headers={"Content-Type": "application/json", "Content-Encoding": "gzip"},
        )
        assert resp_bad.status_code == 400
        assert resp_bad.json()["code"] == "INVALID_GZIP_BODY"

        # Oversized gzip bomb (> 512 bytes) -> 413
        oversized = gzip.compress(json.dumps({"pad": "x" * 1024}).encode("utf-8"))
        resp_big = await client.post(
            "/echo",
            content=oversized,
            headers={"Content-Type": "application/json", "Content-Encoding": "gzip"},
        )
        assert resp_big.status_code == 413
        assert resp_big.json()["code"] == "PAYLOAD_TOO_LARGE"
