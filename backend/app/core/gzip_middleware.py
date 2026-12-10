from __future__ import annotations

import json
import zlib
from collections.abc import Awaitable, Callable
from typing import Any

from app.schemas.common import ApiErrorResponse

ASGIApp = Callable[[dict[str, Any], Callable[[], Awaitable[dict[str, Any]]], Callable[[dict[str, Any]], Awaitable[None]]], Awaitable[None]]


_DECOMPRESS_SLICE_BYTES = 65_536


class GZipRequestMiddleware:
    """Middleware ASGI que acota peticiones HTTP y descomprime `Content-Encoding: gzip` en streaming seguro."""

    def __init__(
        self,
        app: ASGIApp,
        max_decompressed_bytes: int = 26_214_400,
        max_compressed_bytes: int | None = None,
    ) -> None:
        self.app = app
        self.max_decompressed_bytes = max_decompressed_bytes
        self.max_compressed_bytes = (
            max_compressed_bytes
            if max_compressed_bytes is not None
            else min(max_decompressed_bytes, 10_485_760)
        )

    async def __call__(
        self,
        scope: dict[str, Any],
        receive: Callable[[], Awaitable[dict[str, Any]]],
        send: Callable[[dict[str, Any]], Awaitable[None]],
    ) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        headers: list[tuple[bytes, bytes]] = list(scope.get("headers", []))
        content_encodings = [
            v.decode("latin-1").lower()
            for k, v in headers
            if k.lower() == b"content-encoding"
        ]
        is_gzip = any("gzip" in enc for enc in content_encodings)

        # Chequeo temprano de Content-Length declarado (aplica tanto a gzip como a texto plano)
        raw_limit = self.max_compressed_bytes if is_gzip else self.max_decompressed_bytes
        for k, v in headers:
            if k.lower() == b"content-length":
                try:
                    declared_len = int(v.decode("latin-1").strip())
                except ValueError:
                    declared_len = -1
                if declared_len > raw_limit:
                    await self._send_error(
                        send,
                        413,
                        "PAYLOAD_TOO_LARGE",
                        f"Request body exceeds limit of {raw_limit} bytes.",
                    )
                    return

        if not is_gzip:
            method = str(scope.get("method", "GET")).upper()
            if method not in ("POST", "PUT", "PATCH"):
                await self.app(scope, receive, send)
                return

            plain_chunks: list[bytes] = []
            total_plain = 0
            more_body = True
            while more_body:
                message = await receive()
                if message["type"] == "http.disconnect":
                    return
                if message["type"] != "http.request":
                    continue
                chunk = message.get("body", b"")
                more_body = message.get("more_body", False)
                if chunk:
                    total_plain += len(chunk)
                    if total_plain > self.max_decompressed_bytes:
                        await self._send_error(
                            send,
                            413,
                            "PAYLOAD_TOO_LARGE",
                            f"Request body exceeds limit of {self.max_decompressed_bytes} bytes.",
                        )
                        return
                    plain_chunks.append(chunk)

            plain_body = b"".join(plain_chunks)
            plain_sent = False

            async def replay_plain() -> dict[str, Any]:
                nonlocal plain_sent
                if not plain_sent:
                    plain_sent = True
                    return {"type": "http.request", "body": plain_body, "more_body": False}
                return await receive()

            await self.app(scope, replay_plain, send)
            return

        decompressor = zlib.decompressobj(16 + zlib.MAX_WBITS)
        decompressed_chunks: list[bytes] = []
        total_size = 0
        total_compressed = 0

        try:
            more_body = True
            while more_body:
                message = await receive()
                if message["type"] == "http.disconnect":
                    return
                if message["type"] != "http.request":
                    continue
                chunk = message.get("body", b"")
                more_body = message.get("more_body", False)
                if chunk:
                    total_compressed += len(chunk)
                    if total_compressed > self.max_compressed_bytes:
                        await self._send_error(
                            send,
                            413,
                            "PAYLOAD_TOO_LARGE",
                            f"Compressed payload exceeds limit of {self.max_compressed_bytes} bytes.",
                        )
                        return
                    # Descompresión incremental por sub-bloques para abortar zip-bombs sin picos de RAM
                    view = memoryview(chunk)
                    offset = 0
                    while offset < len(view):
                        piece = bytes(view[offset : offset + _DECOMPRESS_SLICE_BYTES])
                        offset += len(piece)
                        remaining = self.max_decompressed_bytes - total_size
                        if remaining < 0:
                            await self._send_error(
                                send,
                                413,
                                "PAYLOAD_TOO_LARGE",
                                f"Decompressed payload exceeds limit of {self.max_decompressed_bytes} bytes.",
                            )
                            return
                        pending: bytes | None = piece
                        while pending:
                            remaining = self.max_decompressed_bytes - total_size
                            step_max = min(_DECOMPRESS_SLICE_BYTES, remaining + 1)
                            out = decompressor.decompress(pending, max_length=step_max)
                            total_size += len(out)
                            if total_size > self.max_decompressed_bytes:
                                await self._send_error(
                                    send,
                                    413,
                                    "PAYLOAD_TOO_LARGE",
                                    f"Decompressed payload exceeds limit of {self.max_decompressed_bytes} bytes.",
                                )
                                return
                            if out:
                                decompressed_chunks.append(out)
                            pending = decompressor.unconsumed_tail or None

            tail = decompressor.flush()
            total_size += len(tail)
            if total_size > self.max_decompressed_bytes:
                await self._send_error(
                    send,
                    413,
                    "PAYLOAD_TOO_LARGE",
                    f"Decompressed payload exceeds limit of {self.max_decompressed_bytes} bytes.",
                )
                return
            if tail:
                decompressed_chunks.append(tail)
            if not decompressor.eof:
                await self._send_error(
                    send,
                    400,
                    "INVALID_GZIP_BODY",
                    "Incomplete or malformed gzip stream.",
                )
                return
        except zlib.error as exc:
            await self._send_error(
                send,
                400,
                "INVALID_GZIP_BODY",
                f"Malformed gzip payload: {exc}",
            )
            return

        body_bytes = b"".join(decompressed_chunks)
        new_headers = [
            (k, v)
            for k, v in headers
            if k.lower() not in (b"content-encoding", b"content-length")
        ]
        new_headers.append((b"content-length", str(len(body_bytes)).encode("latin-1")))

        new_scope = dict(scope)
        new_scope["headers"] = new_headers

        body_sent = False

        async def replay_receive() -> dict[str, Any]:
            nonlocal body_sent
            if not body_sent:
                body_sent = True
                return {"type": "http.request", "body": body_bytes, "more_body": False}
            return await receive()

        await self.app(new_scope, replay_receive, send)

    @staticmethod
    async def _send_error(
        send: Callable[[dict[str, Any]], Awaitable[None]],
        status_code: int,
        code: str,
        message: str,
    ) -> None:
        payload = json.dumps(
            ApiErrorResponse(code=code, message=message).model_dump(mode="json")
        ).encode("utf-8")
        await send(
            {
                "type": "http.response.start",
                "status": status_code,
                "headers": [
                    (b"content-type", b"application/json"),
                    (b"content-length", str(len(payload)).encode("latin-1")),
                ],
            }
        )
        await send({"type": "http.response.body", "body": payload, "more_body": False})
