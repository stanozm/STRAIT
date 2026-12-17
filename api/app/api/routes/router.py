"""Register the versioned API endpoints under /api/v1."""

from fastapi import APIRouter

from .evaluate_routes import router as evaluate_router
from .forecast_routes import router as forecast_router
from .models_routes import router as models_router

api_router = APIRouter(prefix="/api/v1")
api_router.include_router(models_router)
api_router.include_router(evaluate_router)
api_router.include_router(forecast_router)
