"""FastAPI dependency accessors for container-provided singletons."""

from __future__ import annotations

from fastapi import Depends, Request

from app.api.csv_input import CsvProjectIngestor
from app.container import Container
from app.services.evaluation_service import EvaluationService
from app.services.forecast_service import ForecastService
from app.services.model_catalog_service import ModelCatalogService


def get_container(request: Request) -> Container:
    return request.app.state.container


def get_model_catalog(
    container: Container = Depends(get_container),
) -> ModelCatalogService:
    return container.catalog


def get_csv_ingestor(
    container: Container = Depends(get_container),
) -> CsvProjectIngestor:
    return container.ingestor


def get_evaluation_service(
    container: Container = Depends(get_container),
) -> EvaluationService:
    return container.evaluation


def get_forecast_service(
    container: Container = Depends(get_container),
) -> ForecastService:
    return container.forecast
