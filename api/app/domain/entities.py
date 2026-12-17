"""Domain entities shared across layers (pure: pandas/numpy only)."""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np
import pandas as pd


@dataclass
class ProjectData:
    """Project issue rows from a CSV upload or JSON request, before feature validation."""

    project_id: str
    filename: str
    events: pd.DataFrame

    @property
    def n_events(self) -> int:
        return len(self.events)


@dataclass
class DailySeries:
    """Daily feature matrix for one project (unscaled, canonical order).

    ``features`` holds the MinMax-scalable columns in the served feature set's
    order, with anchors appended unscaled later. The failure count holds the raw daily failure counts; ``day_values`` the absolute day numbers
    of the full contiguous day range.
    """

    day_values: np.ndarray
    features: pd.DataFrame
    failure_count: np.ndarray
    n_events_used: int

    @property
    def n_days(self) -> int:
        return len(self.day_values)

    @property
    def first_day(self) -> int:
        return int(self.day_values[0])

    @property
    def last_day(self) -> int:
        return int(self.day_values[-1])


@dataclass
class ModelDescriptor:
    """Servable model metadata, including the protocol declared in the bundle."""

    model_id: str
    model_family: str
    protocol: str
    feature_set: str
    artifact_sha256: str
    target: str
    supported_tasks: tuple[str, ...]
    is_default: bool = False


@dataclass
class WarmupReport:
    """Summary of the warm-up fine-tune window and its derived constants."""

    n_sequences: int
    first_day: int
    last_day: int
    total_failures: float
    mean_daily_failures: float
    calibration: float
    epsilon: float


@dataclass
class Metrics:
    mae: float
    rmse: float


@dataclass
class EvaluatedDay:
    day: int
    target: float
    prediction: float
    raw_prediction: float
    epsilon_zeroed: bool


@dataclass
class EvaluationOutcome:
    model: ModelDescriptor
    #: API procedure used for this evaluation.
    protocol_id: str
    project: ProjectData
    n_events_used: int
    n_days: int
    first_day: int
    last_day: int
    warmup: WarmupReport
    metrics: Metrics
    days: list[EvaluatedDay]


@dataclass
class ForecastDay:
    step: int
    day: int
    prediction: float
    raw_prediction: float


@dataclass
class ForecastSummary:
    horizon: int
    total_predicted_failures: float
    mean_daily_failures: float
    max_daily_failures: float
    active_days: int


@dataclass
class ForecastOutcome:
    model: ModelDescriptor
    #: API procedure used for this forecast.
    protocol_id: str
    project: ProjectData
    n_events_used: int
    n_days: int
    first_day: int
    last_day: int
    warmup: WarmupReport
    summary: ForecastSummary
    days: list[ForecastDay]
