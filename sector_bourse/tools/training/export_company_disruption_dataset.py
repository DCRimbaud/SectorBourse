#!/usr/bin/env python3
"""公司停产观察数据集导出器。

职责：从便携训练归档、作用域目录或旧存档数据集中发现 `company-disruption-observation-v1`，
整理为确定 CSV 和 manifest，并校验缺失证据不会被伪造成零值。
边界：只读离线 JSON，不启动游戏、不修改源数据、不训练模型。该数据集当前没有市场观察的
前日摘要链接，因此同一身份出现不同保存时间时确定性选择较新的保存观察，原始分支全部保留。
失败语义：输入损坏、同一保存批次出现冲突值或必需列缺失时立即失败关闭。
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import sys
from pathlib import Path
from typing import Any, Dict, List, Mapping, Optional, Sequence, Tuple

import training_contract
from training_inputs import TrainingInputError, normalize_dataset_inputs

DATASET_ID = "company-disruption-observation-v1"
SCHEMA_VERSION = 1
SCRIPT_VERSION = "sector-bourse-company-disruption-export-v3"
DOMAIN_ID = "company_disruption_valuation"
REQUIRED_COLUMNS = tuple(training_contract.domain_by_id(DOMAIN_ID).required_columns)
IDENTITY_COLUMNS = ("generationId", "companyId", "instrumentId", "dayId", "tick")
OPTIONAL_COLUMNS = (
    "companyStateHash",
    "shutdownBaselineStateHash",
    "lastValidObservationDay",
)
CSV_COLUMNS = IDENTITY_COLUMNS + REQUIRED_COLUMNS + OPTIONAL_COLUMNS
NULLABLE_COLUMNS = (
    "remainingDisruptionDays",
    "elapsedObservationDays",
    "permanentDamageCostRaw",
    "restartCostRaw",
    "cleanMarkRaw",
)


class DatasetError(ValueError):
    """源数据集缺失、损坏或与训练合同不一致。"""


def _require_mapping(value: Any, label: str) -> Mapping[str, Any]:
    if not isinstance(value, dict):
        raise DatasetError(f"{label} must be a JSON object")
    return value


def _require_int(value: Any, label: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise DatasetError(f"{label} must be an integer")
    return value


def _optional_int(value: Any, label: str) -> Optional[int]:
    if value is None:
        return None
    return _require_int(value, label)


def _require_text(value: Any, label: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise DatasetError(f"{label} must be non-empty text")
    return value.strip()


def _hash_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _observation_paths(input_dir: Path) -> List[Path]:
    selected: Dict[str, Path] = {}
    for path in sorted(input_dir.glob("observations-*.json")):
        selected[path.name] = path
    for path in sorted(input_dir.glob("observations-*.json.data")):
        raw_name = path.name[: -len(".data")]
        if raw_name not in selected:
            selected[path.name] = path
    return [selected[name] for name in sorted(selected)]


def _load_documents(input_dir: Path) -> List[Tuple[Path, Mapping[str, Any]]]:
    paths = _observation_paths(input_dir)
    if not paths:
        raise DatasetError(
            f"no observations-*.json or observations-*.json.data files found under {input_dir}"
        )
    documents: List[Tuple[Path, Mapping[str, Any]]] = []
    for path in paths:
        with path.open("r", encoding="utf-8") as handle:
            document = _require_mapping(json.load(handle), path.name)
        if document.get("schemaVersion") != SCHEMA_VERSION:
            raise DatasetError(f"{path.name}: unexpected schemaVersion")
        if document.get("dataset") != DATASET_ID:
            raise DatasetError(f"{path.name}: unexpected dataset id")
        _require_text(document.get("generationId"), f"{path.name}: generationId")
        _require_int(document.get("dayId"), f"{path.name}: dayId")
        _require_int(document.get("tick"), f"{path.name}: tick")
        if not isinstance(document.get("records"), list):
            raise DatasetError(f"{path.name}: records must be a list")
        documents.append((path, document))
    return documents


def _parse_record(
    path: Path, document: Mapping[str, Any], raw: Any, index: int
) -> Dict[str, Any]:
    label = f"{path.name}: records[{index}]"
    record = _require_mapping(raw, label)
    for column in REQUIRED_COLUMNS:
        if column not in record:
            raise DatasetError(f"{label}: missing required column {column}")

    generation_id = _require_text(record.get("generationId"), f"{label}: generationId")
    if generation_id != document.get("generationId"):
        raise DatasetError(f"{label}: generationId differs from document")
    day_id = _require_int(record.get("dayId"), f"{label}: dayId")
    if day_id != document.get("dayId"):
        raise DatasetError(f"{label}: dayId differs from document")
    tick = _require_int(record.get("tick"), f"{label}: tick")
    if tick != document.get("tick"):
        raise DatasetError(f"{label}: tick differs from document")
    company_id = _require_text(record.get("companyId"), f"{label}: companyId")
    instrument_id = _require_text(record.get("instrumentId"), f"{label}: instrumentId")

    monthly_income = _require_int(
        record.get("monthlyOperatingIncomeRaw"), f"{label}: monthlyOperatingIncomeRaw"
    )
    if monthly_income < 0:
        raise DatasetError(f"{label}: monthlyOperatingIncomeRaw must be non-negative")
    row: Dict[str, Any] = {
        "generationId": generation_id,
        "companyId": company_id,
        "instrumentId": instrument_id,
        "dayId": day_id,
        "tick": tick,
        "monthlyOperatingIncomeRaw": monthly_income,
    }
    for column in NULLABLE_COLUMNS:
        value = _optional_int(record.get(column), f"{label}: {column}")
        if value is not None and value < 0:
            raise DatasetError(f"{label}: {column} must be non-negative")
        if column == "cleanMarkRaw" and value is not None and value <= 0:
            raise DatasetError(f"{label}: cleanMarkRaw must be positive")
        row[column] = value

    for column in ("companyStateHash", "shutdownBaselineStateHash"):
        value = record.get(column)
        row[column] = None if value is None else _require_text(value, f"{label}: {column}")
    last_valid = _optional_int(record.get("lastValidObservationDay"), f"{label}: lastValidObservationDay")
    if last_valid is not None and last_valid < -1:
        raise DatasetError(f"{label}: lastValidObservationDay must be at least -1")
    row["lastValidObservationDay"] = last_valid
    return row


def _load_rows_with_metadata(
    input_dir: Path | Sequence[Path],
) -> Tuple[List[Dict[str, Any]], List[Dict[str, str]], Dict[str, int]]:
    try:
        normalized_inputs = normalize_dataset_inputs(input_dir, DATASET_ID)
    except TrainingInputError as failure:
        raise DatasetError(str(failure)) from failure
    include_scope_metadata = (
        len(normalized_inputs) > 1
        or len({entry.scope for entry in normalized_inputs}) > 1
    )
    rows_by_key: Dict[Tuple[str, str, int, int], Dict[str, Any]] = {}
    recorded_at_by_key: Dict[Tuple[str, str, int, int], str] = {}
    sources: List[Dict[str, str]] = []
    branch_candidates_resolved = 0
    duplicate_rows = 0
    for normalized in normalized_inputs:
        documents = _load_documents(normalized.path)
        for path, document in documents:
            source = {"file": path.name, "sha256": _hash_file(path)}
            if include_scope_metadata:
                source["scope"] = normalized.scope
            sources.append(source)
            recorded_at_value = document.get("recordedAt")
            recorded_at = (
                recorded_at_value.strip()
                if isinstance(recorded_at_value, str)
                else ""
            )
            exported_generation = (
                f"{normalized.namespace_scope}::{document['generationId']}"
                if normalized.namespace_scope is not None
                else str(document["generationId"])
            )
            for index, raw in enumerate(document["records"]):
                row = _parse_record(path, document, raw, index)
                row["generationId"] = exported_generation
                key = (
                    row["generationId"],
                    row["companyId"],
                    row["dayId"],
                    row["tick"],
                )
                existing = rows_by_key.get(key)
                if existing is None:
                    rows_by_key[key] = row
                    recorded_at_by_key[key] = recorded_at
                    continue
                if existing == row:
                    duplicate_rows += 1
                    continue
                previous_recorded_at = recorded_at_by_key[key]
                if recorded_at == previous_recorded_at:
                    raise DatasetError(f"{path.name}: conflicting duplicate record {key}")
                if recorded_at > previous_recorded_at:
                    rows_by_key[key] = row
                    recorded_at_by_key[key] = recorded_at
                branch_candidates_resolved += 1
    rows = sorted(
        rows_by_key.values(),
        key=lambda item: (
            item["generationId"],
            item["dayId"],
            item["tick"],
            item["companyId"],
        ),
    )
    stats = {
        "branchCandidatesResolvedByLatestRecordedAt": branch_candidates_resolved,
        "duplicateRowsRemoved": duplicate_rows,
    }
    return rows, sources, stats


def load_rows(
    input_dir: Path | Sequence[Path],
) -> Tuple[List[Dict[str, Any]], List[Dict[str, str]]]:
    rows, sources, _stats = _load_rows_with_metadata(input_dir)
    return rows, sources


def _is_complete(row: Mapping[str, Any]) -> bool:
    return all(row.get(column) is not None for column in REQUIRED_COLUMNS)


def _manifest_payload(
    output_path: Path,
    rows: List[Dict[str, Any]],
    sources: List[Dict[str, str]],
    branch_stats: Mapping[str, int],
) -> Dict[str, Any]:
    complete_rows = sum(1 for row in rows if _is_complete(row))
    contract = training_contract.domain_by_id(DOMAIN_ID)
    return {
        "schemaVersion": 1,
        "datasetId": DATASET_ID,
        "scriptVersion": SCRIPT_VERSION,
        "trainingContractVersion": training_contract.TRAINING_CONTRACT_VERSION,
        "trainingContractSha256": training_contract.contract_sha256(),
        "domainId": DOMAIN_ID,
        "requiredColumns": list(contract.required_columns),
        "columns": list(CSV_COLUMNS),
        "rowCount": len(rows),
        "completeRowCount": complete_rows,
        "incompleteRowCount": len(rows) - complete_rows,
        "sourceFiles": sources,
        "branchResolution": dict(branch_stats),
        "outputSha256": _hash_file(output_path),
    }


def export_dataset(input_dir: Path | Sequence[Path], output_path: Path) -> Dict[str, Any]:
    rows, sources, branch_stats = _load_rows_with_metadata(input_dir)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    with output_path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(CSV_COLUMNS), lineterminator="\n")
        writer.writeheader()
        for row in rows:
            writer.writerow(
                {
                    column: "" if row.get(column) is None else row.get(column)
                    for column in CSV_COLUMNS
                }
            )
    manifest = _manifest_payload(output_path, rows, sources, branch_stats)
    manifest_path = output_path.with_name(output_path.name + ".manifest.json")
    manifest_path.write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Export company-disruption-observation-v1 JSON into deterministic CSV."
    )
    parser.add_argument(
        "--input",
        required=True,
        action="append",
        type=Path,
        help=(
            "company disruption dataset dir, campaign scope dir, shared training "
            "archive, or saves root; repeatable"
        ),
    )
    parser.add_argument("--output", required=True, type=Path, help="output CSV path")
    arguments = parser.parse_args()
    try:
        manifest = export_dataset(arguments.input, arguments.output)
    except (DatasetError, OSError, json.JSONDecodeError) as failure:
        print(f"error: {failure}", file=sys.stderr)
        return 1
    print(
        f"exported rows={manifest['rowCount']} complete={manifest['completeRowCount']} "
        f"incomplete={manifest['incompleteRowCount']} output={arguments.output}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
