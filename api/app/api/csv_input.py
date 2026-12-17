"""Parse a project CSV upload and check that it has rows and required columns.

Shared feature validation checks the values and drops extra columns later.
"""

from __future__ import annotations

import io

import pandas as pd

from app.domain.entities import ProjectData
from app.domain.features.schema import REQUIRED_ISSUE_COLUMNS
from app.errors import CsvValidationError


class CsvProjectIngestor:
    """Parses and validates an uploaded project CSV."""

    def ingest(self, filename: str, payload: bytes) -> ProjectData:
        try:
            text = payload.decode("utf-8-sig")
        except UnicodeDecodeError as exc:
            raise CsvValidationError(f"CSV is not valid UTF-8: {exc}") from exc
        try:
            events = pd.read_csv(io.StringIO(text))
        except Exception as exc:  # pandas raises a wide variety here
            raise CsvValidationError(f"Could not parse CSV: {exc}") from exc
        if events.empty:
            raise CsvValidationError("CSV contains no event rows")
        missing = [column for column in REQUIRED_ISSUE_COLUMNS if column not in events.columns]
        if missing:
            raise CsvValidationError("CSV is missing required columns: " + ", ".join(missing))
        return ProjectData(
            project_id=_project_id_from_filename(filename),
            filename=filename,
            events=events,
        )


def _project_id_from_filename(filename: str) -> str:
    name = (filename or "project.csv").rsplit("/", 1)[-1].rsplit("\\", 1)[-1]
    return name[:-4] if name.lower().endswith(".csv") else name
