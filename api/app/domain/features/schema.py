"""Canonical data contract.

Event and derived columns are aggregated before scaling. The two unscaled
anchors are appended when sequences are built.
"""

CANONICAL_FEATURE_SET = "anchored_25_no_text"
#: Bound the size of the daily grid built from issue rows.
MAX_PROJECT_DAY = 36_525

EVENT_NUMERIC_COLUMNS: tuple[str, ...] = (
    "DaysSinceLastFailure",
    "TitleLength",
    "DescriptionLength",
    "ActiveIssues",
    "DayOfWeek",
    "IsWeekend",
    "LagTBF1",
    "LagTBF2",
    "LagTBF3",
    "RollingStdTBF",
)

DERIVED_EVENT_COLUMNS: tuple[str, ...] = (
    "TBF_diff",
    "ActiveIssues_diff",
    "DaysSinceLastFailure_log",
    "Prev_TBF_is_zero",
    "Zero_Failure_Streak",
    "RollingStdTBF_safe",
)

FAILURE_FEATURE_COLUMNS: tuple[str, ...] = (
    "failures_lag1",
    "failures_lag2",
    "failures_lag3",
    "failures_lag7",
    "failures_lag14",
    "failures_roll7",
    "failures_roll30",
)

ANCHOR_COLUMNS: tuple[str, ...] = ("anchor_28", "anchor_91")

#: 23 MinMax-scaled model inputs, in frozen order.
SCALED_FEATURE_COLUMNS: tuple[str, ...] = (
    EVENT_NUMERIC_COLUMNS + DERIVED_EVENT_COLUMNS + FAILURE_FEATURE_COLUMNS
)

#: Full ``anchored_25_no_text`` contract
MODEL_INPUT_COLUMNS: tuple[str, ...] = SCALED_FEATURE_COLUMNS + ANCHOR_COLUMNS


FEATURE_SET_CONTRACTS: dict[str, tuple[str, ...]] = {
    CANONICAL_FEATURE_SET: MODEL_INPUT_COLUMNS,
}


def scaled_columns_for(feature_set_id: str) -> tuple[str, ...]:
    """The MinMax-scalable block of a feature set.

    Raises ``KeyError`` for an unknown feature set, callers must not be able to
    silently train/serve on a column order the pipeline never verified.
    """
    contract = FEATURE_SET_CONTRACTS[feature_set_id]
    anchors = set(ANCHOR_COLUMNS)
    return tuple(column for column in contract if column not in anchors)


REQUIRED_ISSUE_COLUMNS: tuple[str, ...] = ("TBF", "DaysSinceStart") + EVENT_NUMERIC_COLUMNS
