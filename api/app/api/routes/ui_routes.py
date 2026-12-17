"""Static web UI routes"""

from __future__ import annotations

from fastapi import APIRouter, HTTPException
from fastapi.responses import FileResponse

from app.config import STATIC_DIR

router = APIRouter()


@router.get("/", include_in_schema=False)
async def ui_root() -> FileResponse:
    index = STATIC_DIR / "index.html"
    if not index.is_file():
        raise HTTPException(status_code=404, detail="UI assets are not installed")
    return FileResponse(index)
