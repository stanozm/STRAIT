"""HTTP contract tests (fast validation paths only; model-heavy behaviour is
covered by the service-level test modules)."""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from conftest import FIXTURES_DIR, TILCK


@pytest.fixture(scope="module")
def client():
    with TestClient(create_app()) as test_client:  # triggers lifespan warmup
        yield test_client


def test_health(client):
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_models_endpoint(client):
    response = client.get("/api/v1/models")
    assert response.status_code == 200
    body = response.json()
    assert body["default_model_id"] == "universal_lstm_anchored"
    ids = [model["model_id"] for model in body["models"]]
    assert ids == ["universal_lstm_anchored", "universal_transformer_anchored"]
    assert {model["feature_set"] for model in body["models"]} == {"anchored_25_no_text"}


def test_evaluate_rejects_missing_columns(client):
    response = client.post(
        "/api/v1/evaluate/csv",
        files={"file": ("bad.csv", b"IssueIndex,TBF\n1,2\n", "text/csv")},
    )
    assert response.status_code == 422
    assert "missing required columns" in response.json()["detail"]


def test_forecast_rejects_horizon_out_of_range(client):
    response = client.post(
        "/api/v1/forecast/csv",
        files={"file": ("bad.csv", b"IssueIndex,TBF\n1,2\n", "text/csv")},
        data={"horizon": "0"},
    )
    assert response.status_code == 422
    errors = response.json()["detail"]
    assert isinstance(errors, list), response.text
    assert any(error["loc"][-1] == "horizon" for error in errors), response.text


def test_evaluate_rejects_unknown_model(client):
    filename = f"{TILCK}.csv"
    response = client.post(
        "/api/v1/evaluate/csv",
        files={"file": (filename, (FIXTURES_DIR / filename).read_bytes(), "text/csv")},
        data={"model_id": "does_not_exist"},
    )
    assert response.status_code == 404
    assert response.json()["detail"].startswith("unknown model 'does_not_exist'")
