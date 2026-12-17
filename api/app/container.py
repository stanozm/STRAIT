"""Composition root: builds the object graph once per process.

Layers: routes -> services -> domain, with infrastructure adapters injected at
construction. The task services are handed only the ports they declare
(``app.domain.ports``); the concrete collaborators stay behind them. All model
work (Keras adaptation) is serialized through a single ``ModelRuntimeLock``.
"""

from __future__ import annotations

import logging

from app.api.csv_input import CsvProjectIngestor
from app.config import Settings
from app.infrastructure.keras_model_adapter import KerasModelAdapter
from app.infrastructure.locking import ModelRuntimeLock
from app.infrastructure.model_repository import ModelRepository
from app.services.evaluation_service import EvaluationService
from app.services.feature_engineering_service import FeatureEngineeringService
from app.services.forecast_service import ForecastService
from app.services.model_catalog_service import ModelCatalogService

logger = logging.getLogger(__name__)


class Container:
    """Owns every singleton and wires them together."""

    def __init__(self, settings: Settings) -> None:
        self.lock = ModelRuntimeLock()

        self.repository = ModelRepository(settings.models_dir, settings.default_model_id)
        self.ingestor = CsvProjectIngestor()
        self.features = FeatureEngineeringService()

        model_adapter = KerasModelAdapter()
        self.catalog = ModelCatalogService(self.repository)
        self.evaluation = EvaluationService(
            self.features, model_adapter, self.repository, self.lock
        )
        self.forecast = ForecastService(self.features, model_adapter, self.repository, self.lock)

    def initialize_models(self) -> None:
        """Discover model bundles and preload the default model."""
        self.repository.discover()
        logger.info(
            "Discovered models: %s",
            [descriptor.model_id for descriptor in self.repository.descriptors()],
        )
        default_model_id = self.repository.default_model_id
        self.repository.load(default_model_id)
        logger.info("Default model '%s' loaded", default_model_id)
