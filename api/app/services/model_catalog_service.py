"""Model catalog service: model discovery for the API layer."""

from __future__ import annotations

from app.domain.entities import ModelDescriptor
from app.domain.ports import ModelCatalog


class ModelCatalogService:
    """Read-only view over the model catalog port."""

    def __init__(self, catalog: ModelCatalog) -> None:
        self._catalog = catalog

    @property
    def default_model_id(self) -> str:
        return self._catalog.default_model_id

    def list_models(self) -> list[ModelDescriptor]:
        return self._catalog.descriptors()
