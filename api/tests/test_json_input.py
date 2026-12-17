"""HTTP parity for CSV uploads and STRAIT JSON, with a deterministic model stub."""

import json
from contextlib import nullcontext
from types import SimpleNamespace

import numpy as np
import pandas as pd
import pytest
from fastapi.testclient import TestClient

from app.api.csv_input import CsvProjectIngestor
from app.domain.entities import ModelDescriptor
from app.domain.features.schema import CANONICAL_FEATURE_SET, REQUIRED_ISSUE_COLUMNS
from app.main import create_app
from app.services.evaluation_service import EvaluationService
from app.services.feature_engineering_service import FeatureEngineeringService
from app.services.forecast_service import ForecastService
from conftest import FIXTURES_DIR, TILCK


class RecordingModel:
    def __init__(self):
        self.inputs = []

    def adapt(self, base, spec, X_fit, y_fit):
        self.inputs.extend([X_fit.copy(), y_fit.copy()])
        return self

    def predict(self, X):
        self.inputs.append(X.copy())
        return 1.0 + X[:, -1, :].mean(axis=1)


@pytest.fixture
def serving():
    model = RecordingModel()
    descriptor = ModelDescriptor(
        model_id="stub",
        model_family="stub",
        protocol="stub",
        feature_set=CANONICAL_FEATURE_SET,
        artifact_sha256="",
        target="daily_count",
        supported_tasks=("evaluate", "forecast"),
    )
    loaded = SimpleNamespace(model_id="stub", descriptor=descriptor)
    store = SimpleNamespace(default_model_id="stub", load=lambda model_id: loaded)
    features = FeatureEngineeringService()
    app = create_app()
    app.state.container = SimpleNamespace(
        ingestor=CsvProjectIngestor(),
        forecast=ForecastService(features, model, store, nullcontext()),
        evaluation=EvaluationService(features, model, store, nullcontext()),
    )
    # Leave the application lifespan off so it never loads trained artifacts.
    return TestClient(app), model


@pytest.fixture(scope="module")
def project():
    filename = f"{TILCK}.csv"
    source = FIXTURES_DIR / filename
    rows = pd.read_csv(source)[list(REQUIRED_ISSUE_COLUMNS)].to_dict("records")
    return filename, source.read_bytes(), {
        "schema_version": "neural-issue-features-v1",
        "project_id": TILCK,
        "tbf_unit": "Hours",
        "rows": rows,
    }


@pytest.mark.parametrize("task", ["forecast", "evaluate"])
def test_csv_and_json_use_identical_model_inputs_and_predictions(serving, project, task):
    client, model = serving
    filename, csv_bytes, request = project
    params = {"horizon": 7} if task == "forecast" else {}
    csv_response = client.post(
        f"/api/v1/{task}/csv",
        files={"file": (filename, csv_bytes, "text/csv")},
        data=params,
    )
    csv_inputs = model.inputs[:]
    model.inputs.clear()
    json_response = client.post(f"/api/v1/{task}/json", json={**request, **params})

    assert csv_response.status_code == 200, csv_response.text
    assert json_response.status_code == 200, json_response.text
    assert len(csv_inputs) == len(model.inputs) > 0
    for csv_input, json_input in zip(csv_inputs, model.inputs, strict=True):
        np.testing.assert_array_equal(csv_input, json_input)
    csv_result, json_result = csv_response.json(), json_response.json()
    assert csv_result["project"].pop("filename") == filename
    assert json_result["project"].pop("filename") == f"{TILCK}.json"
    assert csv_result == json_result
    assert json_result["protocol"] == ("forecast" if task == "forecast" else "eval")
    if task == "forecast":
        assert len(json_result["days"]) == 7


def test_evaluation_marks_predictions_zeroed_below_the_threshold(serving, project, monkeypatch):
    client, model = serving
    _, _, request = project
    model.predict = lambda windows: np.full(len(windows), 0.005, dtype=np.float32)
    monkeypatch.setattr("app.services.evaluation_service.compute_calibration", lambda *_args: 1.0)
    monkeypatch.setattr(
        "app.services.evaluation_service.compute_epsilon", lambda *_args, **_kwargs: 0.005
    )

    response = client.post("/api/v1/evaluate/json", json=request)

    assert response.status_code == 200, response.text
    days = response.json()["days"]
    assert days
    assert all(0 < day["raw_prediction"] < 0.005 for day in days)
    assert all(day["prediction"] == 0.0 and day["epsilon_zeroed"] for day in days)


