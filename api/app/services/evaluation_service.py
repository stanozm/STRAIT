"""Evaluation backtest service."""

from __future__ import annotations

import logging
import time
from math import isfinite

from sklearn.metrics import mean_absolute_error, root_mean_squared_error

from app.domain.calibration import (
    apply_calibration_and_epsilon,
    compute_calibration,
    compute_epsilon,
    validate_predictions,
)
from app.domain.entities import (
    EvaluatedDay,
    EvaluationOutcome,
    Metrics,
    ProjectData,
    WarmupReport,
)
from app.domain.features.sequences import build_sequence_set, fit_scaler
from app.domain.ports import LoadedModel, ModelAdapter, ModelStore, RuntimeLock
from app.domain.protocol import EVALUATION_PROTOCOL as PROTOCOL
from app.errors import InsufficientHistoryError, PredictionError, TaskNotSupportedError
from app.services.feature_engineering_service import FeatureEngineeringService

logger = logging.getLogger(__name__)


class EvaluationService:
    """One-day-ahead backtest over the trailing part of a project's history."""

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

    def evaluate(self, project: ProjectData, model_id: str | None = None) -> EvaluationOutcome:
        with self._lock:
            started = time.perf_counter()
            loaded = self._resolve_model(model_id)

            series = self._features.build_daily_series(project, loaded.descriptor.feature_set)
            if series.n_days < PROTOCOL.min_history_days:
                raise InsufficientHistoryError(
                    f"project '{project.project_id}' has {series.n_days} days of "
                    f"history; evaluation protocol '{PROTOCOL.protocol_id}' requires "
                    f"at least {PROTOCOL.min_history_days}"
                )

            scaler = fit_scaler(series, PROTOCOL.scaler_fit_day_fraction)
            sequences = build_sequence_set(
                series,
                scaler,
                lookback=PROTOCOL.lookback,
                anchor_windows=PROTOCOL.anchor_windows,
            )

            split = int(len(sequences.X) * PROTOCOL.sequence_split_fraction)
            test_inputs, test_targets = sequences.X[split:], sequences.y[split:]
            cut = max(
                PROTOCOL.min_fine_tune_sequences,
                int(len(test_inputs) * PROTOCOL.fine_tune_fraction_of_test),
            )
            warmup_inputs, warmup_targets = test_inputs[:cut], test_targets[:cut]
            evaluation_inputs, evaluation_targets = test_inputs[cut:], test_targets[cut:]
            if len(evaluation_inputs) == 0:
                raise InsufficientHistoryError(
                    f"project '{project.project_id}' leaves no evaluation days "
                    f"after the warm-up window; more history is required"
                )

            fitted = self._adapter.adapt(loaded, PROTOCOL.fit, warmup_inputs, warmup_targets)
            raw_predictions = validate_predictions(
                fitted.predict(evaluation_inputs), len(evaluation_inputs)
            )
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
            predictions, epsilon_zeroed = apply_calibration_and_epsilon(
                raw_predictions, calibration, epsilon
            )

            mae = mean_absolute_error(evaluation_targets, predictions)
            rmse = root_mean_squared_error(evaluation_targets, predictions)
            if not isfinite(mae) or not isfinite(rmse):
                raise PredictionError("Evaluation metrics exceed the numeric range.")

            eval_days = sequences.target_days[split + cut :]
            days = [
                EvaluatedDay(
                    day=int(day),
                    target=float(target),
                    prediction=float(prediction),
                    raw_prediction=float(raw),
                    epsilon_zeroed=bool(was_zeroed),
                )
                for day, target, prediction, raw, was_zeroed in zip(
                    eval_days, evaluation_targets, predictions, raw_predictions, epsilon_zeroed
                )
            ]

            warmup_total = sum(warmup_targets)
            outcome = EvaluationOutcome(
                model=loaded.descriptor,
                protocol_id=PROTOCOL.protocol_id,
                project=project,
                n_events_used=series.n_events_used,
                n_days=series.n_days,
                first_day=series.first_day,
                last_day=series.last_day,
                warmup=WarmupReport(
                    n_sequences=int(len(warmup_inputs)),
                    first_day=int(sequences.target_days[split]),
                    last_day=int(sequences.target_days[split + cut - 1]),
                    total_failures=float(warmup_total),
                    mean_daily_failures=float(warmup_total / len(warmup_targets)),
                    calibration=calibration,
                    epsilon=epsilon,
                ),
                metrics=Metrics(mae=mae, rmse=rmse),
                days=days,
            )
            logger.info(
                "evaluate[%s]: model=%s eval_days=%d MAE=%.4f RMSE=%.4f (%.1fs)",
                project.project_id,
                loaded.model_id,
                len(days),
                outcome.metrics.mae,
                outcome.metrics.rmse,
                time.perf_counter() - started,
            )
            return outcome

    def _resolve_model(self, model_id: str | None) -> LoadedModel:
        loaded = self._store.load(model_id or self._store.default_model_id)
        if "evaluate" not in loaded.descriptor.supported_tasks:
            raise TaskNotSupportedError(f"model '{loaded.model_id}' does not support evaluation")
        return loaded
