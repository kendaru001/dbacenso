from __future__ import annotations

from typing import Literal
from uuid import UUID
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, field_validator


class DeviceRegisterRequest(BaseModel):
    """Payload enviado al abrir censo://reg?token=<6_chars> o ingresar el código manual."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    invitation_token: str = Field(
        ...,
        min_length=6,
        max_length=6,
        pattern=r"^[A-Z0-9]{6}$",
        description="Token temporal de un solo uso de 6 caracteres alfanuméricos.",
        examples=["A7K9M2"],
    )
    brigadista_name: str = Field(
        ...,
        min_length=2,
        max_length=120,
        examples=["María López"],
    )
    device_model: str = Field(..., min_length=1, max_length=120, examples=["Xiaomi Redmi 14C"])
    os_name: str = Field(default="Android", min_length=1, max_length=32)
    os_version: str = Field(..., min_length=1, max_length=32, examples=["14"])
    app_version: str = Field(..., min_length=1, max_length=32, examples=["1.0.0"])

    @field_validator("invitation_token", mode="before")
    @classmethod
    def normalize_token(cls, v: object) -> object:
        if isinstance(v, str):
            return v.strip().upper()
        return v


class CampaignSummary(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    code: str
    name: str
    municipality: str


class DeviceRegisterResponse(BaseModel):
    """Retorna el Bearer token criptográfico de 40 caracteres (emitido una única vez)."""

    model_config = ConfigDict(extra="forbid")

    device_id: UUID
    device_token: str = Field(
        ...,
        min_length=40,
        max_length=40,
        description="Token Bearer criptográfico de 40 caracteres para almacenar en EncryptedSharedPreferences.",
    )
    token_type: Literal["Bearer"] = "Bearer"
    brigadista_name: str
    group_id: UUID
    group_name: str
    campaign: CampaignSummary
    registered_at: AwareDatetime
