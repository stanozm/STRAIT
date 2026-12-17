"""Single global lock serializing all model work.

The service is deployed with a single uvicorn worker; within it, request
handlers still execute on a thread pool. To keep memory bounded and serving
deterministic, every request-level model pipeline (load -> warm-up
fine-tune -> prediction) runs under this re-entrant lock.
"""

from __future__ import annotations

import threading
from types import TracebackType


class ModelRuntimeLock:
    """Re-entrant lock around all heavy model work."""

    def __init__(self) -> None:
        self._lock = threading.RLock()

    def __enter__(self) -> ModelRuntimeLock:
        self._lock.acquire()
        return self

    def __exit__(
        self,
        exc_type: type[BaseException] | None,
        exc: BaseException | None,
        traceback: TracebackType | None,
    ) -> None:
        self._lock.release()
