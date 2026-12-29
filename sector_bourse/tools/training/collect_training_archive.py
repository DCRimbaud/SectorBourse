#!/usr/bin/env python3
"""把多个存档槽或旧数据目录无损汇集为单个可分享训练归档。

职责：扫描给定的 saves 根、保存槽、旧数据集目录或已分享归档，把市场观察与公司停产
观察按稳定 `dataset_scope` 汇集到 `<output>/<scope>/<dataset>/`。
边界：只复制和去重训练数据，不读取或修改游戏业务存档，不删除源目录；输出目录可以整体
转交他人并直接交给导出器使用。
失败语义：观察损坏、同内容指纹却语义不同、归档清单冲突或目标目录类型不符时立即失败，
不覆盖已有有效文件。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
from collections import defaultdict
from pathlib import Path
from typing import Any, Dict, List, Mapping, Sequence, Tuple

from training_inputs import (
    TRAINING_ARCHIVE_FORMAT,
    TRAINING_ARCHIVE_MANIFEST,
    TRAINING_ARCHIVE_SCHEMA_VERSION,
    TrainingInputError,
    find_dataset_directories,
    read_archive_scope,
)

MARKET_DATASET_ID = "market-dataset-v1"
DISRUPTION_DATASET_ID = "company-disruption-observation-v1"
DATASET_IDS = (MARKET_DATASET_ID, DISRUPTION_DATASET_ID)
DATASET_MANIFEST_FORMAT = "one JSON document per committed generation/day/tick"
DATASET_MANIFEST_RECORDS = {
    MARKET_DATASET_ID: "one market observation per instrument",
    DISRUPTION_DATASET_ID: "one disruption observation per company",
}
_SAFE_TOKEN = re.compile(r"[^A-Za-z0-9_-]")


class ArchiveError(ValueError):
    """源训练数据或目标便携归档无法安全汇集。"""


def _require_mapping(value: Any, label: str) -> Mapping[str, Any]:
    if not isinstance(value, dict):
        raise ArchiveError(f"{label} must be a JSON object")
    return value


def _require_int(value: Any, label: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ArchiveError(f"{label} must be an integer")
    return value


def _require_text(value: Any, label: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ArchiveError(f"{label} must be non-empty text")
    return value.strip()


def _observation_paths(input_dir: Path) -> List[Path]:
    selected: Dict[str, Path] = {}
    for path in sorted(input_dir.glob("observations-*.json")):
        selected[path.name] = path
    for path in sorted(input_dir.glob("observations-*.json.data")):
        raw_name = path.name[: -len(".data")]
        if raw_name not in selected:
            selected[path.name] = path
    return [selected[name] for name in sorted(selected)]


def _load_observation(path: Path, expected_dataset: str) -> Dict[str, Any]:
    try:
        document = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as failure:
        raise ArchiveError(f"{path}: {failure}") from failure
    mapping = dict(_require_mapping(document, path.name))
    if _require_int(mapping.get("schemaVersion"), f"{path.name}.schemaVersion") != 1:
        raise ArchiveError(f"{path.name}: unsupported schemaVersion")
    if mapping.get("dataset") != expected_dataset:
        raise ArchiveError(f"{path.name}: unexpected dataset id")
    _require_text(mapping.get("generationId"), f"{path.name}.generationId")
    _require_int(mapping.get("dayId"), f"{path.name}.dayId")
    _require_int(mapping.get("tick"), f"{path.name}.tick")
    if not isinstance(mapping.get("records"), list):
        raise ArchiveError(f"{path.name}.records must be an array")
    recorded_at = mapping.get("recordedAt")
    if recorded_at is not None and not isinstance(recorded_at, str):
        raise ArchiveError(f"{path.name}.recordedAt must be text")
    return mapping


def _logical_bytes(document: Mapping[str, Any]) -> bytes:
    payload = dict(document)
    payload.pop("recordedAt", None)
    return json.dumps(
        payload,
        sort_keys=True,
        separators=(",", ":"),
        ensure_ascii=False,
    ).encode("utf-8")


def _logical_fingerprint(document: Mapping[str, Any]) -> str:
    digest = hashlib.sha256(_logical_bytes(document)).hexdigest()
    return digest[:32]


def _safe_token(value: str) -> str:
    return _SAFE_TOKEN.sub("_", value) or "dataset"


def _target_observation_name(document: Mapping[str, Any]) -> str:
    generation = _safe_token(
        _require_text(document.get("generationId"), "document.generationId")
    )
    day = _require_int(document.get("dayId"), "document.dayId")
    tick = _require_int(document.get("tick"), "document.tick")
    return (
        f"observations-{generation}-{day}-{tick}-"
        f"{_logical_fingerprint(document)}.json"
    )


def _validate_dataset_manifest(path: Path, dataset_id: str) -> Mapping[str, Any]:
    if not path.exists():
        raise ArchiveError(f"missing dataset manifest: {path}")
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as failure:
        raise ArchiveError(f"{path.name}: {failure}") from failure
    manifest = _require_mapping(value, f"{path.name}")
    if manifest.get("schemaVersion") != 1 or manifest.get("dataset") != dataset_id:
        raise ArchiveError(f"{path.name}: manifest does not match {dataset_id}")
    created_at = manifest.get("createdAt")
    if not isinstance(created_at, str) or not created_at.strip():
        raise ArchiveError(f"{path.name}: manifest createdAt is missing")
    if (
        manifest.get("format") != DATASET_MANIFEST_FORMAT
        or manifest.get("records") != DATASET_MANIFEST_RECORDS[dataset_id]
    ):
        raise ArchiveError(f"{path.name}: manifest fields are incomplete")
    return manifest


def _write_new_atomic(path: Path, data: bytes) -> bool:
    if path.exists():
        return False
    path.parent.mkdir(parents=True, exist_ok=True)
    pending = path.with_name(
        f".{path.name}.tmp-{os.getpid()}-{hashlib.sha1(str(path).encode()).hexdigest()[:8]}"
    )
    try:
        pending.write_bytes(data)
        pending.replace(path)
        return True
    finally:
        if pending.exists():
            pending.unlink()


def _write_scope_manifest(scope_root: Path, scope_id: str) -> None:
    manifest_path = scope_root / TRAINING_ARCHIVE_MANIFEST
    existing = read_archive_scope(scope_root)
    if existing is not None:
        if existing != scope_id:
            raise ArchiveError(
                f"{manifest_path}: datasetScopeId={existing} does not match {scope_id}"
            )
        return
    payload = {
        "schemaVersion": TRAINING_ARCHIVE_SCHEMA_VERSION,
        "format": TRAINING_ARCHIVE_FORMAT,
        "datasetScopeId": scope_id,
    }
    data = (json.dumps(payload, indent=2, sort_keys=True) + "\n").encode("utf-8")
    _write_new_atomic(manifest_path, data)


def _recorded_at(document: Mapping[str, Any]) -> str:
    value = document.get("recordedAt")
    return value if isinstance(value, str) else ""


def _write_observation(
    source_path: Path,
    target_dir: Path,
    document: Mapping[str, Any],
    summary: Dict[str, int],
) -> None:
    target_name = _target_observation_name(document)
    target_path = target_dir / target_name
    if target_path.exists():
        existing = _load_observation(target_path, str(document["dataset"]))
        if _logical_bytes(existing) != _logical_bytes(document):
            raise ArchiveError(
                f"{target_path}: content fingerprint collision from {source_path}"
            )
        # 同一状态被多次复制或重存时保留最早记录时间，避免旧公共前缀被误判为新分支。
        if (
            _recorded_at(document)
            and (
                not _recorded_at(existing)
                or _recorded_at(document) < _recorded_at(existing)
            )
        ):
            pending = target_path.with_name(f".{target_path.name}.tmp-{os.getpid()}")
            try:
                pending.write_bytes(source_path.read_bytes())
                pending.replace(target_path)
            finally:
                if pending.exists():
                    pending.unlink()
            summary["updatedRecordedAt"] += 1
        else:
            summary["deduplicated"] += 1
        return
    payload = json.dumps(document, ensure_ascii=False, separators=(",", ":")).encode(
        "utf-8"
    )
    if _write_new_atomic(target_path, payload):
        summary["copied"] += 1
    else:
        summary["deduplicated"] += 1


def _collect_dataset(
    sources: Sequence[Path],
    target_dir: Path,
    dataset_id: str,
) -> Dict[str, Any]:
    if target_dir.exists() and not target_dir.is_dir():
        raise ArchiveError(f"target dataset path is not a directory: {target_dir}")
    target_dir.mkdir(parents=True, exist_ok=True)
    summary = {
        "sourceFiles": 0,
        "copied": 0,
        "deduplicated": 0,
        "updatedRecordedAt": 0,
    }
    first_manifest: Mapping[str, Any] | None = None
    seen_sources = set()
    for source_dir in sources:
        resolved_source = source_dir.resolve()
        if resolved_source in seen_sources or resolved_source == target_dir.resolve():
            continue
        seen_sources.add(resolved_source)
        source_manifest = _validate_dataset_manifest(
            source_dir / "dataset.json", dataset_id
        )
        if first_manifest is None:
            first_manifest = source_manifest
        observation_paths = _observation_paths(source_dir)
        for source_path in observation_paths:
            summary["sourceFiles"] += 1
            document = _load_observation(source_path, dataset_id)
            _write_observation(source_path, target_dir, document, summary)
    if summary["sourceFiles"] == 0:
        raise ArchiveError(f"no observation files found for {dataset_id} in {sources}")

    target_manifest_path = target_dir / "dataset.json"
    if target_manifest_path.exists():
        _validate_dataset_manifest(target_manifest_path, dataset_id)
    else:
        if first_manifest is None:
            raise ArchiveError(f"missing source manifest for {dataset_id}")
        data = (json.dumps(first_manifest, indent=2, sort_keys=True) + "\n").encode(
            "utf-8"
        )
        _write_new_atomic(target_manifest_path, data)
    summary["observationFiles"] = len(_observation_paths(target_dir))
    return summary


def collect_training_archive(
    inputs: Sequence[Path],
    output_root: Path,
) -> Dict[str, Any]:
    output_root = output_root.resolve()
    grouped: Dict[Tuple[str, str], List[Path]] = defaultdict(list)
    for input_root in inputs:
        for dataset_id in DATASET_IDS:
            for source_dir, scope in find_dataset_directories(
                Path(input_root), dataset_id
            ):
                resolved_source = source_dir.resolve()
                if (
                    output_root == resolved_source
                    or output_root in resolved_source.parents
                ):
                    continue
                grouped[(scope, dataset_id)].append(source_dir)
    if not grouped:
        raise ArchiveError("no supported training dataset directories were found")

    result: Dict[str, Any] = {
        "archiveFormat": TRAINING_ARCHIVE_FORMAT,
        "schemaVersion": TRAINING_ARCHIVE_SCHEMA_VERSION,
        "outputRoot": str(output_root),
        "scopes": {},
    }
    for (scope, dataset_id), sources in sorted(grouped.items()):
        scope_dir = output_root / scope
        _write_scope_manifest(scope_dir, scope)
        summary = _collect_dataset(
            sorted(sources),
            scope_dir / dataset_id,
            dataset_id,
        )
        result["scopes"].setdefault(scope, {})[dataset_id] = summary
    return result


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--input",
        required=True,
        action="append",
        type=Path,
        help="saves root, save slot, legacy dataset directory, or shared archive; repeatable",
    )
    parser.add_argument(
        "--output",
        required=True,
        type=Path,
        help="portable training archive root, e.g. <saves>\\sector_bourse_training",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parse_args(sys.argv[1:] if argv is None else argv)
    try:
        result = collect_training_archive(args.input, args.output)
    except (ArchiveError, TrainingInputError, OSError) as failure:
        print(f"training archive collection failed: {failure}", file=sys.stderr)
        return 2
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
