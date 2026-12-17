"""Application errors shared by the domain, services and adapters."""


class StraitApiError(Exception):
    """Base class for application errors with a descriptive message."""

    def __init__(self, detail: str) -> None:
        super().__init__(detail)
        self.detail = detail


class ModelNotFoundError(StraitApiError):
    """Requested model_id is not present (or not servable) in the repository."""


class TaskNotSupportedError(StraitApiError):
    """Requested model exists but does not support the requested task."""


class CsvValidationError(StraitApiError):
    """Uploaded CSV is unparseable or violates the data contract."""


class ProjectValidationError(StraitApiError):
    """Issue rows violate the shared CSV and JSON feature contract."""


class InsufficientHistoryError(StraitApiError):
    """Project history is too short for the requested protocol."""


class InvalidParameterError(StraitApiError):
    """Request parameter outside protocol bounds."""


class ArtifactError(StraitApiError):
    """Model artifacts missing, corrupted, or inconsistent."""


class PredictionError(StraitApiError):
    """Model output or the resulting forecast or metrics are invalid."""
