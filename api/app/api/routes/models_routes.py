"""GET /api/v1/models — discover servable models."""

from __future__ import annotations

from fastapi import APIRouter, Depends

from app.api.deps import get_model_catalog
from app.api.dto.models import ModelListResponse
from app.api.mappers import to_model_list_response
from app.services.model_catalog_service import ModelCatalogService

router = APIRouter(tags=["models"])


@router.get("/models", response_model=ModelListResponse)
def list_models(
    catalog: ModelCatalogService = Depends(get_model_catalog),
) -> ModelListResponse:
    return to_model_list_response(catalog.list_models(), catalog.default_model_id)
