from __future__ import annotations

import math
import threading
import time
from collections import defaultdict, deque

from fastapi import Request

from app.core.exceptions import ApiException


class InMemoryRateLimiter:
    """Limitador por ventana deslizante en memoria con cota de claves y bloqueo exponencial."""

    def __init__(self, max_requests: int, window_seconds: int, max_tracked_keys: int = 10_000) -> None:
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self.max_tracked_keys = max_tracked_keys
        self._hits: dict[tuple[str, str], deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def check(self, bucket: str, client_key: str) -> None:
        now = time.monotonic()
        cutoff = now - self.window_seconds
        key = (bucket, client_key)
        with self._lock:
            if key not in self._hits and len(self._hits) >= self.max_tracked_keys:
                self._evict_stale_locked(cutoff)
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

    def _evict_stale_locked(self, cutoff: float) -> None:
        stale = [k for k, q in self._hits.items() if not q or q[-1] <= cutoff]
        for k in stale:
            self._hits.pop(k, None)
        while len(self._hits) >= self.max_tracked_keys:
            oldest = next(iter(self._hits), None)
            if oldest is None:
                break
            self._hits.pop(oldest, None)

    def reset(self) -> None:
        with self._lock:
            self._hits.clear()


class ExponentialAccountLockout:
    """Bloqueo exponencial por cuenta/objetivo ante intentos fallidos distribuidos."""

    def __init__(
        self,
        free_attempts: int = 20,
        base_lock_seconds: int = 30,
        max_lock_seconds: int = 1800,
        decay_seconds: int = 900,
        max_tracked_keys: int = 10_000,
    ) -> None:
        self.free_attempts = free_attempts
        self.base_lock_seconds = base_lock_seconds
        self.max_lock_seconds = max_lock_seconds
        self.decay_seconds = decay_seconds
        self.max_tracked_keys = max_tracked_keys
        # state[key] = (failure_count, last_failure_ts, locked_until_ts)
        self._state: dict[str, tuple[int, float, float]] = {}
        self._lock = threading.Lock()

    def ensure_not_locked(self, key: str) -> None:
        now = time.monotonic()
        with self._lock:
            entry = self._state.get(key)
            if not entry:
                return
            count, last_ts, locked_until = entry
            if now - last_ts > self.decay_seconds and locked_until <= now:
                self._state.pop(key, None)
                return
            if locked_until > now:
                retry_after = max(1, math.ceil(locked_until - now))
                raise ApiException(
                    status_code=429,
                    code="RATE_LIMIT_EXCEEDED",
                    message="Cuenta temporalmente bloqueada por múltiples intentos fallidos.",
                    details={"retry_after_seconds": retry_after},
                )

    def record_failure(self, key: str) -> None:
        now = time.monotonic()
        with self._lock:
            if key not in self._state and len(self._state) >= self.max_tracked_keys:
                oldest = next(iter(self._state), None)
                if oldest is not None:
                    self._state.pop(oldest, None)
            count, last_ts, _locked_until = self._state.get(key, (0, now, 0.0))
            if now - last_ts > self.decay_seconds:
                count = 0
            count += 1
            locked_until = 0.0
            if count >= self.free_attempts:
                exponent = min(count - self.free_attempts, 6)
                lock_dur = min(self.max_lock_seconds, self.base_lock_seconds * (2**exponent))
                locked_until = now + lock_dur
            self._state[key] = (count, now, locked_until)

    def record_success(self, key: str) -> None:
        with self._lock:
            self._state.pop(key, None)

    def reset(self) -> None:
        with self._lock:
            self._state.clear()


auth_register_limiter = InMemoryRateLimiter(max_requests=15, window_seconds=60)
admin_login_limiter = InMemoryRateLimiter(max_requests=20, window_seconds=60)
admin_account_lockout = ExponentialAccountLockout(free_attempts=20, base_lock_seconds=30)
auth_token_lockout = ExponentialAccountLockout(free_attempts=15, base_lock_seconds=60)


def extract_client_ip(request: Request) -> str:
    return request.client.host if request.client and request.client.host else "unknown"


def rate_limit_dependency(bucket: str, limiter: InMemoryRateLimiter):
    async def _dependency(request: Request) -> None:
        limiter.check(bucket, extract_client_ip(request))

    return _dependency
