"""Prediction validation and post-processing rules."""

from __future__ import annotations

import numpy as np

from app.errors import PredictionError


def validate_predictions(predictions: np.ndarray, expected_count: int) -> np.ndarray:
    """Require one finite raw prediction per input window."""
    values = np.asarray(predictions)
    if values.shape != (expected_count,) or not np.isfinite(values).all():
        raise PredictionError("Model must return one finite prediction per input window.")
    return values


def compute_calibration(
    warmup_targets: np.ndarray,
    warmup_predictions: np.ndarray,
    clip: tuple[float, float],
) -> float:
    """Clip the observed-to-predicted warm-up total ratio to the given bounds."""
    with np.errstate(over="ignore", invalid="ignore"):
        predicted_total = float(np.sum(warmup_predictions))
    if not np.isfinite(predicted_total):
        raise PredictionError("Model warm-up prediction total exceeds the numeric range.")
    denominator = max(predicted_total, 1e-6)
    return float(np.clip(float(np.sum(warmup_targets)) / denominator, *clip))


def compute_epsilon(
    warmup_targets: np.ndarray,
    rate_factor: float,
    clip: tuple[float, float],
    zero_rate_value: float,
) -> float:
    """Scale and clip the warm-up mean, or use the fallback for a zero rate."""
    mean_rate = float(np.mean(warmup_targets))
    if mean_rate > 0:
        return float(np.clip(rate_factor * mean_rate, *clip))
    return float(zero_rate_value)


def apply_calibration_and_epsilon(
    raw_predictions: np.ndarray,
    calibration: float,
    epsilon: float,
) -> tuple[np.ndarray, np.ndarray]:
    """Return calibrated predictions and the mask used to zero them."""
    with np.errstate(over="ignore", invalid="ignore"):
        calibrated = np.asarray(raw_predictions, dtype=np.float64) * calibration
    if not np.isfinite(calibrated).all():
        raise PredictionError("Calibrated predictions exceed the numeric range.")
    zeroed = calibrated < epsilon
    return np.where(zeroed, 0.0, calibrated), zeroed
