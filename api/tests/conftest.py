"""Shared fixtures: a Container wired to the real thesis artifacts (read-only)."""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

API_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(API_DIR))

from app.config import Settings  # noqa: E402
from app.container import Container  # noqa: E402

MODELS_DIR = API_DIR / "final_model"
FIXTURES_DIR = Path(__file__).parent / "fixtures"
REFERENCE_NPZ = FIXTURES_DIR / "reference_predictions__universal_lstm_anchored.npz"

TILCK = "lstm_https___github_com_vvaltchev_tilck"
SASM = "lstm_https___github_com_Dman95_SASM"


@pytest.fixture(scope="session")
def container() -> Container:
    # The notebook parity references were generated on CPU.
    # This fixture uses the device selected by the test environment.
    container = Container(Settings(models_dir=MODELS_DIR))
    container.initialize_models()
    return container


@pytest.fixture(scope="session")
def reference_npz():
    import numpy as np

    with np.load(REFERENCE_NPZ, allow_pickle=False) as reference:
        yield reference


@pytest.fixture(scope="session")
def project_loader(container):
    def load(project_id: str):
        payload = (FIXTURES_DIR / f"{project_id}.csv").read_bytes()
        return container.ingestor.ingest(f"{project_id}.csv", payload)

    return load
