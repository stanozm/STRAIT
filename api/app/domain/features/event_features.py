"""Event-level derived features."""

from __future__ import annotations

import numpy as np
import pandas as pd


def add_derived_event_features(events: pd.DataFrame) -> pd.DataFrame:
    df = events.copy()
    df["TBF_diff"] = df["TBF"].diff().fillna(0)
    df["ActiveIssues_diff"] = df["ActiveIssues"].diff().fillna(0)
    df["DaysSinceLastFailure_log"] = np.log1p(df["DaysSinceLastFailure"])
    df["Prev_TBF_is_zero"] = (df["LagTBF1"] == 0).astype(int)
    df["Zero_Failure_Streak"] = df["Prev_TBF_is_zero"].rolling(window=3, min_periods=1).sum()
    df["RollingStdTBF_safe"] = df["RollingStdTBF"].shift(1).fillna(0)
    return df
