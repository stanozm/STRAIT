"""Default settings for the prediction API."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

#: API root containing the application and bundled models.
REPO_ROOT = Path(__file__).resolve().parents[1]

#: Default location of exported model artifacts.
DEFAULT_MODELS_DIR = REPO_ROOT / "final_model"

#: Application package directory (``<repo>/api/app``).
APP_DIR = Path(__file__).resolve().parent

#: Static web UI assets, served at ``/`` (optional; see routes/ui_routes.py).
STATIC_DIR = APP_DIR / "static"

#: Model used when a request does not specify a model ID.
DEFAULT_MODEL_ID = "universal_lstm_anchored"


@dataclass(frozen=True)
class Settings:
    """Immutable process configuration."""

    models_dir: Path = DEFAULT_MODELS_DIR
    default_model_id: str = DEFAULT_MODEL_ID
