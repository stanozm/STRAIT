# STRAIT Reliability Prediction API

This service predicts daily counts of new failure reports from GitHub
issue histories. It adds neural models to
[STRAIT](https://lasaris.fi.muni.cz/strait), which fits classical software
reliability growth models.

## Evaluation and forecasting

- **Evaluation** scores one-day-ahead predictions on held-out historical
  days after a project-specific warm-up period. Each prediction uses
  observations available before its target day. The response includes
  observed counts, predicted counts, MAE, and RMSE.
- **Forecasting** starts the day after the last observation. It uses
  recent project history for warm-up fine-tuning, then feeds earlier
  predictions back into later forecast steps. The horizon defaults to
  30 days and can be set from 1 to 90 days.

The API uses the anchored LSTM when a request omits `model_id`.
Use `GET /api/v1/models` to see which models are available.

## Project inputs

The web app accepts a STRAIT training-data CSV or a JSON project file. The
existing multipart endpoints are still available at
`POST /api/v1/evaluate/csv` and `POST /api/v1/forecast/csv`. CSV gap values
must be in hours.

STRAIT can send `Content-Type: application/json` to
`POST /api/v1/evaluate/json` or `POST /api/v1/forecast/json`. Both accept:

| Field | Value |
|---|---|
| `schema_version` | `neural-issue-features-v1` |
| `project_id` | Project or snapshot identifier |
| `tbf_unit` | `Hours` |
| `rows` | Non-empty array of issue rows in extraction order, with the same numeric column names as the CSV |
| `model_id` | Optional model selection |
| `horizon` | Optional number of future days, for forecast requests only |

See `/docs` for the complete row schema.

## Running

```bash
cd api
python3.12 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1
```

Open `http://127.0.0.1:8000/` for the UI, or `http://127.0.0.1:8000/docs` for
the OpenAPI playground.

**Run with one Uvicorn worker.** The `ModelRuntimeLock` serializes model work
within that process. Each additional worker would have its own lock and load
its own model copies.


### Docker

From the STRAIT repository root, build and run the API target:

```bash
docker build --target neural-api -t strait-neural-api .
docker run --rm -p 127.0.0.1:8000:8000 strait-neural-api
```

## Testing
From `api/`, run the tests:

```bash
.venv/bin/python -m pip install -r requirements-test.txt
.venv/bin/python -m pytest tests -q
node --test tests/test_web_comparison.cjs
```