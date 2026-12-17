"""Level anchors.

``compute_anchor_matrix`` is the pandas history path
``anchor_row`` is the numpy equivalent
"""

from __future__ import annotations

import numpy as np
import pandas as pd


def compute_anchor_matrix(
    failure_counts: np.ndarray, windows: tuple[int, ...] = (28, 91)
) -> np.ndarray:
    prior_counts = pd.Series(np.asarray(failure_counts, dtype=np.float64)).shift(1)
    return np.stack(
        [
            np.log1p(prior_counts.rolling(window_size, min_periods=1).mean()).fillna(0).values
            for window_size in windows
        ],
        axis=1,
    )


def anchor_row(
    failure_counts: np.ndarray, day_index: int, windows: tuple[int, ...] = (28, 91)
) -> np.ndarray:
    values = np.zeros(len(windows), dtype=np.float64)
    if day_index > 0:
        for anchor_index, window_size in enumerate(windows):
            window_start = max(0, day_index - window_size)
            values[anchor_index] = np.log1p(failure_counts[window_start:day_index].mean())
    return values
