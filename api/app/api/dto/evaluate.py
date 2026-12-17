"""DTOs for the evaluation endpoint (protocol ``eval``)."""

from __future__ import annotations

from pydantic import BaseModel

from .common import ModelInfoDto, ProjectSummaryDto, WarmupInfoDto


class EvaluateMetricsDto(BaseModel):
    n_days: int
    mae: float
    rmse: float


class EvaluatedDayDto(BaseModel):
    day: int
    target: float
    prediction: float
    raw_prediction: float
    epsilon_zeroed: bool


class EvaluateResponse(BaseModel):
    model: ModelInfoDto
    project: ProjectSummaryDto
    protocol: str
    warmup: WarmupInfoDto
    metrics: EvaluateMetricsDto
    days: list[EvaluatedDayDto]
