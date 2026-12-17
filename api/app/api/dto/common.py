"""Metadata DTOs shared by evaluation and forecast responses."""

from pydantic import BaseModel


class ProjectSummaryDto(BaseModel):
    project_id: str
    filename: str
    n_events: int
    n_events_used: int
    n_days: int
    first_day: int
    last_day: int


class ModelInfoDto(BaseModel):
    model_id: str
    model_family: str
    protocol: str
    feature_set: str
    artifact_sha256: str


class WarmupInfoDto(BaseModel):
    n_sequences: int
    first_day: int
    last_day: int
    total_failures: float
    mean_daily_failures: float
    calibration: float
    epsilon: float
