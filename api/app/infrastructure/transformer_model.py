"""Rebuild the Transformer from the training notebook and restore its exported weights."""

from pathlib import Path

import tensorflow as tf

layers = tf.keras.layers


@tf.keras.utils.register_keras_serializable(package="strait")
class LearnedPositions(layers.Layer):
    def __init__(self, seq_len, d_model, **kwargs):
        super().__init__(**kwargs)
        self.seq_len = seq_len
        self.d_model = d_model

    def build(self, input_shape) -> None:
        self.pos = self.add_weight(
            name="pos_emb",
            shape=(self.seq_len, self.d_model),
            initializer="random_normal",
            trainable=True,
        )

    def call(self, inputs: tf.Tensor) -> tf.Tensor:
        return inputs + self.pos[tf.newaxis, :, :]

    def get_config(self) -> dict[str, object]:
        return {**super().get_config(), "seq_len": self.seq_len, "d_model": self.d_model}


@tf.keras.utils.register_keras_serializable(package="strait")
class LastTimeStep(layers.Layer):
    def call(self, inputs: tf.Tensor) -> tf.Tensor:
        return inputs[:, -1, :]


@tf.keras.utils.register_keras_serializable(package="strait")
class LatestActivityLevel(layers.Layer):
    def call(self, inputs: tf.Tensor) -> tf.Tensor:
        # The final column is log1p of the 91-day report rate.
        # Exponentiating it gives 1 + rate, the output multiplier.
        return tf.exp(tf.cast(inputs[:, -1, -1:], tf.float32))


def restore_transformer(path: Path, input_shape: tuple[int, int]) -> tf.keras.Model:
    """Load weights without deserializing the notebook's Python Lambda code."""
    embedding_dim = 64
    inputs = layers.Input(shape=input_shape)
    x = layers.Dense(embedding_dim)(inputs)
    x = LearnedPositions(input_shape[0], embedding_dim)(x)
    attention = layers.MultiHeadAttention(num_heads=2, key_dim=32)(x, x)
    x = layers.LayerNormalization()(x + layers.Dropout(0.1)(attention))
    ff = layers.Dense(128, activation="relu")(x)
    ff = layers.Dense(embedding_dim)(ff)
    x = layers.LayerNormalization()(x + layers.Dropout(0.1)(ff))
    x = layers.Dense(16, activation="relu")(LastTimeStep()(x))
    x = layers.Dropout(0.1)(x)
    base = layers.Dense(1, activation="softplus")(x)
    output = layers.Multiply()([base, LatestActivityLevel()(inputs)])
    model = tf.keras.Model(inputs=inputs, outputs=output)
    model.load_weights(path)
    return model
