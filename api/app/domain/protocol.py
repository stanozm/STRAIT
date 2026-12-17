"""Frozen serving-protocol constants.

Both protocols are based on the thesis evaluation procedure.

``EVALUATION_PROTOCOL`` runs the one-day-ahead backtest. The parity tests
compare its results with the saved reference predictions in
``tests/fixtures/reference_predictions__universal_lstm_anchored.npz``.

``FORECAST_PROTOCOL`` — recursive multi-step forecast of
future daily failure counts. Same warm-up fine-tuning, calibration and
epsilon rules as ``EVALUATION_PROTOCOL``, applied to a trailing warm-up window of the
full history, followed by a recursive rollout over the requested horizon.
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class FitSpec:
    """Warm-up fine-tuning settings.

    The saved reference predictions use this sequence:
    ``set_random_seed`` -> ``clone_model`` -> ``set_weights`` -> ``compile``
    -> ``fit``.
    """

    epochs: int = 10
    batch_size: int = 16
    learning_rate: float = 1e-4
    seed: int = 42


@dataclass(frozen=True)
class EvaluationProtocol:
    """Backtest protocol"""

    protocol_id: str = "eval"
    #: Days per input sequence.
    lookback: int = 7
    #: Rolling windows of the level anchors (unscaled, appended to sequences).
    anchor_windows: tuple[int, int] = (28, 91)
    #: MinMax scaler fitted on the first 80% of days (no clipping).
    scaler_fit_day_fraction: float = 0.80
    #: First 80% of sequences are train, last 20% are test.
    sequence_split_fraction: float = 0.80
    #: Leading 20% of the test block is the warm-up fine-tune window.
    fine_tune_fraction_of_test: float = 0.20
    min_fine_tune_sequences: int = 5
    min_history_days: int = 40
    fit: FitSpec = FitSpec()
    #: Calibration = sum(y_ft) / max(sum(warmup_preds), 1e-6), clipped.
    calibration_clip: tuple[float, float] = (0.5, 2.0)
    #: Epsilon = 0.15 * mean(y_ft), clipped; predictions below it are zeroed.
    epsilon_rate_factor: float = 0.15
    epsilon_clip: tuple[float, float] = (0.005, 0.10)
    epsilon_zero_rate: float = 0.005


@dataclass(frozen=True)
class ForecastProtocol:
    """Recursive forecast protocol"""

    protocol_id: str = "forecast"
    lookback: int = 7
    anchor_windows: tuple[int, int] = (28, 91)
    scaler_fit_day_fraction: float = 1.0
    warmup_fraction_of_history: float = 0.20
    min_warmup_sequences: int = 5
    min_history_days: int = 35
    fit: FitSpec = FitSpec()
    calibration_clip: tuple[float, float] = (0.5, 2.0)
    epsilon_rate_factor: float = 0.15
    epsilon_clip: tuple[float, float] = (0.005, 0.10)
    epsilon_zero_rate: float = 0.005
    horizon_default: int = 30
    horizon_min: int = 1
    horizon_max: int = 90


EVALUATION_PROTOCOL = EvaluationProtocol()
FORECAST_PROTOCOL = ForecastProtocol()
