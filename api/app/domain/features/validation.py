"""Validate the per-issue feature contract before building a daily series."""

import numpy as np
import pandas as pd

from app.domain.features.schema import MAX_PROJECT_DAY, REQUIRED_ISSUE_COLUMNS
from app.errors import ProjectValidationError


def validate_issue_events(events: pd.DataFrame) -> pd.DataFrame:
    """Return numeric issue rows in source order, preserving same-day ordering."""
    if events.empty:
        raise ProjectValidationError("Project must contain at least one issue row.")

    numeric = events.loc[:, list(REQUIRED_ISSUE_COLUMNS)].apply(pd.to_numeric, errors="coerce")
    for column in REQUIRED_ISSUE_COLUMNS:
        values = numeric[column].to_numpy(dtype=np.float64)
        invalid_values = ~np.isfinite(values) | (values < 0)
        if pd.api.types.is_bool_dtype(numeric[column]):
            invalid_values[:] = True
        expected = "a finite non-negative number"
        if column == "DaysSinceStart":
            invalid_values |= (values != np.floor(values)) | (values > MAX_PROJECT_DAY)
            expected = f"an integer from 0 to {MAX_PROJECT_DAY}"
        elif column == "DayOfWeek":
            invalid_values |= (values != np.floor(values)) | (values < 1) | (values > 7)
            expected = "an integer from 1 to 7"
        elif column == "IsWeekend":
            invalid_values |= (values != 0) & (values != 1)
            expected = "0 or 1"
        if invalid_values.any():
            row = int(invalid_values.argmax()) + 1
            raise ProjectValidationError(f"Issue row {row}: {column} must be {expected}.")

    days = numeric["DaysSinceStart"].to_numpy()
    out_of_order = days[1:] < days[:-1]
    if out_of_order.any():
        row = int(out_of_order.argmax()) + 2
        raise ProjectValidationError(
            f"Issue row {row}: DaysSinceStart must be in nondecreasing order."
        )
    return numeric
