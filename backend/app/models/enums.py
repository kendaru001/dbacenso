from __future__ import annotations

from enum import Enum


class DeviceStatus(str, Enum):
    ACTIVE = "active"
    REVOKED = "revoked"


class PackageStatus(str, Enum):
    DRAFT = "draft"
    ACTIVE = "active"
    REVOKED = "revoked"
    ARCHIVED = "archived"


class SessionStatus(str, Enum):
    COMPLETED = "completed"
    VERIFIED = "verified"
    REJECTED = "rejected"


class TravelMode(str, Enum):
    WALKING = "walking"
    BICYCLE = "bicycle"
    VEHICLE = "vehicle"


class ZoneType(str, Enum):
    URBAN = "urban"
    RURAL = "rural"
    PERIURBAN = "periurban"


def enum_values(enum_cls: type[Enum]) -> list[str]:
    return [member.value for member in enum_cls]
