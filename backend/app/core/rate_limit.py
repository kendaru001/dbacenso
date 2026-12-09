from __future__ import annotations

import math
import threading
import time
from collections import defaultdict, deque

from fastapi import Request

from app.core.exceptions import ApiException


class InMemoryRateLimiter:
    """Limitador por ventana deslizante en memoria, seguro para hilos."""

    def __init__(self, max_requests: int, window_seconds: int) -> None:
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self._hits: dict[tuple[str, str], deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def check(self, bucket: str, client_ip: str) -> None:
        now = time.monotonic()
        cutoff = now - self.window_seconds
        key = (bucket, client_ip)
        with self._lock:
            q = self._hits[key]
            while q and q[0] <= cutoff:
                q.popleft()
            if len(q) >= self.max_requests:
                retry_after = max(1, math.ceil(self.window_seconds - (now - q[0])))
                raise ApiException(
                    status_code=429,
                    code="RATE_LIMIT_EXCEEDED",
                    message="Demasiados intentos en poco tiempo. Intenta nuevamente más tarde.",
                    details={"retry_after_seconds": retry_after},
                )
            q.append(now)

    def reset(self) -> None:
        with self._lock:
            self._hits.clear()


auth_register_limiter = InMemoryRateLimiter(max_requests=15, window_seconds=60)
admin_login_limiter = InMemoryRateLimiter(max_requests=20, window_seconds=60)


def rate_limit_dependency(bucket: str, limiter: InMemoryRateLimiter):
    async def _dependency(request: Request) -> None:
        client_ip = request.client.host if request.client and request.client.host else "unknown"
        limiter.check(bucket, client_ip)

    return _dependency
