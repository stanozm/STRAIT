"""Recursive multi-step rollout for the forecast protocol.

Pure domain logic: the adapted model is injected as ``predict_fn``, so the
rollout is unit-testable without Keras.

Frozen semantics:

- Exogenous (event-derived) features on future days are carried forward from
  the last observed day — identical to how the daily aggregation forward-fills
  gap days without events.
- Failure-derived features and anchors for day ``t`` are functions of the
  counts of days < ``t``; predicted days contribute their final
  prediction as the best point estimate of the realized count.
- Each future feature row is scaled with the same MinMax scaler fitted on the
  observed history, and the rolling input window always spans the ``lookback``
  days strictly before the day being predicted.
"""

from __future__ import annotations

from math import isfinite
from typing import Callable

import numpy as np
from sklearn.preprocessing import MinMaxScaler

from app.errors import PredictionError

from ..entities import DailySeries, ForecastDay
from ..features.anchors import anchor_row
from ..features.schema import FAILURE_FEATURE_COLUMNS


def exogenous_feature_count(feature_count: int) -> int:
    """Leading event columns of a scaled feature row.

    In every served feature set the last ``len(FAILURE_FEATURE_COLUMNS)``
    columns are failure-derived, so the rest are exogenous and carried forward into future days.
    """
    return feature_count - len(FAILURE_FEATURE_COLUMNS)


def failure_feature_row(counts: np.ndarray, day_index: int) -> np.ndarray:
    """Failure-derived feature values for day ``day_index``.

    Numpy equivalent of the pandas history path (identical semantics,
    including the zero fill for ``day_index < lag``); asserted equal in the test suite.
    """
    lags = [
        float(counts[day_index - lag]) if day_index >= lag else 0.0
        for lag in (1, 2, 3, 7, 14)
    ]
    roll7 = float(counts[max(0, day_index - 7) : day_index].mean()) if day_index > 0 else 0.0
    roll30 = float(counts[max(0, day_index - 30) : day_index].mean()) if day_index > 0 else 0.0
    return np.asarray(lags + [roll7, roll30], dtype=np.float64)


def recursive_rollout(
    predict_fn: Callable[[np.ndarray], float],
    series: DailySeries,
    scaler: MinMaxScaler,
    calibration: float,
    epsilon: float,
    horizon: int,
    initial_window: np.ndarray,
    anchor_windows: tuple[int, ...] = (28, 91),
) -> list[ForecastDay]:
    """Roll the adapted model forward over ``horizon`` future days."""
    n_days = series.n_days
    last_features = series.features.iloc[-1].to_numpy(dtype=np.float64)
    exogenous_last = last_features[: exogenous_feature_count(last_features.size)]
    counts = np.concatenate([np.asarray(series.failure_count, dtype=np.float64), np.zeros(horizon)])
    window = initial_window
    last_day = series.last_day

    results: list[ForecastDay] = []
    for step in range(1, horizon + 1):
        day_index = n_days + step - 1
        raw = float(predict_fn(window[None, :, :]))
        calibrated = raw * calibration
        if not isfinite(calibrated):
            raise PredictionError("Calibrated forecast exceeds the numeric range.")
        prediction = 0.0 if calibrated < epsilon else float(calibrated)
        counts[day_index] = prediction
        results.append(
            ForecastDay(
                step=step,
                day=last_day + step,
                prediction=prediction,
                raw_prediction=raw,
            )
        )
        if step == horizon:
            break
        with np.errstate(over="ignore", invalid="ignore"):
            failure_row = failure_feature_row(counts, day_index)
            if not np.isfinite(failure_row).all():
                raise PredictionError("Recursive forecast features exceed the numeric range.")
            unscaled_row = np.concatenate([exogenous_last, failure_row])[None, :]
            scaled_row = scaler.transform(unscaled_row)[0].astype(np.float32)
            anchor_values = anchor_row(counts, day_index, anchor_windows)
        new_row = np.concatenate([scaled_row, anchor_values])
        if not np.isfinite(new_row).all():
            raise PredictionError("Recursive forecast features exceed the numeric range.")
        window = np.concatenate([window[1:], new_row[None, :]], axis=0)

    return results
