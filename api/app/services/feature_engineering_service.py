"""Feature engineering orchestration: ``ProjectData`` -> ``DailySeries``."""

from __future__ import annotations

import logging
import time

import numpy as np

from app.domain.entities import DailySeries, ProjectData
from app.domain.features.daily_aggregation import (
    add_failure_features,
    aggregate_to_daily,
)
from app.domain.features.event_features import add_derived_event_features
from app.domain.features.schema import (
    CANONICAL_FEATURE_SET,
    DERIVED_EVENT_COLUMNS,
    EVENT_NUMERIC_COLUMNS,
    scaled_columns_for,
)
from app.domain.features.validation import validate_issue_events

#: Event + derived columns aggregated daily.
_AGGREGATION_COLUMNS = list(EVENT_NUMERIC_COLUMNS + DERIVED_EVENT_COLUMNS)

logger = logging.getLogger(__name__)


class FeatureEngineeringService:
    """Builds the unscaled daily feature matrix for one project."""

    def build_daily_series(
        self, project: ProjectData, feature_set: str = CANONICAL_FEATURE_SET
    ) -> DailySeries:
        started = time.perf_counter()
        feature_columns = scaled_columns_for(feature_set)

        events = validate_issue_events(project.events)

        events = add_derived_event_features(events)
        daily = aggregate_to_daily(events, _AGGREGATION_COLUMNS)
        daily = add_failure_features(daily)
        n_events = len(events)

        logger.info(
            "features[%s]: %d events, %d days | total %.2fs",
            project.project_id,
            n_events,
            len(daily.index),
            time.perf_counter() - started,
        )

        return DailySeries(
            day_values=np.asarray(daily.index),
            features=daily[list(feature_columns)],
            failure_count=daily["failure_count"].to_numpy(dtype=np.float64),
            n_events_used=n_events,
        )
