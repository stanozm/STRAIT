"""Check inference and backtest parity against saved notebook outputs without model fitting."""

import numpy as np
import pytest
import tensorflow as tf

from app.domain.features.schema import MODEL_INPUT_COLUMNS
from app.domain.features.sequences import build_sequence_set, fit_scaler
from app.services.evaluation_service import EvaluationService
from conftest import FIXTURES_DIR, SASM, TILCK

LSTM = "universal_lstm_anchored"
TRANSFORMER = "universal_transformer_anchored"
FEATURE_SET = "anchored_25_no_text"
INFERENCE_FIXTURE = FIXTURES_DIR / "notebook_inference.npz"


@pytest.fixture(scope="module")
def notebook_fixture():
    # Saved from the training notebook preprocessing and model builders
    # using the exported weights. No training cells ran.
    with np.load(INFERENCE_FIXTURE, allow_pickle=False) as fixture:
        yield fixture


@pytest.mark.parametrize("model_id", [LSTM, TRANSFORMER])
def test_saved_artifact_is_registered_and_cloneable(container, notebook_fixture, model_id):
    loaded = container.repository.load(model_id)
    assert loaded.descriptor.artifact_sha256 == notebook_fixture[f"{model_id}::sha256"].item()
    assert loaded.descriptor.feature_set == FEATURE_SET
    assert loaded.descriptor.is_default == (model_id == LSTM)
    assert loaded.model.input_shape == (None, 7, 25)
    assert loaded.model.output_shape == (None, 1)
    clone = tf.keras.models.clone_model(loaded.model)
    clone.set_weights(loaded.weights)
    X = notebook_fixture[f"{TILCK}::X"]
    np.testing.assert_allclose(
        clone(X, training=False), loaded.model(X, training=False), rtol=1e-6, atol=1e-6,
    )


@pytest.mark.parametrize("project_id", [SASM, TILCK])
def test_inputs_and_inference_match_notebook(
    container, project_loader, notebook_fixture, project_id,
):
    project = project_loader(project_id)
    series = container.features.build_daily_series(project)
    sequences = build_sequence_set(series, fit_scaler(series, 0.8))
    assert list(MODEL_INPUT_COLUMNS) == notebook_fixture["columns"].tolist()
    prefix = f"{project_id}::"
    rows = notebook_fixture[prefix + "rows"]
    X = sequences.X[rows]
    np.testing.assert_array_equal(X, notebook_fixture[prefix + "X"])
    np.testing.assert_array_equal(sequences.y[rows], notebook_fixture[prefix + "y"])
    np.testing.assert_array_equal(
        sequences.target_days[rows], notebook_fixture[prefix + "target_days"]
    )
    for model_id in (LSTM, TRANSFORMER):
        model = container.repository.load(model_id).model
        outputs = model(X, training=False).numpy().ravel()
        np.testing.assert_allclose(
            outputs, notebook_fixture[prefix + model_id], rtol=1e-6, atol=1e-6,
        )


class SavedLstmReplay:
    """Supply the notebook's already-adapted raw outputs to the API backtest."""

    def __init__(self, raw, warmup):
        self.outputs = iter((raw, warmup))

    def adapt(self, base, spec, X_fit, y_fit):
        assert base.model_id == LSTM
        return self

    def predict(self, X):
        result = next(self.outputs)
        assert len(X) == len(result)
        return result.astype(np.float32)


@pytest.mark.parametrize("project_id", [SASM, TILCK])
def test_backtest_replays_saved_lstm_outputs(
    container, project_loader, reference_npz, project_id,
):
    assert reference_npz["model_id"].item() == LSTM
    prefix = f"{project_id}::"
    replay = SavedLstmReplay(
        reference_npz[prefix + "Raw_Predictions"], reference_npz[prefix + "Warmup_Preds"]
    )
    evaluation = EvaluationService(container.features, replay, container.repository, container.lock)
    result = evaluation.evaluate(project_loader(project_id), model_id=LSTM)
    assert result.protocol_id == "eval"
    np.testing.assert_array_equal([day.target for day in result.days], reference_npz[prefix + "Targets"])
    np.testing.assert_allclose(
        [day.prediction for day in result.days],
        reference_npz[prefix + "Predictions"], rtol=1e-7, atol=1e-6,
    )
    assert result.warmup.calibration == pytest.approx(reference_npz[prefix + "Calibration"].item())
    assert result.warmup.epsilon == pytest.approx(reference_npz[prefix + "Epsilon"].item())
    assert result.metrics.mae == pytest.approx(reference_npz[prefix + "MAE"].item())
    assert result.metrics.rmse == pytest.approx(reference_npz[prefix + "RMSE"].item())
