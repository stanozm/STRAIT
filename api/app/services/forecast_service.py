"""Forecast service"""

from __future__ import annotations

import logging
import time
from math import isfinite

import numpy as np

from app.domain.calibration import (
    compute_calibration,
    compute_epsilon,
    validate_predictions,
)
from app.domain.entities import (
    ForecastOutcome,
    ForecastSummary,
    ProjectData,
    WarmupReport,
)
from app.domain.features.sequences import build_sequence_set, fit_scaler
from app.domain.forecast.rollout import recursive_rollout
from app.domain.ports import LoadedModel, ModelAdapter, ModelStore, RuntimeLock
from app.domain.protocol import FORECAST_PROTOCOL as PROTOCOL
from app.errors import (
    InsufficientHistoryError,
    InvalidParameterError,
    PredictionError,
    TaskNotSupportedError,
)
from app.services.feature_engineering_service import FeatureEngineeringService

logger = logging.getLogger(__name__)


class ForecastService:
    """Recursive horizon-day forecast of daily failure counts."""

    def __init__(
        self,
        features: FeatureEngineeringService,
        adapter: ModelAdapter,
        store: ModelStore,
        lock: RuntimeLock,
    ) -> None:
        self._features = features
        self._adapter = adapter
        self._store = store
        self._lock = lock

    def forecast(
        self,
        project: ProjectData,
        horizon: int | None = None,
        model_id: str | None = None,
    ) -> ForecastOutcome:
        if horizon is None:
            horizon = PROTOCOL.horizon_default
        if (
            isinstance(horizon, bool)
            or not isinstance(horizon, int)
            or not (PROTOCOL.horizon_min <= horizon <= PROTOCOL.horizon_max)
        ):
            raise InvalidParameterError(
                f"horizon must be an integer between {PROTOCOL.horizon_min} and "
                f"{PROTOCOL.horizon_max} (got {horizon})"
            )

        with self._lock:
            started = time.perf_counter()
            loaded = self._resolve_model(model_id)

            series = self._features.build_daily_series(project, loaded.descriptor.feature_set)
            if series.n_days < PROTOCOL.min_history_days:
                raise InsufficientHistoryError(
                    f"project '{project.project_id}' has {series.n_days} days of "
                    f"history; forecast protocol '{PROTOCOL.protocol_id}' requires "
                    f"at least {PROTOCOL.min_history_days}"
                )

            n_history_sequences = series.n_days - PROTOCOL.lookback
            n_warmup = max(
                PROTOCOL.min_warmup_sequences,
                int(n_history_sequences * PROTOCOL.warmup_fraction_of_history),
            )
            scaler = fit_scaler(series, PROTOCOL.scaler_fit_day_fraction)
            sequences = build_sequence_set(
                series,
                scaler,
                lookback=PROTOCOL.lookback,
                anchor_windows=PROTOCOL.anchor_windows,
                trailing_sequences=n_warmup,
            )
            warmup_inputs, warmup_targets = sequences.X, sequences.y

            fitted = self._adapter.adapt(loaded, PROTOCOL.fit, warmup_inputs, warmup_targets)
            warmup_predictions = validate_predictions(
                fitted.predict(warmup_inputs), len(warmup_inputs)
            )
            calibration = compute_calibration(
                warmup_targets, warmup_predictions, PROTOCOL.calibration_clip
            )
            epsilon = compute_epsilon(
                warmup_targets,
                rate_factor=PROTOCOL.epsilon_rate_factor,
                clip=PROTOCOL.epsilon_clip,
                zero_rate_value=PROTOCOL.epsilon_zero_rate,
            )

            def predict_window(window: np.ndarray) -> float:
                return float(validate_predictions(fitted.predict(window), len(window))[0])

            forecast_days = recursive_rollout(
                predict_fn=predict_window,
                series=series,
                scaler=scaler,
                calibration=calibration,
                epsilon=epsilon,
                horizon=horizon,
                initial_window=sequences.next_window,
                anchor_windows=PROTOCOL.anchor_windows,
            )

            total = sum(day.prediction for day in forecast_days)
            if not isfinite(total):
                raise PredictionError("Forecast total exceeds the numeric range.")
            warmup_total = sum(warmup_targets)
            outcome = ForecastOutcome(
                model=loaded.descriptor,
                protocol_id=PROTOCOL.protocol_id,
                project=project,
                n_events_used=series.n_events_used,
                n_days=series.n_days,
                first_day=series.first_day,
                last_day=series.last_day,
                warmup=WarmupReport(
                    n_sequences=len(warmup_inputs),
                    first_day=int(sequences.target_days[0]),
                    last_day=int(sequences.target_days[-1]),
                    total_failures=float(warmup_total),
                    mean_daily_failures=float(warmup_total / len(warmup_targets)),
                    calibration=calibration,
                    epsilon=epsilon,
                ),
                summary=ForecastSummary(
                    horizon=horizon,
                    total_predicted_failures=float(total),
                    mean_daily_failures=float(total / horizon),
                    max_daily_failures=float(max(day.prediction for day in forecast_days)),
                    active_days=sum(1 for day in forecast_days if day.prediction > 0.0),
                ),
                days=forecast_days,
            )
            logger.info(
                "forecast[%s]: model=%s horizon=%d total=%.3f active_days=%d (%.1fs)",
                project.project_id,
                loaded.model_id,
                horizon,
                outcome.summary.total_predicted_failures,
                outcome.summary.active_days,
                time.perf_counter() - started,
            )
            return outcome

    def _resolve_model(self, model_id: str | None) -> LoadedModel:
        loaded = self._store.load(model_id or self._store.default_model_id)
        if "forecast" not in loaded.descriptor.supported_tasks:
            raise TaskNotSupportedError(f"model '{loaded.model_id}' does not support forecasting")
        return loaded
