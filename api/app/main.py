"""FastAPI application factory.

Run with one Uvicorn worker so model work shares one ``ModelRuntimeLock``.
See ``api/README.md`` for setup and launch instructions.

A dependency-free web UI is served at ``/``;
OpenAPI documentation at ``/docs`` and ``/redoc``.
"""

from __future__ import annotations

import logging
from collections.abc import AsyncGenerator
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.staticfiles import StaticFiles

from app.api.routes.router import api_router
from app.api.routes.ui_routes import router as ui_router
from app.config import STATIC_DIR, Settings
from app.container import Container
from app.errors import (
    CsvValidationError,
    InsufficientHistoryError,
    InvalidParameterError,
    ModelNotFoundError,
    ProjectValidationError,
    StraitApiError,
    TaskNotSupportedError,
)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
logger = logging.getLogger("strait.api")


@asynccontextmanager
async def lifespan(app: FastAPI) -> AsyncGenerator[None, None]:
    container = Container(Settings())
    container.initialize_models()
    app.state.container = container
    logger.info("STRAIT reliability service ready")
    yield


def create_app() -> FastAPI:
    app = FastAPI(
        title="STRAIT Reliability Service",
        version="1.0.0",
        description=(
            "Standalone AI/ML prediction service for STRAIT. Accepts STRAIT "
            "issue rows (CSV or JSON), derives the daily feature matrix in-process, "
            "and serves the anchored LSTM and Transformer: one-day-ahead "
            "evaluation and recursive future forecasts."
        ),
        lifespan=lifespan,
    )
    app.include_router(api_router)
    app.include_router(ui_router)
    if STATIC_DIR.is_dir():
        app.mount("/static", StaticFiles(directory=STATIC_DIR), name="static")

    @app.get("/health", tags=["meta"])
    def health() -> dict[str, str]:
        return {"status": "ok"}

    @app.exception_handler(RequestValidationError)
    async def handle_request_validation_error(
        _request: Request, exc: RequestValidationError
    ) -> JSONResponse:
        # Bad input may include non-finite values that JSON cannot serialize.
        detail = [{key: error[key] for key in ("loc", "msg", "type")} for error in exc.errors()]
        return JSONResponse(status_code=422, content={"detail": detail})

    @app.exception_handler(StraitApiError)
    async def handle_application_error(_request: Request, exc: StraitApiError) -> JSONResponse:
        if isinstance(exc, ModelNotFoundError):
            status_code = 404
        elif isinstance(
            exc,
            (
                CsvValidationError,
                InsufficientHistoryError,
                InvalidParameterError,
                ProjectValidationError,
                TaskNotSupportedError,
            ),
        ):
            status_code = 422
        else:
            status_code = 500
        return JSONResponse(status_code=status_code, content={"detail": exc.detail})

    return app


app = create_app()
