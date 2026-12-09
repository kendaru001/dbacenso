from __future__ import annotations

import json
import zlib
from collections.abc import Awaitable, Callable
from typing import Any

from app.schemas.common import ApiErrorResponse

ASGIApp = Callable[[dict[str, Any], Callable[[], Awaitable[dict[str, Any]]], Callable[[dict[str, Any]], Awaitable[None]]], Awaitable[None]]


class GZipRequestMiddleware:
    """Middleware ASGI que descomprime cuerpos `Content-Encoding: gzip` con protección anti zip-bomb."""

    def __init__(self, app: ASGIApp, max_decompressed_bytes: int = 26_214_400) -> None:
        self.app = app
        self.max_decompressed_bytes = max_decompressed_bytes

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
        if not any("gzip" in enc for enc in content_encodings):
            await self.app(scope, receive, send)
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
                    if total_compressed > self.max_decompressed_bytes:
                        await self._send_error(
                            send,
                            413,
                            "PAYLOAD_TOO_LARGE",
                            f"Compressed payload exceeds limit of {self.max_decompressed_bytes} bytes.",
                        )
                        return
                    out = decompressor.decompress(chunk, max_length=self.max_decompressed_bytes - total_size + 1)
                    total_size += len(out)
                    if total_size > self.max_decompressed_bytes or decompressor.unconsumed_tail:
                        await self._send_error(
                            send,
                            413,
                            "PAYLOAD_TOO_LARGE",
                            f"Decompressed payload exceeds limit of {self.max_decompressed_bytes} bytes.",
                        )
                        return
                    if out:
                        decompressed_chunks.append(out)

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
