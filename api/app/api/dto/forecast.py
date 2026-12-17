"""DTOs for the forecast endpoint (protocol ``forecast``)."""

from __future__ import annotations

from pydantic import BaseModel

from .common import ModelInfoDto, ProjectSummaryDto, WarmupInfoDto


class ForecastDayDto(BaseModel):
    step: int
    day: int
    prediction: float
    raw_prediction: float


class ForecastSummaryDto(BaseModel):
    horizon: int
    total_predicted_failures: float
    mean_daily_failures: float
    max_daily_failures: float
    active_days: int


class ForecastResponse(BaseModel):
    model: ModelInfoDto
    project: ProjectSummaryDto
    protocol: str
    warmup: WarmupInfoDto
    summary: ForecastSummaryDto
    days: list[ForecastDayDto]
