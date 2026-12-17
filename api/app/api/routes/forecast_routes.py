"""CSV uploads and JSON requests for forecast."""

from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, File, Form, UploadFile

from app.api.csv_input import CsvProjectIngestor
from app.api.deps import get_csv_ingestor, get_forecast_service
from app.api.dto.forecast import ForecastResponse
from app.api.dto.project import ForecastRequest
from app.api.mappers import to_forecast_response
from app.api.project_input import to_project_data
from app.domain.protocol import FORECAST_PROTOCOL
from app.services.forecast_service import ForecastService

router = APIRouter(prefix="/forecast", tags=["forecast"])


@router.post("/csv", response_model=ForecastResponse)
def forecast_csv(
    file: Annotated[UploadFile, File(description="STRAIT project export (CSV).")],
    horizon: Annotated[
        int,
        Form(
            ge=FORECAST_PROTOCOL.horizon_min,
            le=FORECAST_PROTOCOL.horizon_max,
            description="Number of future days to predict.",
        ),
    ] = FORECAST_PROTOCOL.horizon_default,
    model_id: Annotated[
        str | None,
        Form(description="Model to use; defaults to the registry default."),
    ] = None,
    ingestor: CsvProjectIngestor = Depends(get_csv_ingestor),
    service: ForecastService = Depends(get_forecast_service),
) -> ForecastResponse:
    payload = file.file.read()
    project = ingestor.ingest(file.filename or "project.csv", payload)
    outcome = service.forecast(project, horizon=horizon, model_id=model_id)
    return to_forecast_response(outcome)


@router.post("/json", response_model=ForecastResponse)
def forecast_json(
    request: ForecastRequest,
    service: ForecastService = Depends(get_forecast_service),
) -> ForecastResponse:
    outcome = service.forecast(
        to_project_data(request), horizon=request.horizon, model_id=request.model_id
    )
    return to_forecast_response(outcome)
