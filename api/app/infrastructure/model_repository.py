"""Model repository: discovers exported model bundles under the models
directory, validates them, and loads each Keras model exactly once
for cloned per-request serving.
"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Any

os.environ.setdefault("KERAS_BACKEND", "tensorflow")  # must precede tensorflow import

import tensorflow as tf

from app.domain.entities import ModelDescriptor
from app.domain.features.schema import (
    FEATURE_SET_CONTRACTS,
)
from app.domain.protocol import EVALUATION_PROTOCOL
from app.errors import ArtifactError, ModelNotFoundError
from app.infrastructure.transformer_model import restore_transformer

logger = logging.getLogger(__name__)

DEFAULT_SUPPORTED_TASKS = ("evaluate", "forecast")


@dataclass
class LoadedKerasModel:
    """A validated, loaded Keras model plus its canonical weight snapshot.

    Satisfies the ``app.domain.ports.LoadedModel`` port structurally.
    """

    model_id: str
    model: Any  # tf.keras.Model, loaded with compile=False
    weights: list[Any]  # saved weights restored before request-specific warm-up fine-tuning
    descriptor: ModelDescriptor


@dataclass(frozen=True)
class _RegisteredBundle:
    artifact_path: Path
    descriptor: ModelDescriptor


class ModelRepository:
    """Filesystem-backed registry of exported models (``final_model/``).

    Satisfies the ``app.domain.ports.ModelStore`` port; the task services depend
    on that port, never on this class.
    """

    def __init__(self, models_dir: Path, default_model_id: str) -> None:
        self._models_dir = Path(models_dir)
        self._default_model_id = default_model_id
        self._lock = threading.Lock()
        self._supported: dict[str, _RegisteredBundle] = {}
        self._unsupported: dict[str, str] = {}
        self._cache: dict[str, LoadedKerasModel] = {}

    @property
    def default_model_id(self) -> str:
        return self._default_model_id

    def discover(self) -> None:
        """Scan ``<models_dir>/<model_id>/bundle.json`` and validate bundles."""
        if not self._models_dir.is_dir():
            raise ArtifactError(f"models directory not found: {self._models_dir}")
        bundle_paths = sorted(self._models_dir.glob("*/bundle.json"))
        if not bundle_paths:
            raise ArtifactError(f"no model bundles found under {self._models_dir}")
        for bundle_path in bundle_paths:
            self._register(bundle_path)
        for model_id, reason in self._unsupported.items():
            logger.warning("model '%s' discovered but not servable: %s", model_id, reason)
        if self._default_model_id not in self._supported:
            raise ArtifactError(
                f"default model '{self._default_model_id}' is not servable; "
                f"servable models: {sorted(self._supported)}"
            )

    def descriptors(self) -> list[ModelDescriptor]:
        return [bundle.descriptor for _, bundle in sorted(self._supported.items())]

    def load(self, model_id: str) -> LoadedKerasModel:
        """Load and return the Keras model for serving."""
        with self._lock:
            cached = self._cache.get(model_id)
            if cached is not None:
                return cached
            bundle = self._supported.get(model_id)
            if bundle is None:
                if model_id in self._unsupported:
                    raise ModelNotFoundError(
                        f"model '{model_id}' is present but not servable: "
                        f"{self._unsupported[model_id]}"
                    )
                raise ModelNotFoundError(
                    f"unknown model '{model_id}'; available: {sorted(self._supported)}"
                )
            artifact_path = bundle.artifact_path
            descriptor = bundle.descriptor
            input_shape = (
                EVALUATION_PROTOCOL.lookback,
                len(FEATURE_SET_CONTRACTS[descriptor.feature_set]),
            )
            try:
                if descriptor.model_family == "transformer":
                    model = restore_transformer(artifact_path, input_shape)
                else:
                    model = tf.keras.models.load_model(artifact_path, compile=False)
                if model.input_shape != (None, *input_shape) or model.output_shape != (None, 1):
                    raise ValueError(
                        f"expected {(None, *input_shape)} → {(None, 1)}, "
                        f"got {model.input_shape} → {model.output_shape}"
                    )
            except Exception as exc:
                raise ArtifactError(f"failed to load keras model '{model_id}': {exc}") from exc
            loaded = LoadedKerasModel(
                model_id=model_id,
                model=model,
                weights=model.get_weights(),
                descriptor=descriptor,
            )
            self._cache[model_id] = loaded
            return loaded

    # ------------------------------------------------------------------ #

    def _register(self, bundle_path: Path) -> None:
        try:
            bundle = json.loads(bundle_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise ArtifactError(f"cannot read bundle {bundle_path}: {exc}") from exc
        model_id = bundle.get("model_id")
        if model_id != bundle_path.parent.name:
            raise ArtifactError(
                f"bundle at {bundle_path} declares model_id {model_id!r} but lives "
                f"in directory {bundle_path.parent.name!r}"
            )
        artifact = bundle.get("artifact", {})
        artifact_path = bundle_path.parent / artifact.get("file", "model.keras")
        if not artifact_path.is_file():
            raise ArtifactError(f"artifact missing for '{model_id}': {artifact_path}")
        actual_sha = _sha256(artifact_path)
        if actual_sha != artifact.get("sha256"):
            raise ArtifactError(
                f"artifact sha256 mismatch for '{model_id}': expected "
                f"{artifact.get('sha256')}, found {actual_sha}"
            )
        reason = self._unsupported_reason(bundle)
        if reason is None:
            self._supported[model_id] = _RegisteredBundle(
                artifact_path, self._to_descriptor(model_id, bundle)
            )
        else:
            self._unsupported[model_id] = reason

    def _unsupported_reason(self, bundle: dict) -> str | None:
        feature_set_id = bundle.get("feature_set")
        contract = FEATURE_SET_CONTRACTS.get(feature_set_id)
        if contract is None:
            return (
                f"feature set '{feature_set_id}' is not buildable by the serving "
                f"pipeline (known: {sorted(FEATURE_SET_CONTRACTS)})"
            )
        feature_set_path = self._models_dir / "feature_sets" / f"{feature_set_id}.json"
        if not feature_set_path.is_file():
            return f"feature set file not found: {feature_set_path}"
        columns = json.loads(feature_set_path.read_text(encoding="utf-8")).get("columns")
        if columns != list(contract):
            return (
                f"feature set '{feature_set_id}' does not match the serving pipeline "
                f"contract (expected the {feature_set_id} column order)"
            )
        output = bundle.get("output")
        if not isinstance(output, dict):
            return "model bundle must declare an output contract"
        if output.get("decode") != "identity":
            return "output.decode must be 'identity'"
        if output.get("target") != "daily_failure_count":
            return "output.target must be 'daily_failure_count'"
        return None

    def _to_descriptor(self, model_id: str, bundle: dict) -> ModelDescriptor:
        return ModelDescriptor(
            model_id=model_id,
            model_family=bundle.get("model_family", "unknown"),
            protocol=bundle.get("protocol", "unknown"),
            feature_set=bundle["feature_set"],
            artifact_sha256=bundle.get("artifact", {}).get("sha256", ""),
            target=bundle["output"]["target"],
            supported_tasks=tuple(bundle.get("tasks", DEFAULT_SUPPORTED_TASKS)),
            is_default=(model_id == self._default_model_id),
        )


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()
