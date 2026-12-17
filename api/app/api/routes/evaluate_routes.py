"""CSV uploads and JSON requests for evaluate."""

from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, File, Form, UploadFile

from app.api.csv_input import CsvProjectIngestor
from app.api.deps import get_csv_ingestor, get_evaluation_service
from app.api.dto.evaluate import EvaluateResponse
from app.api.dto.project import ProjectRequest
from app.api.mappers import to_evaluate_response
from app.api.project_input import to_project_data
from app.services.evaluation_service import EvaluationService

router = APIRouter(prefix="/evaluate", tags=["evaluate"])


@router.post("/csv", response_model=EvaluateResponse)
def evaluate_csv(
    file: Annotated[UploadFile, File(description="STRAIT project export (CSV).")],
    model_id: Annotated[
        str | None,
        Form(description="Model to use; defaults to the registry default."),
    ] = None,
    ingestor: CsvProjectIngestor = Depends(get_csv_ingestor),
    service: EvaluationService = Depends(get_evaluation_service),
) -> EvaluateResponse:
    payload = file.file.read()
    project = ingestor.ingest(file.filename or "project.csv", payload)
    outcome = service.evaluate(project, model_id=model_id)
    return to_evaluate_response(outcome)


@router.post("/json", response_model=EvaluateResponse)
def evaluate_json(
    request: ProjectRequest,
    service: EvaluationService = Depends(get_evaluation_service),
) -> EvaluateResponse:
    outcome = service.evaluate(to_project_data(request), model_id=request.model_id)
    return to_evaluate_response(outcome)
