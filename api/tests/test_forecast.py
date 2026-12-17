"""Forecast protocol behaviour: bounds, insufficient history, determinism,
sanity, and equivalence of the numpy rollout formulas with the verified pandas
history path."""

from __future__ import annotations

import numpy as np
import pandas as pd
import pytest

from app.domain.entities import ProjectData
from app.domain.features.anchors import anchor_row, compute_anchor_matrix
from app.domain.features.schema import (
    FAILURE_FEATURE_COLUMNS,
    REQUIRED_ISSUE_COLUMNS,
)
from app.domain.features.sequences import build_sequence_set, fit_scaler
from app.domain.forecast.rollout import failure_feature_row, recursive_rollout
from app.errors import InsufficientHistoryError, InvalidParameterError
from conftest import TILCK


@pytest.mark.parametrize("horizon", [0, 91, True, 1.9])
def test_invalid_horizons(container, project_loader, horizon):
    project = project_loader(TILCK)
    with pytest.raises(InvalidParameterError, match="horizon must be an integer"):
        container.forecast.forecast(project, horizon=horizon)


@pytest.mark.parametrize(
    ("service_name", "method_name"),
    [("evaluation", "evaluate"), ("forecast", "forecast")],
)
def test_insufficient_history(container, service_name, method_name):
    events = pd.DataFrame({column: [1.0] for column in REQUIRED_ISSUE_COLUMNS})
    project = ProjectData("tiny", "tiny.csv", events)
    service = getattr(container, service_name)
    with pytest.raises(InsufficientHistoryError, match="requires at least"):
        getattr(service, method_name)(project)


def test_forecast_deterministic_and_sane(container, project_loader):
    project = project_loader(TILCK)
    first = container.forecast.forecast(project, horizon=10)
    second = container.forecast.forecast(project, horizon=10)

    assert [day.prediction for day in first.days] == [
        day.prediction for day in second.days
    ]
    assert [day.step for day in first.days] == list(range(1, 11))
    assert all(day.prediction >= 0.0 for day in first.days)
    assert all(np.isfinite(day.prediction) for day in first.days)
    assert first.days[0].day == first.last_day + 1
    assert first.days[-1].day == first.last_day + 10
    assert first.summary.horizon == 10
    assert first.summary.total_predicted_failures == pytest.approx(
        sum(day.prediction for day in first.days)
    )


def test_numpy_rollout_features_match_pandas_history(container, project_loader):
    """Check that rollout features match pandas preprocessing on observed days."""
    series = container.features.build_daily_series(project_loader(TILCK))
    counts = np.asarray(series.failure_count)
    history = series.features[list(FAILURE_FEATURE_COLUMNS)].to_numpy()
    anchors = compute_anchor_matrix(counts)

    for t in range(series.n_days):
        np.testing.assert_allclose(
            failure_feature_row(counts, t), history[t], rtol=0, atol=1e-9
        )
        np.testing.assert_allclose(
            anchor_row(counts, t), anchors[t], rtol=0, atol=1e-9
        )

def test_recursive_forecast_starts_with_the_last_seven_observed_days(container, project_loader):
    series = container.features.build_daily_series(project_loader(TILCK))
    scaler = fit_scaler(series, 1.0)
    windows = []

    def predict(window):
        windows.append(window.copy())
        return 0.5

    full_history = build_sequence_set(series, scaler)
    warmup = build_sequence_set(series, scaler, trailing_sequences=5)
    np.testing.assert_array_equal(warmup.X, full_history.X[-5:])
    np.testing.assert_array_equal(warmup.y, full_history.y[-5:])
    np.testing.assert_array_equal(warmup.target_days, full_history.target_days[-5:])
    recursive_rollout(
        predict, series, scaler, calibration=1.0, epsilon=0.0, horizon=3,
        initial_window=warmup.next_window,
    )
    scaled = scaler.transform(series.features.to_numpy(dtype=np.float64)).astype(np.float32)
    counts = series.failure_count
    expected = np.column_stack([scaled[-7:], compute_anchor_matrix(counts)[-7:]])
    np.testing.assert_array_equal(windows[0][0], expected)
    np.testing.assert_array_equal(windows[1][0, :-1], expected[1:])
    # The third forecast's newest feature row incorporates the first prediction
    # through its lag-1 feature, under the same shift as notebook preprocessing.
    lag_one_column = series.features.columns.get_loc("failures_lag1")
    expected_lag = np.float32(0.5 * scaler.scale_[lag_one_column] + scaler.min_[lag_one_column])
    assert windows[2][0, -1, lag_one_column] == expected_lag
