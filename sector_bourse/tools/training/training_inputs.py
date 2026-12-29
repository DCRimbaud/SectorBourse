"""训练归档输入发现与作用域解析的共享工具。

职责：把用户给定的单个数据集目录、战役归档目录、saves 根目录或可分享文件夹统一解析为
具体数据集目录，并从作用域清单或旧版父目录读取稳定的 `dataset_scope`。
边界：只读本地离线训练文件，不修改源文件、不启动游戏、不依赖 Starsector 安装路径。
失败语义：路径缺失、作用域标识非法、清单损坏或同一目录被重复传入时明确报错，不猜测目录。
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any, List, Mapping, Sequence, Tuple

TRAINING_ARCHIVE_MANIFEST = "training-archive.json"
TRAINING_ARCHIVE_FORMAT = "sector-bourse-training-archive-v1"
TRAINING_ARCHIVE_SCHEMA_VERSION = 1
_SAFE_SCOPE = re.compile(r"^[A-Za-z0-9._-]{1,128}$")


class TrainingInputError(ValueError):
    """训练输入目录、清单或作用域无法安全解析。"""


@dataclass(frozen=True)
class DatasetInput:
    """一个待导出的数据集目录及其所属战役作用域。"""

    path: Path
    scope: str
    namespace_scope: str | None


def _input_paths(
    input_paths: Path | Sequence[Path], dataset_dir_name: str
) -> List[Path]:
    if isinstance(input_paths, (str, Path)):
        values = [Path(input_paths)]
    else:
        values = [Path(value) for value in input_paths]
    if not values:
        raise TrainingInputError("at least one training dataset input directory is required")
    resolved = [value.resolve() for value in values]
    if len(set(resolved)) != len(resolved):
        label = (
            "market dataset"
            if dataset_dir_name == "market-dataset-v1"
            else "company disruption dataset"
        )
        raise TrainingInputError(f"duplicate {label} input directory")
    for path in resolved:
        if not path.exists():
            raise TrainingInputError(f"training input directory does not exist: {path}")
        if not path.is_dir():
            raise TrainingInputError(f"training input path is not a directory: {path}")
    return resolved


def _has_observation_files(directory: Path) -> bool:
    return any(directory.glob("observations-*.json")) or any(
        directory.glob("observations-*.json.data")
    )


def _discover_under(path: Path, dataset_dir_name: str) -> List[Path]:
    # 测试与旧脚本允许直接把任意临时目录当作数据集目录，因此先识别“目录里已有观察文件”。
    if path.name == dataset_dir_name or _has_observation_files(path):
        return [path]
    return sorted(
        candidate
        for candidate in path.rglob(dataset_dir_name)
        if candidate.is_dir()
    )


def _validate_manifest_scope(value: Any, label: str) -> str:
    if not isinstance(value, str):
        raise TrainingInputError(f"{label}.datasetScopeId must be non-empty text")
    checked = value.strip()
    if (
        not _SAFE_SCOPE.fullmatch(checked)
        or checked in (".", "..")
    ):
        raise TrainingInputError(f"{label}.datasetScopeId is not a safe scope identifier")
    return checked


def read_archive_scope(scope_root: Path) -> str | None:
    """读取训练归档清单中的战役作用域；旧版或裸目录没有清单时返回空。"""
    manifest_path = scope_root / TRAINING_ARCHIVE_MANIFEST
    if not manifest_path.exists():
        return None
    try:
        document = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as failure:
        raise TrainingInputError(f"{manifest_path.name}: {failure}") from failure
    if not isinstance(document, Mapping):
        raise TrainingInputError(f"{manifest_path.name}: manifest must be a JSON object")
    if document.get("schemaVersion") != TRAINING_ARCHIVE_SCHEMA_VERSION:
        raise TrainingInputError(f"{manifest_path.name}: unsupported archive schemaVersion")
    if document.get("format") != TRAINING_ARCHIVE_FORMAT:
        raise TrainingInputError(f"{manifest_path.name}: unexpected archive format")
    return _validate_manifest_scope(
        document.get("datasetScopeId"), manifest_path.name
    )


def dataset_scope_for(dataset_dir: Path) -> str:
    """返回数据集所属战役作用域；清单中的稳定标识优先于可被重命名的目录名。"""
    manifest_scope = read_archive_scope(dataset_dir.parent)
    if manifest_scope is not None:
        return manifest_scope
    fallback = dataset_dir.parent.name.strip()
    if not fallback or fallback in (".", ".."):
        raise TrainingInputError(
            "training dataset must be inside a named scope or portable archive directory"
        )
    return fallback


def normalize_dataset_inputs(
    input_paths: Path | Sequence[Path],
    dataset_dir_name: str,
) -> List[DatasetInput]:
    """展开一个或多个输入根，返回按战役作用域标记命名空间的唯一数据集目录。"""
    directories: List[Path] = []
    seen = set()
    for root in _input_paths(input_paths, dataset_dir_name):
        found = _discover_under(root, dataset_dir_name)
        if not found:
            raise TrainingInputError(
                f"no {dataset_dir_name} directory found under {root}"
            )
        for candidate in found:
            resolved = candidate.resolve()
            if resolved in seen:
                raise TrainingInputError(
                    f"duplicate {dataset_dir_name} directory discovered: {resolved}"
                )
            seen.add(resolved)
            directories.append(candidate)
    scopes = [dataset_scope_for(directory) for directory in directories]
    unique_scopes = set(scopes)
    namespace = (
        {scope: scope for scope in unique_scopes} if len(unique_scopes) > 1 else {}
    )
    return [
        DatasetInput(
            path=directory,
            scope=scope,
            namespace_scope=namespace.get(scope),
        )
        for directory, scope in zip(directories, scopes)
    ]


def find_dataset_directories(input_root: Path, dataset_dir_name: str) -> List[Tuple[Path, str]]:
    """供离线归档收集器扫描一个根目录，返回所有数据集目录及稳定作用域。"""
    if not input_root.exists() or not input_root.is_dir():
        raise TrainingInputError(f"training input directory is unavailable: {input_root}")
    result: List[Tuple[Path, str]] = []
    seen = set()
    for candidate in _discover_under(input_root.resolve(), dataset_dir_name):
        resolved = candidate.resolve()
        if resolved in seen:
            continue
        seen.add(resolved)
        result.append((candidate, dataset_scope_for(candidate)))
    return result
