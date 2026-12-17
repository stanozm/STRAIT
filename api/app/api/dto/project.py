"""JSON transport for issue rows produced by STRAIT."""

from __future__ import annotations

from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, FiniteFloat

from app.domain.features.schema import MAX_PROJECT_DAY
from app.domain.protocol import FORECAST_PROTOCOL


class IssueRow(BaseModel):
    """Numeric issue columns used by the serving pipeline, in CSV spelling."""

    model_config = ConfigDict(strict=True, extra="ignore")

    # Bound the day index before preprocessing allocates a dense daily grid.
    DaysSinceStart: Annotated[int, Field(ge=0, le=MAX_PROJECT_DAY)]
    TBF: Annotated[FiniteFloat, Field(ge=0)]
    DaysSinceLastFailure: FiniteFloat
    TitleLength: FiniteFloat
    DescriptionLength: FiniteFloat
    ActiveIssues: FiniteFloat
    DayOfWeek: FiniteFloat
    IsWeekend: FiniteFloat
    LagTBF1: FiniteFloat
    LagTBF2: FiniteFloat
    LagTBF3: FiniteFloat
    RollingStdTBF: FiniteFloat


class ProjectRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: Literal["neural-issue-features-v1"]
    project_id: Annotated[str, Field(min_length=1)]
    tbf_unit: Literal["Hours"]
    rows: Annotated[list[IssueRow], Field(min_length=1, description="Issue rows in source order.")]
    model_id: str | None = None


class ForecastRequest(ProjectRequest):
    horizon: Annotated[
        int,
        Field(strict=True, ge=FORECAST_PROTOCOL.horizon_min, le=FORECAST_PROTOCOL.horizon_max),
    ] = FORECAST_PROTOCOL.horizon_default
