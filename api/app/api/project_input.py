"""Map validated HTTP issue rows to the shared serving input."""

import pandas as pd

from app.api.dto.project import ProjectRequest
from app.domain.entities import ProjectData


def to_project_data(request: ProjectRequest) -> ProjectData:
    return ProjectData(
        project_id=request.project_id,
        filename=f"{request.project_id}.json",
        events=pd.DataFrame.from_records([row.model_dump() for row in request.rows]),
    )
