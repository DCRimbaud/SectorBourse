#!/usr/bin/env python3
"""公司停产观察数据集导出器。

职责：从便携训练归档、作用域目录或旧存档数据集中发现 `company-disruption-observation-v1`，
整理为确定 CSV 和 manifest，并校验缺失证据不会被伪造成零值。
边界：只读离线 JSON，不启动游戏、不修改源数据、不训练模型。新记录携带对应市场的
`marketSnapshotHash` 与 `marketPreviousDaySummaryHash`，导出器复用市场分支图；旧记录缺少
链接时按唯一前日状态兼容续接，无法判定的重叠分支失败关闭。
失败语义：输入损坏、同一保存批次出现冲突值、摘要相同但内容不同或必需列缺失时立即失败。
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List, Mapping, Optional, Sequence, Tuple

import training_contract
from training_branches import BranchNode, branch_rank, paths_to_leaves
from training_inputs import TrainingInputError, normalize_dataset_inputs

DATASET_ID = "company-disruption-observation-v1"
SCHEMA_VERSION = 1
SCRIPT_VERSION = "sector-bourse-company-disruption-export-v4"
DOMAIN_ID = "company_disruption_valuation"
REQUIRED_COLUMNS = tuple(training_contract.domain_by_id(DOMAIN_ID).required_columns)
IDENTITY_COLUMNS = ("generationId", "companyId", "instrumentId", "dayId", "tick")
OPTIONAL_COLUMNS = (
    "companyStateHash",
    "shutdownBaselineStateHash",
    "lastValidObservationDay",
    "marketSnapshotHash",
    "marketPreviousDaySummaryHash",
)
CSV_COLUMNS = IDENTITY_COLUMNS + REQUIRED_COLUMNS + OPTIONAL_COLUMNS
NULLABLE_COLUMNS = (
    "remainingDisruptionDays",
    "elapsedObservationDays",
    "permanentDamageCostRaw",
    "restartCostRaw",
    "cleanMarkRaw",
)
BRANCH_POLICIES = ("latest", "all")


class DatasetError(ValueError):
    """源数据集缺失、损坏或与训练合同不一致。"""


@dataclass(frozen=True)
class _Observation:
    """保留导出列与分支定位元数据的单条公司停产观察。"""

    row: Dict[str, Any]
    recorded_at: str
    branch_snapshot_hash: str | None
    branch_previous_hash: str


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
        recorded_at = document.get("recordedAt")
        if recorded_at is not None and not isinstance(recorded_at, str):
            raise DatasetError(f"{path.name}: recordedAt must be text")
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
    snapshot_raw = record.get("marketSnapshotHash")
    snapshot_hash = (
        None
        if snapshot_raw is None
        else _require_text(snapshot_raw, f"{label}: marketSnapshotHash")
    )
    previous_raw = record.get("marketPreviousDaySummaryHash")
    previous_hash = (
        None
        if previous_raw in (None, "")
        else _require_text(previous_raw, f"{label}: marketPreviousDaySummaryHash")
    )
    if previous_hash is not None and snapshot_hash is None:
        raise DatasetError(
            f"{label}: marketPreviousDaySummaryHash requires marketSnapshotHash"
        )
    row["marketSnapshotHash"] = snapshot_hash
    row["marketPreviousDaySummaryHash"] = previous_hash
    return row


def _load_rows_with_metadata(
    input_dir: Path | Sequence[Path],
    branch_policy: str = "latest",
) -> Tuple[List[Dict[str, Any]], List[Dict[str, str]], Dict[str, int]]:
    if branch_policy not in BRANCH_POLICIES:
        raise DatasetError(
            f"branchPolicy must be one of: {', '.join(BRANCH_POLICIES)}"
        )
    try:
        normalized_inputs = normalize_dataset_inputs(input_dir, DATASET_ID)
    except TrainingInputError as failure:
        raise DatasetError(str(failure)) from failure
    include_scope_metadata = (
        len(normalized_inputs) > 1
        or len({entry.scope for entry in normalized_inputs}) > 1
    )
    sources: List[Dict[str, str]] = []
    observations_by_exact: Dict[Tuple[Any, ...], _Observation] = {}
    batch_payload: Dict[Tuple[Any, ...], bytes] = {}
    snapshot_payload: Dict[Tuple[Any, ...], bytes] = {}
    duplicate_rows = 0
    for normalized in normalized_inputs:
        documents = _load_documents(normalized.path)
        for path, document in documents:
            model_version = document.get("marketModelVersion")
            if (
                not isinstance(model_version, str)
                or model_version != training_contract.MARKET_MODEL_VERSION
            ):
                raise DatasetError(
                    f"{path.name}: marketModelVersion {model_version!r} differs "
                    f"from required {training_contract.MARKET_MODEL_VERSION!r}; "
                    "delete old datasets and recollect with the current market kernel"
                )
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
                identity = (
                    row["generationId"],
                    row["companyId"],
                    row["instrumentId"],
                    row["dayId"],
                    row["tick"],
                )
                canonical = (
                    json.dumps(
                        row,
                        sort_keys=True,
                        separators=(",", ":"),
                        ensure_ascii=False,
                    )
                    + "\n"
                ).encode("utf-8")
                batch_key = identity + (recorded_at,)
                previous_batch = batch_payload.get(batch_key)
                if previous_batch is not None and previous_batch != canonical:
                    raise DatasetError(
                        f"{path.name}: conflicting duplicate record {identity}"
                    )
                batch_payload[batch_key] = canonical

                snapshot_hash = row["marketSnapshotHash"]
                if snapshot_hash is not None:
                    snapshot_key = identity + (snapshot_hash,)
                    previous_snapshot = snapshot_payload.get(snapshot_key)
                    if (
                        previous_snapshot is not None
                        and previous_snapshot != canonical
                    ):
                        raise DatasetError(
                            f"{path.name}: conflicting company observations share "
                            f"market snapshot {snapshot_hash} for {identity}"
                        )
                    snapshot_payload[snapshot_key] = canonical

                exact_key = identity + (
                    snapshot_hash or "",
                    row["marketPreviousDaySummaryHash"] or "",
                    canonical,
                )
                observation = _Observation(
                    row=row,
                    recorded_at=recorded_at,
                    branch_snapshot_hash=snapshot_hash,
                    branch_previous_hash=row["marketPreviousDaySummaryHash"] or "",
                )
                existing = observations_by_exact.get(exact_key)
                if existing is None:
                    observations_by_exact[exact_key] = observation
                    continue
                duplicate_rows += 1
                if recorded_at and (
                    not existing.recorded_at or recorded_at < existing.recorded_at
                ):
                    observations_by_exact[exact_key] = _Observation(
                        row=existing.row,
                        recorded_at=recorded_at,
                        branch_snapshot_hash=existing.branch_snapshot_hash,
                        branch_previous_hash=existing.branch_previous_hash,
                    )

    grouped: Dict[
        Tuple[str, str, str],
        List[_Observation],
    ] = {}
    for observation in observations_by_exact.values():
        row = observation.row
        key = (row["generationId"], row["companyId"], row["instrumentId"])
        grouped.setdefault(key, []).append(observation)

    rows: List[Dict[str, Any]] = []
    series_with_multiple_leaves = 0
    leaf_paths_discovered = 0
    leaf_paths_selected = 0
    legacy_synthetic_nodes = 0
    for (generation_id, company_id, instrument_id), observations in sorted(
        grouped.items()
    ):
        nodes: List[BranchNode[_Observation]] = []
        for observation in observations:
            row = observation.row
            snapshot_hash = observation.branch_snapshot_hash
            if snapshot_hash is None:
                legacy_synthetic_nodes += 1
                legacy_payload = json.dumps(
                    row,
                    sort_keys=True,
                    separators=(",", ":"),
                    ensure_ascii=False,
                ).encode("utf-8")
                snapshot_hash = "legacy-" + hashlib.sha256(
                    legacy_payload
                ).hexdigest()[:32]
            nodes.append(
                BranchNode(
                    day=int(row["dayId"]),
                    tick=int(row["tick"]),
                    snapshot_hash=snapshot_hash,
                    previous_hash=observation.branch_previous_hash,
                    recorded_at=observation.recorded_at,
                    payload=observation,
                )
            )
        try:
            paths = paths_to_leaves(
                nodes,
                "company_disruption "
                f"generation={generation_id} company={company_id} instrument={instrument_id}",
            )
        except ValueError as failure:
            raise DatasetError(str(failure)) from failure
        paths.sort(key=branch_rank)
        leaf_paths_discovered += len(paths)
        if branch_policy == "latest":
            selected_paths = [paths[-1]]
        else:
            selected_paths = paths
        leaf_paths_selected += len(selected_paths)
        if len(paths) > 1:
            series_with_multiple_leaves += 1
        for path in selected_paths:
            exported_generation = generation_id
            if branch_policy == "all" and len(paths) > 1:
                branch_digest = hashlib.sha256(
                    "\n".join(node.snapshot_hash for node in path).encode("utf-8")
                ).hexdigest()[:12]
                exported_generation = f"{generation_id}::branch-{branch_digest}"
            for node in path:
                row = dict(node.payload.row)
                row["generationId"] = exported_generation
                rows.append(row)

    rows.sort(
        key=lambda item: (
            item["generationId"],
            item["dayId"],
            item["tick"],
            item["companyId"],
            item["instrumentId"],
        )
    )
    stats = {
        "policy": branch_policy,
        "seriesWithMultipleLeafPaths": series_with_multiple_leaves,
        "leafPathsDiscovered": leaf_paths_discovered,
        "leafPathsSelected": leaf_paths_selected,
        "legacySyntheticNodes": legacy_synthetic_nodes,
        "duplicateRowsRemoved": duplicate_rows,
    }
    return rows, sources, stats


def load_rows(
    input_dir: Path | Sequence[Path],
    branch_policy: str = "latest",
) -> Tuple[List[Dict[str, Any]], List[Dict[str, str]]]:
    rows, sources, _stats = _load_rows_with_metadata(input_dir, branch_policy)
    return rows, sources


def _is_complete(row: Mapping[str, Any]) -> bool:
    return all(row.get(column) is not None for column in REQUIRED_COLUMNS)


def _manifest_payload(
    output_path: Path,
    rows: List[Dict[str, Any]],
    sources: List[Dict[str, str]],
    branch_stats: Mapping[str, Any],
) -> Dict[str, Any]:
    complete_rows = sum(1 for row in rows if _is_complete(row))
    contract = training_contract.domain_by_id(DOMAIN_ID)
    return {
        "schemaVersion": 1,
        "datasetId": DATASET_ID,
        "marketModelVersion": training_contract.MARKET_MODEL_VERSION,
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


def export_dataset(
    input_dir: Path | Sequence[Path],
    output_path: Path,
    branch_policy: str = "latest",
) -> Dict[str, Any]:
    rows, sources, branch_stats = _load_rows_with_metadata(
        input_dir, branch_policy
    )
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
    parser.add_argument(
        "--branch-policy",
        choices=BRANCH_POLICIES,
        default="latest",
        help="latest keeps the newest observed leaf path; all exports every leaf path",
    )
    arguments = parser.parse_args()
    try:
        manifest = export_dataset(
            arguments.input,
            arguments.output,
            arguments.branch_policy,
        )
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