@pytest.mark.parametrize("change, field", [
    ({"tbf_unit": "Days"}, "tbf_unit"),
    ({"schema_version": "unknown"}, "schema_version"),
    ({"rows": []}, "rows"),
    ({"rows": [{"DaysSinceStart": 0}]}, "TBF"),
    ({"horizon": 0}, "horizon"),
    ({"horizon": True}, "horizon"),
    ({"horizon": 1.9}, "horizon"),
])
def test_json_rejects_invalid_requests_before_prediction(serving, project, change, field):
    client, model = serving
    _, _, request = project
    response = client.post(
        "/api/v1/forecast/json", json={**request, "rows": request["rows"][:1], **change}
    )
    assert response.status_code == 422
    assert any(error["loc"][-1] == field for error in response.json()["detail"])
    assert not model.inputs


@pytest.mark.parametrize("encoding", ["csv", "json"])
@pytest.mark.parametrize("change, field", [
    ({"DaysSinceStart": 1.5}, "DaysSinceStart"),
    ({"DaysSinceStart": 36_526}, "DaysSinceStart"),
    ({"DaysSinceStart": 0}, "DaysSinceStart"),
    ({"DaysSinceLastFailure": -1}, "DaysSinceLastFailure"),
    ({"TBF": -1}, "TBF"),
    ({"ActiveIssues": None}, "ActiveIssues"),
    ({"DayOfWeek": 8}, "DayOfWeek"),
    ({"IsWeekend": 0.5}, "IsWeekend"),
])
def test_issue_contract_matches_for_csv_and_json(serving, project, encoding, change, field):
    client, model = serving
    filename, _, request = project
    rows = [
        {**row, "DaysSinceStart": day}
        for day, row in enumerate(request["rows"][:3])
    ]
    rows[-1].update(change)
    if encoding == "csv":
        csv_text = pd.DataFrame(rows).to_csv(index=False)
        response = client.post(
            "/api/v1/evaluate/csv",
            files={"file": (filename, csv_text, "text/csv")},
        )
    else:
        response = client.post("/api/v1/evaluate/json", json={**request, "rows": rows})
    assert response.status_code == 422, response.text
    assert field in response.text
    assert not model.inputs


@pytest.mark.parametrize("encoding", ["csv", "json"])
def test_nonfinite_values_return_validation_errors(serving, project, encoding):
    client, model = serving
    filename, _, request = project
    row = {**request["rows"][0], "TBF": "NONFINITE_TBF"}
    if encoding == "csv":
        csv_text = pd.DataFrame([{**row, "TBF": float("inf")}]).to_csv(index=False)
        response = client.post(
            "/api/v1/evaluate/csv",
            files={"file": (filename, csv_text, "text/csv")},
        )
    else:
        payload = json.dumps({**request, "rows": [row]}).replace('"NONFINITE_TBF"', "1e309")
        response = client.post(
            "/api/v1/evaluate/json",
            content=payload,
            headers={"Content-Type": "application/json"},
        )
    assert response.status_code == 422, response.text
    assert "TBF" in response.text
    assert not model.inputs


@pytest.mark.parametrize("encoding", ["csv", "json"])
def test_evaluation_rejects_features_outside_model_numeric_range(serving, encoding):
    client, model = serving
    event = dict.fromkeys(REQUIRED_ISSUE_COLUMNS, 1)
    rows = [dict(event, DaysSinceStart=day) for day in range(100)]
    rows[93]["TitleLength"] = 1e40

    if encoding == "csv":
        csv = pd.DataFrame(rows).to_csv(index=False)
        response = client.post(
            "/api/v1/evaluate/csv", files={"file": ("overflow.csv", csv, "text/csv")}
        )
    else:
        response = client.post("/api/v1/evaluate/json", json={
            "schema_version": "neural-issue-features-v1", "project_id": "overflow",
            "tbf_unit": "Hours", "rows": rows,
        })

    assert response.status_code == 422, response.text
    assert response.json() == {"detail": "Project features exceed the model's numeric range."}
    assert not model.inputs


@pytest.mark.parametrize(("task", "invalid_call"), [
    ("evaluate", 1), ("evaluate", 2), ("forecast", 1), ("forecast", 2),
])
def test_nonfinite_model_predictions_return_an_api_error(serving, project, task, invalid_call):
    client, model = serving
    _, _, request = project
    predict = model.predict
    calls = 0

    def predict_with_invalid_output(X):
        nonlocal calls
        calls += 1
        return np.full(len(X), np.nan) if calls == invalid_call else predict(X)

    model.predict = predict_with_invalid_output
    response = client.post(f"/api/v1/{task}/json", json=request)
    assert response.status_code == 500, response.text
    assert response.json() == {"detail": "Model must return one finite prediction per input window."}
    assert calls == invalid_call
