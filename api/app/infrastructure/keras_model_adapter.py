"""For each request, seed Keras, clone the selected model, restore the saved
weights, then compile and fine-tune on that project's warm-up windows.

Not thread-safe by contract: callers hold the runtime lock for the
whole adaptation-and-prediction session.
"""

from __future__ import annotations

import os
from dataclasses import dataclass

os.environ.setdefault("KERAS_BACKEND", "tensorflow")  # must precede tensorflow import

import numpy as np
import tensorflow as tf

from app.domain.ports import LoadedModel
from app.domain.protocol import FitSpec


@dataclass
class FittedPredictor:
    """Predict-only handle over an adapted model."""

    _model: tf.keras.Model

    def predict(self, X: np.ndarray) -> np.ndarray:
        return self._model.predict(X, verbose=0).flatten()


class KerasModelAdapter:
    """Executes the verified warm-up adaptation against a loaded base model."""

    def adapt(
        self,
        base: LoadedModel,
        spec: FitSpec,
        warmup_inputs: np.ndarray,
        warmup_targets: np.ndarray,
    ) -> FittedPredictor:
        tf.keras.utils.set_random_seed(spec.seed)
        model = tf.keras.models.clone_model(base.model)
        model.set_weights(base.weights)
        model.compile(
            optimizer=tf.keras.optimizers.Adam(learning_rate=spec.learning_rate),
            loss=tf.keras.losses.Poisson(),
            metrics=["mae"],
        )
        model.fit(
            warmup_inputs,
            warmup_targets,
            epochs=spec.epochs,
            batch_size=spec.batch_size,
            verbose=0,
        )
        return FittedPredictor(model)
