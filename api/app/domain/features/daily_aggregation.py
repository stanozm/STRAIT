from __future__ import annotations

import numpy as np
import pandas as pd


def aggregate_to_daily(events: pd.DataFrame, feature_columns: list[str]) -> pd.DataFrame:
    """Average issue features by day and fill gaps with zero counts and prior features."""
    events_by_day = events.groupby("DaysSinceStart")
    mean_by_feature = {column: "mean" for column in feature_columns}
    observed_daily = events_by_day.agg(mean_by_feature)
    observed_daily["failure_count"] = events_by_day.size()
    all_days = np.arange(
        int(events["DaysSinceStart"].min()),
        int(events["DaysSinceStart"].max()) + 1,
    )
    daily = observed_daily.reindex(all_days)
    daily["failure_count"] = daily["failure_count"].fillna(0)
    daily = daily.ffill().fillna(0)
    return daily


def add_failure_features(daily: pd.DataFrame) -> pd.DataFrame:
    """Add lagged counts and rolling means that exclude the current day."""
    daily_with_features = daily.copy()
    failure_counts = daily_with_features["failure_count"]
    for lag in (1, 2, 3, 7, 14):
        daily_with_features[f"failures_lag{lag}"] = failure_counts.shift(lag).fillna(0)
    prior_counts = failure_counts.shift(1)
    daily_with_features["failures_roll7"] = prior_counts.rolling(7, min_periods=1).mean().fillna(0)
    daily_with_features["failures_roll30"] = prior_counts.rolling(30, min_periods=1).mean().fillna(0)
    return daily_with_features
