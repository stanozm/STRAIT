"""Domain outcomes -> API DTOs (keeps serialization out of services)."""

from __future__ import annotations

from app.api.dto.common import ModelInfoDto, ProjectSummaryDto, WarmupInfoDto
from app.api.dto.evaluate import EvaluatedDayDto, EvaluateMetricsDto, EvaluateResponse
from app.api.dto.forecast import (
    ForecastDayDto,
    ForecastResponse,
    ForecastSummaryDto,
)
from app.api.dto.models import ModelDescriptorDto, ModelListResponse
from app.domain.entities import (
    EvaluationOutcome,
    ForecastOutcome,
    ModelDescriptor,
    WarmupReport,
)


def to_model_list_response(
    models: list[ModelDescriptor], default_model_id: str
) -> ModelListResponse:
    return ModelListResponse(
        default_model_id=default_model_id,
        models=[
            ModelDescriptorDto(
                model_id=descriptor.model_id,
                model_family=descriptor.model_family,
                protocol=descriptor.protocol,
                feature_set=descriptor.feature_set,
                artifact_sha256=descriptor.artifact_sha256,
                target=descriptor.target,
                supported_tasks=list(descriptor.supported_tasks),
                is_default=descriptor.is_default,
            )
            for descriptor in models
        ],
    )


def to_evaluate_response(outcome: EvaluationOutcome) -> EvaluateResponse:
    return EvaluateResponse(
        model=_model_info(outcome.model),
        project=_project_summary(outcome),
        protocol=outcome.protocol_id,
        warmup=_warmup_info(outcome.warmup),
        metrics=EvaluateMetricsDto(
            n_days=len(outcome.days),
            mae=outcome.metrics.mae,
            rmse=outcome.metrics.rmse,
        ),
        days=[
            EvaluatedDayDto(
                day=day.day,
                target=day.target,
                prediction=day.prediction,
                raw_prediction=day.raw_prediction,
                epsilon_zeroed=day.epsilon_zeroed,
            )
            for day in outcome.days
        ],
    )


def to_forecast_response(outcome: ForecastOutcome) -> ForecastResponse:
    return ForecastResponse(
        model=_model_info(outcome.model),
        project=_project_summary(outcome),
        protocol=outcome.protocol_id,
        warmup=_warmup_info(outcome.warmup),
        summary=ForecastSummaryDto(
            horizon=outcome.summary.horizon,
            total_predicted_failures=outcome.summary.total_predicted_failures,
            mean_daily_failures=outcome.summary.mean_daily_failures,
            max_daily_failures=outcome.summary.max_daily_failures,
            active_days=outcome.summary.active_days,
        ),
        days=[
            ForecastDayDto(
                step=day.step,
                day=day.day,
                prediction=day.prediction,
                raw_prediction=day.raw_prediction,
            )
            for day in outcome.days
        ],
    )


def _model_info(model: ModelDescriptor) -> ModelInfoDto:
    return ModelInfoDto(
        model_id=model.model_id,
        model_family=model.model_family,
        protocol=model.protocol,
        feature_set=model.feature_set,
        artifact_sha256=model.artifact_sha256,
    )


def _project_summary(outcome: EvaluationOutcome | ForecastOutcome) -> ProjectSummaryDto:
    project = outcome.project
    return ProjectSummaryDto(
        project_id=project.project_id,
        filename=project.filename,
        n_events=project.n_events,
        n_events_used=outcome.n_events_used,
        n_days=outcome.n_days,
        first_day=outcome.first_day,
        last_day=outcome.last_day,
    )


def _warmup_info(report: WarmupReport) -> WarmupInfoDto:
    return WarmupInfoDto(
        n_sequences=report.n_sequences,
        first_day=report.first_day,
        last_day=report.last_day,
        total_failures=report.total_failures,
        mean_daily_failures=report.mean_daily_failures,
        calibration=report.calibration,
        epsilon=report.epsilon,
    )
