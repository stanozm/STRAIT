"""Check API import boundaries and port conformance.

See the Architecture section of api/README.md for the layer layout.
"""

from __future__ import annotations

import ast
from collections.abc import Iterator
from importlib.util import resolve_name
from pathlib import Path

import app
from app.domain.ports import (
    ModelAdapter,
    ModelCatalog,
    ModelPredictor,
    ModelStore,
    RuntimeLock,
)
from app.infrastructure.keras_model_adapter import FittedPredictor, KerasModelAdapter
from app.infrastructure.locking import ModelRuntimeLock
from app.infrastructure.model_repository import ModelRepository
from app.services.model_catalog_service import ModelCatalogService

_APP_ROOT = Path(app.__file__).parent

# The science layer must not know about web frameworks or model runtimes;
# numpy/pandas/sklearn are legitimate numeric dependencies.
_DOMAIN_FORBIDDEN = (
    "fastapi",
    "pydantic",
    "starlette",
    "tensorflow",
    "keras",
    "torch",
    "transformers",
    "app.api",
    "app.container",
    "app.infrastructure",
    "app.services",
)

# Task services speak to infrastructure only through domain ports.
_SERVICES_FORBIDDEN = (
    "app.api",
    "app.container",
    "app.infrastructure",
    "tensorflow",
    "keras",
    "torch",
    "transformers",
    "fastapi",
    "pydantic",
)

def _absolute_imports(path: Path) -> Iterator[str]:
    """Yield absolute names for imported modules and members."""
    package = ".".join(path.relative_to(_APP_ROOT.parent).parts[:-1])
    tree = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                yield alias.name
        elif isinstance(node, ast.ImportFrom):
            module = resolve_name("." * node.level + (node.module or ""), package)
            for alias in node.names:
                yield f"{module}.{alias.name}"


def _offenders(files: list[Path], forbidden: tuple[str, ...]) -> list[str]:
    found: list[str] = []
    submodule_prefixes = tuple(prefix + "." for prefix in forbidden)
    for path in files:
        for module in _absolute_imports(path):
            if module in forbidden or module.startswith(submodule_prefixes):
                found.append(f"{path.name}: {module}")
    return found


def _python_files(subpackage: str) -> list[Path]:
    return sorted(
        path
        for path in (_APP_ROOT / subpackage).rglob("*.py")
        if "__pycache__" not in path.parts
    )


# --------------------------------------------------------------------------
# Dependency direction
# --------------------------------------------------------------------------
def test_domain_layer_imports_no_serving_or_model_frameworks() -> None:
    offenders = _offenders(
        _python_files("domain"),
        _DOMAIN_FORBIDDEN,
    )
    assert not offenders, f"domain layer leaks: {offenders}"


def test_task_services_do_not_import_infrastructure() -> None:
    offenders = _offenders(_python_files("services"), _SERVICES_FORBIDDEN)
    assert not offenders, f"services bypass their ports: {offenders}"


def test_http_layer_does_not_import_model_infrastructure() -> None:
    offenders = _offenders(_python_files("api"), ("app.infrastructure",))
    assert not offenders, f"HTTP layer bypasses the composition root: {offenders}"


def test_model_infrastructure_does_not_import_the_http_layer() -> None:
    offenders = _offenders(
        _python_files("infrastructure"), ("app.api", "app.main", "fastapi", "pydantic")
    )
    assert not offenders, f"model infrastructure imports HTTP code: {offenders}"


def test_import_check_handles_members_and_relative_imports(tmp_path, monkeypatch) -> None:
    monkeypatch.setitem(globals(), "_APP_ROOT", tmp_path / "app")
    source = tmp_path / "app" / "services" / "example.py"
    source.parent.mkdir(parents=True)
    source.write_text(
        "from app import infrastructure as infra\n"
        "from .. import infrastructure\n"
        "from app.infrastructure import model_repository\n"
        "from app import infrastructure_notes\n",
        encoding="utf-8",
    )
    assert _offenders([source], ("app.infrastructure",)) == [
        "example.py: app.infrastructure",
        "example.py: app.infrastructure",
        "example.py: app.infrastructure.model_repository",
    ]


# --------------------------------------------------------------------------
# Port conformance (structural, no inheritance anywhere)
# --------------------------------------------------------------------------
def test_keras_arm_satisfies_the_serving_ports() -> None:
    assert isinstance(KerasModelAdapter(), ModelAdapter)
    assert isinstance(FittedPredictor(object()), ModelPredictor)
    assert isinstance(ModelRepository(Path("/nonexistent-models"), "m"), ModelStore)
    assert isinstance(ModelRepository(Path("/nonexistent-models"), "m"), ModelCatalog)
    assert isinstance(ModelRuntimeLock(), RuntimeLock)


def test_model_store_port_extends_the_read_only_catalog_port() -> None:
    """Interface segregation: the catalog service never needs ``load``.

    ``issubclass`` is unavailable on runtime protocols that declare data
    members, so the inheritance is asserted through the MRO.
    """
    assert ModelCatalog in ModelStore.__mro__

    class _OnlyCatalog:
        @property
        def default_model_id(self) -> str:
            return "stub_model"

        def descriptors(self) -> list:
            return []

    assert isinstance(_OnlyCatalog(), ModelCatalog)
    assert not isinstance(_OnlyCatalog(), ModelStore)

    service = ModelCatalogService(_OnlyCatalog())
    assert service.default_model_id == "stub_model"
    assert service.list_models() == []
