"""Model bundle discovery and artifact loading tests."""

import hashlib
import json
from pathlib import Path
from types import SimpleNamespace

import pytest

from app.domain.features.schema import CANONICAL_FEATURE_SET, MODEL_INPUT_COLUMNS
from app.errors import ArtifactError
from app.infrastructure import model_repository
from app.infrastructure.model_repository import ModelRepository


def _write_bundle(models_dir: Path, filename: str | None = None) -> tuple[Path, Path]:
    feature_sets = models_dir / "feature_sets"
    feature_sets.mkdir()
    (feature_sets / f"{CANONICAL_FEATURE_SET}.json").write_text(
        json.dumps({"columns": MODEL_INPUT_COLUMNS}), encoding="utf-8"
    )
    bundle_dir = models_dir / "sample"
    bundle_dir.mkdir()
    artifact_path = bundle_dir / (filename or "model.keras")
    artifact = b"stub saved model"
    artifact_path.write_bytes(artifact)
    manifest = {
        "model_id": "sample",
        "model_family": "keras",
        "feature_set": CANONICAL_FEATURE_SET,
        "output": {"decode": "identity", "target": "daily_failure_count"},
        "artifact": {"sha256": hashlib.sha256(artifact).hexdigest()},
    }
    if filename is not None:
        manifest["artifact"]["file"] = filename
    manifest_path = bundle_dir / "bundle.json"
    manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
    return artifact_path, manifest_path


@pytest.mark.parametrize("filename", [None, "custom.keras"])
def test_loading_uses_artifact_path_validated_at_discovery(tmp_path, monkeypatch, filename):
    artifact_path, _ = _write_bundle(tmp_path, filename)

    def load_model(path, compile):
        assert path == artifact_path
        assert compile is False
        return SimpleNamespace(
            input_shape=(None, 7, 25), output_shape=(None, 1), get_weights=lambda: []
        )

    monkeypatch.setattr(model_repository.tf.keras.models, "load_model", load_model)
    repository = ModelRepository(tmp_path, "sample")
    repository.discover()
    assert repository.load("sample").descriptor == repository.descriptors()[0]


def test_discovery_rejects_missing_artifact(tmp_path):
    artifact_path, _ = _write_bundle(tmp_path)
    artifact_path.unlink()

    with pytest.raises(ArtifactError, match="artifact missing for 'sample'"):
        ModelRepository(tmp_path, "sample").discover()


def test_discovery_rejects_corrupted_artifact(tmp_path):
    artifact_path, _ = _write_bundle(tmp_path)
    artifact_path.write_bytes(b"corrupted model")

    with pytest.raises(ArtifactError, match="artifact sha256 mismatch for 'sample'"):
        ModelRepository(tmp_path, "sample").discover()


@pytest.mark.parametrize(
    ("output_fields", "reason"),
    [
        ({}, "model bundle must declare an output contract"),
        (
            {"output": {"decode": "log", "target": "daily_failure_count"}},
            "output.decode must be 'identity'",
        ),
        (
            {"output": {"decode": "identity", "target": "cumulative_failure_count"}},
            "output.target must be 'daily_failure_count'",
        ),
    ],
    ids=["missing-output", "unsupported-decode", "wrong-target"],
)
def test_discovery_rejects_incompatible_output(tmp_path, caplog, output_fields, reason):
    _, manifest_path = _write_bundle(tmp_path)
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    del manifest["output"]
    manifest.update(output_fields)
    manifest_path.write_text(json.dumps(manifest), encoding="utf-8")

    with pytest.raises(ArtifactError, match="default model 'sample' is not servable"):
        ModelRepository(tmp_path, "sample").discover()
    assert reason in caplog.text
