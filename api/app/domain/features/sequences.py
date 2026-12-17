"""Sequence construction: scaling, lookback windows, anchor appending."""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np
from sklearn.preprocessing import MinMaxScaler

from app.errors import ProjectValidationError

from ..entities import DailySeries
from .anchors import compute_anchor_matrix


@dataclass
class SequenceSet:
    """Model-ready sequences for one project.

    ``X``: n_sequences, lookback, n_scaled_features + n_anchor_windows
    ``y``: the observed report count for each target day.
    ``target_days``: absolute day value of each sequence's target day.
    ``next_window``: the last observed lookback window for forecasting the next day.
    """

    X: np.ndarray
    y: np.ndarray
    target_days: np.ndarray
    next_window: np.ndarray


def fit_scaler(series: DailySeries, day_fraction: float) -> MinMaxScaler:
    """Fit a MinMax scaler on the first ``day_fraction`` of days (0 < f <= 1)."""
    features = series.features.to_numpy(dtype=np.float64)
    if not np.isfinite(features).all():
        raise ProjectValidationError("Derived project features must be finite.")
    n_fit_days = max(1, int(series.n_days * day_fraction))
    with np.errstate(over="ignore", invalid="ignore"):
        scaler = MinMaxScaler().fit(features[:n_fit_days])
    if not np.isfinite(scaler.data_range_).all():
        raise ProjectValidationError("Project features exceed the model's numeric range.")
    return scaler


def scale_features(scaler: MinMaxScaler, features: np.ndarray) -> np.ndarray:
    """Scale observed features to the dtype used by the model."""
    with np.errstate(over="ignore", invalid="ignore"):
        scaled = scaler.transform(features).astype(np.float32)
    if not np.isfinite(scaled).all():
        raise ProjectValidationError("Project features exceed the model's numeric range.")
    return scaled


def build_sequence_set(
    series: DailySeries,
    scaler: MinMaxScaler,
    lookback: int = 7,
    anchor_windows: tuple[int, ...] = (28, 91),
    *,
    trailing_sequences: int | None = None,
) -> SequenceSet:
    """Build windows for the target days, optionally keeping only the latest ones."""
    features = series.features.to_numpy(dtype=np.float64)
    counts = np.asarray(series.failure_count, dtype=np.float64)
    scaled = scale_features(scaler, features)
    anchors = compute_anchor_matrix(counts, anchor_windows)
    model_rows = np.concatenate([scaled, anchors], axis=1)

    first_target = lookback
    if trailing_sequences is not None:
        first_target = max(lookback, len(counts) - trailing_sequences)
    windows = np.stack(
        [model_rows[day - lookback : day] for day in range(first_target, len(counts))]
    )
    return SequenceSet(
        X=windows,
        y=counts[first_target:].copy(),
        target_days=np.asarray(series.day_values[first_target:]),
        next_window=model_rows[-lookback:].copy(),
    )
