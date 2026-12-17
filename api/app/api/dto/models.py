"""DTOs for model discovery."""

from __future__ import annotations

from pydantic import BaseModel


class ModelDescriptorDto(BaseModel):
    model_id: str
    model_family: str
    protocol: str
    feature_set: str
    artifact_sha256: str
    target: str
    supported_tasks: list[str]
    is_default: bool


class ModelListResponse(BaseModel):
    default_model_id: str
    models: list[ModelDescriptorDto]
