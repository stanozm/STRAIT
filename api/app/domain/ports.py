"""Domain-owned ports for the serving pipeline.
Adapters are not thread-safe by contract: the calling service holds the
``RuntimeLock`` for the whole adapt-and-predict session.
"""

from __future__ import annotations

from types import TracebackType
from typing import Any, Protocol, runtime_checkable

import numpy as np

from app.domain.entities import ModelDescriptor
from app.domain.protocol import FitSpec

__all__ = [
    "LoadedModel",
    "ModelAdapter",
    "ModelCatalog",
    "ModelPredictor",
    "ModelStore",
    "RuntimeLock",
]


@runtime_checkable
class LoadedModel(Protocol):
    """A validated base network plus its frozen weight snapshot.

    ``model`` is the framework-native artifact
    ``weights`` is the snapshot
    """

    model_id: str
    model: Any
    weights: list[Any]
    descriptor: ModelDescriptor


@runtime_checkable
class ModelPredictor(Protocol):
    """Predict-only handle produced by an adaptation."""

    def predict(self, X: np.ndarray) -> np.ndarray:
        """Return the raw (uncalibrated) prediction per input window."""
        ...


@runtime_checkable
class ModelAdapter(Protocol):
    """Fine-tune a copy of the base model on the project warm-up data.

    Implementations start from the saved weights and use the seed, learning
    rate, epochs, and batch size in the fit specification. They return a
    predictor for the adapted model. The order of fine-tuning steps is
    part of the serving protocol.
    """

    def adapt(
        self,
        base: LoadedModel,
        spec: FitSpec,
        warmup_inputs: np.ndarray,
        warmup_targets: np.ndarray,
    ) -> ModelPredictor: ...


@runtime_checkable
class ModelCatalog(Protocol):
    """Read-only view of the discoverable, validated model bundles."""

    @property
    def default_model_id(self) -> str: ...

    def descriptors(self) -> list[ModelDescriptor]: ...


@runtime_checkable
class ModelStore(ModelCatalog, Protocol):
    """A catalog that can additionally materialize a bundle for serving."""

    def load(self, model_id: str) -> LoadedModel: ...


@runtime_checkable
class RuntimeLock(Protocol):
    """Serializes the heavy model work of one request pipeline."""

    def __enter__(self) -> RuntimeLock: ...

    def __exit__(
        self,
        exc_type: type[BaseException] | None,
        exc: BaseException | None,
        traceback: TracebackType | None,
    ) -> None: ...
