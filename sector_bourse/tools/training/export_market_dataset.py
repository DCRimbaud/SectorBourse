#!/usr/bin/env python3
"""把 market-dataset-v1 观察导出为可复现的带标签 CSV。

职责：发现便携训练归档或旧存档内的市场观察，按战役作用域和分支链去重/选路，生成连续
窗口、历史特征、未来标签与校验清单。
边界：只读离线 JSON，不启动游戏、不修改源数据；默认选择最新末端分支，全部末端分支必须
显式请求，避免在未说明的情况下重复共享前缀。
失败语义：输入损坏、作用域冲突、分支前驱无法判定或同一快照内容不一致时立即失败关闭。
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import sys
from collections import defaultdict
from pathlib import Path
from typing import Any, Dict, Iterable, List, Mapping, Sequence, Tuple

import training_contract
from training_branches import BranchNode, branch_rank, paths_to_leaves
from training_inputs import (
    DatasetInput,
    TrainingInputError,
    normalize_dataset_inputs,
)

DATASET_ID = "market-dataset-v1"
SCHEMA_VERSION = 1
SCRIPT_VERSION = "sector-bourse-training-export-v7"
MARKET_MODEL_VERSION = training_contract.MARKET_MODEL_VERSION
MAX_HORIZON_DAYS = 365
MAX_WINDOW_DAYS = MAX_HORIZON_DAYS + 1
DEFAULT_WINDOW_DAYS = MAX_WINDOW_DAYS
DEFAULT_WINDOW_STRIDE_DAYS = 365
DEFAULT_HORIZONS = training_contract.DEFAULT_HORIZONS
BRANCH_POLICIES = ("latest", "all")

CORE_COLUMNS = (
    "cleanMarkRaw",
    "bidRaw",
    "askRaw",
    "spreadBps",
    "effectiveSpreadBps",
    "lotSizeUnits",
    "baseVolumeAtOpenUnits",
    "tickBudgetUnits",
    "dailyPlayerBudgetUnits",
    "dailyPlayerConsumedUnits",
    "permanentImpactBps",
    "inventoryPressureBps",
    "inventoryPressureCapBps",
    "previousCleanMarkRaw",
)

PARTICIPANT_COLUMNS = (
    "seed",
    "retailAttentionPpm",
    "retailSentimentPpm",
    "institutionValuationGapPpm",
    "institutionTargetExposurePpm",
    "institutionRebalanceRatePpm",
    "factionBudgetUnits",
    "factionStrategicTargetPpm",
    "factionStrategicPressureBps",
    "externalSavingsRatePpm",
    "externalWithdrawalRatePpm",
    "retailActivityDeltaPpm",
    "institutionActivityDeltaPpm",
    "factionActivityDeltaPpm",
    "retailParticipationPpm",
    "institutionParticipationPpm",
    "factionParticipationPpm",
    "externalFlowPressureBps",
    "retailFlowPpm",
    "institutionFlowPpm",
    "factionFlowPpm",
    "flowPressureBps",
    "attentionPpm",
    "liquidityStressPpm",
    "borrowSupplyHintUnits",
)

# v3 新增四列必须对旧归档保持兼容；势力流和总压力在公开事件激活势力资金时还需要
# 流动性缩放前的活动量作分母，而提交后快照无法无损反推，因此 Rust 会写 null。这里
# 保留空值，禁止补成 0；仅在本次全部有效参与者行都具备该列时才把它发布到 CSV。
OPTIONAL_PARTICIPANT_COLUMNS = frozenset(
    ("retailFlowPpm", "institutionFlowPpm", "factionFlowPpm", "flowPressureBps")
)

SIGNAL_COLUMNS = (
    "signalCount",
    "signalEffectivePressureSum",
    "signalPositiveCount",
    "signalNegativeCount",
    "signalAttentionSum",
    "signalLiquiditySum",
)

COMPANY_FUNDAMENTAL_COLUMNS = (
    "companyListed",
    "companyCoveragePpm",
    "companyEconomicFlowProxy",
    "companyAssetProxy",
    "companyCoveredMarketCount",
    "companyMissingMarketCount",
    "companyLifecycleVersion",
    "companyValidObservationWindows",
    "companyMarketExposureCount",
    "companyActiveMarketExposureCount",
    "factionCompanyCount",
    "factionMarketCount",
    "factionEconomicFlowProxy",
    "factionAssetProxy",
    "sectorCompanyCount",
    "sectorEconomicFlowProxy",
    "sectorAssetProxy",
)

DERIVED_COLUMNS = (
    "pastReturn1dPpm",
    "pastReturn5dPpm",
    "pastReturn20dPpm",
    "pastReturn60dPpm",
    "pastReturn120dPpm",
    "pastReturn180dPpm",
    "realizedVolatility20dPpm",
    "realizedVolatility60dPpm",
    "companyEconomicFlowDelta1dPpm",
    "companyAssetDelta1dPpm",
    "companyCoveredMarketDelta1d",
    "companyEconomicFlowDelta5dPpm",
    "companyAssetDelta5dPpm",
    "companyAssetDelta20dPpm",
    "companyEconomicFlowDelta20dPpm",
    "companyCoveredMarketDelta20d",
    "companyEconomicFlowDelta60dPpm",
    "companyAssetDelta60dPpm",
    "companyCoveredMarketDelta60d",
    "companyEconomicFlowDelta120dPpm",
    "companyAssetDelta120dPpm",
    "companyCoveredMarketDelta120d",
    "companyEconomicFlowDelta180dPpm",
    "companyAssetDelta180dPpm",
    "factionEconomicFlowDelta1dPpm",
    "factionAssetDelta1dPpm",
    "factionMarketDelta1d",
    "factionEconomicFlowDelta5dPpm",
    "factionAssetDelta5dPpm",
    "factionMarketDelta5d",
    "factionAssetDelta20dPpm",
    "factionMarketDelta20d",
    "factionEconomicFlowDelta60dPpm",
    "factionAssetDelta60dPpm",
    "factionMarketDelta60d",
    "sectorEconomicFlowDelta1dPpm",
    "sectorAssetDelta1dPpm",
    "sectorEconomicFlowDelta5dPpm",
    "sectorAssetDelta5dPpm",
    "sectorEconomicFlowDelta60dPpm",
    "sectorAssetDelta60dPpm",
)


class DatasetError(ValueError):
    """Raised when the source dataset is incomplete or inconsistent."""


def _require_mapping(value: Any, label: str) -> Mapping[str, Any]:
    if not isinstance(value, dict):
        raise DatasetError(f"{label} must be a JSON object")
    return value


def _require_int(value: Any, label: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise DatasetError(f"{label} must be an integer")
    return value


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


def _round_half_away(numerator: int, denominator: int) -> int:
    if denominator <= 0:
        raise DatasetError("denominator must be positive")
    negative = numerator < 0
    magnitude = abs(numerator)
    rounded = (magnitude + denominator // 2) // denominator
    return -rounded if negative else rounded


def _observation_paths(input_dir: Path) -> List[Path]:
    selected: Dict[str, Path] = {}
    for path in sorted(input_dir.glob("observations-*.json")):
        selected[path.name] = path
    for path in sorted(input_dir.glob("observations-*.json.data")):
        raw_name = path.name[: -len(".data")]
        if raw_name not in selected:
            selected[path.name] = path
    return [selected[name] for name in sorted(selected)]


def _normalize_input_dirs(
    input_dirs: Path | Sequence[Path],
) -> List[DatasetInput]:
    """把单个或多个输入根展开为唯一的数据集目录和作用域。

    真实游戏会把同一战役的观察分散到多个存档槽：每个槽都在
    `<saves>/<saveDir>/sector_bourse/datasets/<scope>/market-dataset-v1` 下保存旧数据；
    新版本则把同一战役的观察写入独立归档 `<saves>/sector_bourse_training/<scope>`。
    输入可以是任一数据集目录、作用域目录、分享归档根或 saves 根，递归发现后按稳定作用域
    合并。不同作用域才给 generationId 加前缀，避免两个战役的 `0000000001` 串档。
    """
    try:
        return normalize_dataset_inputs(input_dirs, DATASET_ID)
    except TrainingInputError as failure:
        raise DatasetError(str(failure)) from failure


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
        if document.get("dataset") != DATASET_ID:
            raise DatasetError(f"{path.name}: unexpected dataset id")
        if _require_int(document.get("schemaVersion"), f"{path.name}.schemaVersion") != SCHEMA_VERSION:
            raise DatasetError(f"{path.name}: unsupported schema version")
        documents.append((path, document))
    return documents


def _canonical_record_bytes(record: Mapping[str, Any]) -> bytes:
    return (
        json.dumps(
            record,
            sort_keys=True,
            separators=(",", ":"),
            ensure_ascii=False,
        )
        + "\n"
    ).encode("utf-8")


def _previous_day_summary_hash(record: Mapping[str, Any]) -> str:
    participant = record.get("participant")
    if not isinstance(participant, Mapping):
        return ""
    value = participant.get("previousDaySummaryHash")
    return value.strip() if isinstance(value, str) else ""


def _collect_nodes(
    documents: Sequence[Tuple[str, str | None, Path, Mapping[str, Any]]]
) -> Dict[Tuple[str, str, str], List[BranchNode[Mapping[str, Any]]]]:
    """按快照身份收集节点并按作用域/代际/标的拆分时间线。

    同一 `snapshotHash` 在两份复制归档里出现时必须逐字段一致；只忽略保存时间
    `recordedAt`。同一 day/tick 下不同 snapshotHash 是回档重玩产生的候选分支，不能在这里
    当成重复记录丢弃。
    """
    by_key: Dict[
        Tuple[str, str, str, int, int, str],
        Tuple[BranchNode[Mapping[str, Any]], bytes],
    ] = {}
    for dataset_scope, _namespace_scope, path, document in documents:
        document_generation = _require_text(
            document.get("generationId"), f"{path.name}.generationId"
        )
        document_model_version = _require_text(
            document.get("marketModelVersion"), f"{path.name}.marketModelVersion"
        )
        if document_model_version != MARKET_MODEL_VERSION:
            raise DatasetError(
                f"{path.name}: marketModelVersion {document_model_version!r} differs "
                f"from required {MARKET_MODEL_VERSION!r}; delete old datasets and "
                "recollect with the current market kernel"
            )
        recorded_at_value = document.get("recordedAt")
        recorded_at = (
            recorded_at_value.strip()
            if isinstance(recorded_at_value, str)
            else ""
        )
        records = document.get("records")
        if not isinstance(records, list):
            raise DatasetError(f"{path.name}.records must be an array")
        for index, raw_record in enumerate(records):
            record = _require_mapping(raw_record, f"{path.name}.records[{index}]")
            generation = _require_text(
                record.get("generationId"), f"{path.name}.records[{index}].generationId"
            )
            if generation != document_generation:
                raise DatasetError(f"{path.name}: record generation differs from document")
            instrument = _require_text(
                record.get("instrumentId"), f"{path.name}.records[{index}].instrumentId"
            )
            day = _require_int(record.get("dayId"), f"{path.name}.records[{index}].dayId")
            tick = _require_int(record.get("tick"), f"{path.name}.records[{index}].tick")
            snapshot_hash = _require_text(
                record.get("snapshotHash"),
                f"{path.name}.records[{index}].snapshotHash",
            )
            node = BranchNode(
                day=day,
                tick=tick,
                snapshot_hash=snapshot_hash,
                previous_hash=_previous_day_summary_hash(record),
                recorded_at=recorded_at,
                payload=record,
            )
            key = (
                dataset_scope,
                generation,
                instrument,
                node.day,
                node.tick,
                node.snapshot_hash,
            )
            canonical = _canonical_record_bytes(record)
            existing_entry = by_key.get(key)
            if existing_entry is None:
                by_key[key] = (node, canonical)
                continue
            existing, existing_bytes = existing_entry
            if canonical != existing_bytes:
                raise DatasetError(
                    f"conflicting records for scope={dataset_scope} "
                    f"generation={generation} instrument={instrument} "
                    f"day={day} tick={tick} snapshot={snapshot_hash}"
                )
            # 多份副本合并时保留最早记录时间，防止复制归档把旧节点伪装成新分支。
            if recorded_at and (
                not existing.recorded_at or recorded_at < existing.recorded_at
            ):
                by_key[key] = (
                    BranchNode(
                        day=existing.day,
                        tick=existing.tick,
                        snapshot_hash=existing.snapshot_hash,
                        previous_hash=existing.previous_hash,
                        recorded_at=recorded_at,
                        payload=existing.payload,
                    ),
                    canonical,
                )

    grouped: Dict[
        Tuple[str, str, str],
        List[BranchNode[Mapping[str, Any]]],
    ] = defaultdict(list)
    for (scope, generation, instrument, _day, _tick, _snapshot), (
        node,
        _canonical,
    ) in by_key.items():
        grouped[(scope, generation, instrument)].append(node)
    for values in grouped.values():
        values.sort(key=lambda item: (item.day, item.tick, item.snapshot_hash))
    return dict(grouped)


def _collect_series(
    documents: Sequence[Tuple[str, str | None, Path, Mapping[str, Any]]],
    branch_policy: str = "latest",
) -> Tuple[
    Dict[Tuple[str, str], List[Mapping[str, Any]]],
    Dict[str, Any],
]:
    """选择线性或全部分支，并返回可导出的序列及分支摘要。"""
    if branch_policy not in BRANCH_POLICIES:
        raise DatasetError(
            f"branchPolicy must be one of: {', '.join(BRANCH_POLICIES)}"
        )
    grouped = _collect_nodes(documents)
    namespace_by_scope = {
        document[0]: document[1]
        for document in documents
        if document[1] is not None
    }
    result: Dict[Tuple[str, str], List[Mapping[str, Any]]] = {}
    series_with_multiple_leaves = 0
    leaf_paths_discovered = 0
    leaf_paths_selected = 0
    for (scope, generation, instrument), nodes in sorted(grouped.items()):
        namespace_scope = namespace_by_scope.get(scope)
        base_generation = (
            f"{namespace_scope}::{generation}"
            if namespace_scope is not None
            else generation
        )
        try:
            paths = paths_to_leaves(
                nodes,
                f"scope={scope} generation={generation} instrument={instrument}",
            )
        except ValueError as failure:
            raise DatasetError(str(failure)) from failure
        if not paths:
            continue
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
            exported_generation = base_generation
            if branch_policy == "all" and len(paths) > 1:
                path_digest = hashlib.sha256(
                    "\n".join(node.snapshot_hash for node in path).encode("ascii")
                ).hexdigest()[:12]
                exported_generation = f"{base_generation}::branch-{path_digest}"
            records = [node.payload for node in path]
            series_key = (exported_generation, instrument)
            if series_key in result:
                raise DatasetError(
                    f"duplicate exported series identity: {exported_generation}/{instrument}"
                )
            result[series_key] = records
    branching = {
        "policy": branch_policy,
        "seriesWithMultipleLeafPaths": series_with_multiple_leaves,
        "leafPathsDiscovered": leaf_paths_discovered,
        "leafPathsSelected": leaf_paths_selected,
    }
    return result, branching


def _signal_features(participant: Mapping[str, Any] | None) -> Dict[str, int]:
    if participant is None:
        return {
            "signalCount": 0,
            "signalEffectivePressureSum": 0,
            "signalPositiveCount": 0,
            "signalNegativeCount": 0,
            "signalAttentionSum": 0,
            "signalLiquiditySum": 0,
        }
    signals = participant.get("sourceSignals", [])
    if not isinstance(signals, list):
        raise DatasetError("participant.sourceSignals must be an array")
    effective_pressure = 0
    positive = 0
    negative = 0
    attention = 0
    liquidity = 0
    for index, raw_signal in enumerate(signals):
        signal = _require_mapping(raw_signal, f"sourceSignals[{index}]")
        pressure = _require_int(
            signal.get("effectivePressureDeltaBps"),
            f"sourceSignals[{index}].effectivePressureDeltaBps",
        )
        effective_pressure += pressure
        positive += int(pressure > 0)
        negative += int(pressure < 0)
        attention += _require_int(
            signal.get("attentionDeltaPpm"), f"sourceSignals[{index}].attentionDeltaPpm"
        )
        liquidity += _require_int(
            signal.get("liquidityReductionPpm", 0),
            f"sourceSignals[{index}].liquidityReductionPpm",
        )
    return {
        "signalCount": len(signals),
        "signalEffectivePressureSum": effective_pressure,
        "signalPositiveCount": positive,
        "signalNegativeCount": negative,
        "signalAttentionSum": attention,
        "signalLiquiditySum": liquidity,
    }


def _flatten_record(record: Mapping[str, Any], generation: str, instrument: str) -> Dict[str, Any]:
    row: Dict[str, Any] = {
        "generationId": generation,
        "instrumentId": instrument,
        "dayId": _require_int(record.get("dayId"), "dayId"),
        "tick": _require_int(record.get("tick"), "tick"),
        "snapshotHash": _require_text(record.get("snapshotHash"), "snapshotHash"),
        "instrumentStatus": _require_text(record.get("instrumentStatus"), "instrumentStatus"),
        "availability": _require_text(record.get("availability"), "availability"),
    }
    for column in CORE_COLUMNS:
        row[column] = _require_int(record.get(column), column)
    participant = record.get("participant")
    participant_mapping = (
        _require_mapping(participant, "participant") if participant is not None else None
    )
    for column in PARTICIPANT_COLUMNS:
        if participant_mapping is None or column not in participant_mapping:
            row[column] = ""
        elif column in OPTIONAL_PARTICIPANT_COLUMNS:
            row[column] = _optional_int(participant_mapping, column)
        else:
            row[column] = _require_int(participant_mapping[column], column)
    row.update(_signal_features(participant_mapping))
    company_raw = record.get("companyFundamentals")
    company = (
        _require_mapping(company_raw, "companyFundamentals")
        if company_raw is not None
        else None
    )
    row.update(_company_fundamental_features(company))
    return row


def _optional_int(mapping: Mapping[str, Any] | None, key: str) -> str | int:
    if mapping is None or key not in mapping or mapping[key] is None:
        return ""
    return _require_int(mapping[key], "companyFundamentals." + key)


def _company_fundamental_features(
    company: Mapping[str, Any] | None,
) -> Dict[str, Any]:
    missing = {column: "" for column in COMPANY_FUNDAMENTAL_COLUMNS}
    if company is None:
        return missing
    listed = company.get("listed")
    if not isinstance(listed, bool):
        raise DatasetError("companyFundamentals.listed must be a boolean")
    covered = company.get("coveredMarketIds", [])
    missing_markets = company.get("missingMarketIds", [])
    exposures = company.get("marketExposures", [])
    if not isinstance(covered, list) or not all(isinstance(value, str) for value in covered):
        raise DatasetError("companyFundamentals.coveredMarketIds must be a string array")
    if not isinstance(missing_markets, list) or not all(
        isinstance(value, str) for value in missing_markets
    ):
        raise DatasetError("companyFundamentals.missingMarketIds must be a string array")
    if not isinstance(exposures, list):
        raise DatasetError("companyFundamentals.marketExposures must be an array")
    active_exposures = 0
    for index, raw_exposure in enumerate(exposures):
        exposure = _require_mapping(
            raw_exposure, f"companyFundamentals.marketExposures[{index}]"
        )
        active = exposure.get("activeEconomy")
        if not isinstance(active, bool):
            raise DatasetError(
                f"companyFundamentals.marketExposures[{index}].activeEconomy must be a boolean"
            )
        active_exposures += int(active)
    return {
        "companyListed": int(listed),
        "companyCoveragePpm": _optional_int(company, "coveragePpm"),
        "companyEconomicFlowProxy": _optional_int(company, "economicFlowProxy"),
        "companyAssetProxy": _optional_int(company, "assetProxy"),
        "companyCoveredMarketCount": len(covered),
        "companyMissingMarketCount": len(missing_markets),
        "companyLifecycleVersion": _optional_int(company, "lifecycleVersion"),
        "companyValidObservationWindows": _optional_int(
            company, "validObservationWindows"
        ),
        "companyMarketExposureCount": len(exposures),
        "companyActiveMarketExposureCount": active_exposures,
        "factionCompanyCount": _optional_int(company, "factionCompanyCount"),
        "factionMarketCount": _optional_int(company, "factionMarketCount"),
        "factionEconomicFlowProxy": _optional_int(
            company, "factionEconomicFlowProxy"
        ),
        "factionAssetProxy": _optional_int(company, "factionAssetProxy"),
        "sectorCompanyCount": _optional_int(company, "sectorCompanyCount"),
        "sectorEconomicFlowProxy": _optional_int(
            company, "sectorEconomicFlowProxy"
        ),
        "sectorAssetProxy": _optional_int(company, "sectorAssetProxy"),
    }


def _round_half_away_float(value: float) -> int:
    if value >= 0:
        return int(math.floor(value + 0.5))
    return int(math.ceil(value - 0.5))


def _ratio_change_ppm(current: Any, previous: Any) -> str | int:
    if current == "" or previous == "":
        return ""
    current_value = int(current)
    previous_value = int(previous)
    if previous_value <= 0:
        return ""
    return _round_half_away(
        (current_value - previous_value) * 1_000_000, previous_value
    )


def _absolute_change(current: Any, previous: Any) -> str | int:
    if current == "" or previous == "":
        return ""
    return int(current) - int(previous)


def _consecutive_history_row(
    rows: Sequence[Mapping[str, Any]], index: int, lag: int
) -> Mapping[str, Any] | None:
    """返回严格相隔 ``lag`` 个连续游戏日的过去行；缺日返回 None，禁止跨缺口拼接。"""
    lookback = index - lag
    if lookback < 0:
        return None
    if int(rows[index]["dayId"]) - int(rows[lookback]["dayId"]) != lag:
        return None
    return rows[lookback]


def _add_history_features(rows: List[Dict[str, Any]]) -> None:
    """只使用当前和过去连续日，生成多周期回报、波动与经营惯性特征。

    `market-wave-v2` 同时包含 4-19 日短周期、180 日个股周期与 540 日全市场周期；
    训练特征因此保留原有 1/5/20 日字段，并补充 60/120/180 日收益与经营代理变化。
    全部计算只读取当前行及更早的连续日，不能用未来价格或跨缺口拼接制造伪历史。
    """
    return_lags = (1, 5, 20, 60, 120, 180)
    covered_market_lags = frozenset((1, 20, 60, 120))
    faction_lags = frozenset((1, 5, 20, 60))
    faction_flow_lags = frozenset((1, 5, 60))
    sector_lags = frozenset((1, 5, 60))

    for index, row in enumerate(rows):
        current_mark = int(row["cleanMarkRaw"])
        for lag in return_lags:
            previous = _consecutive_history_row(rows, index, lag)
            previous_mark = int(previous["cleanMarkRaw"]) if previous is not None else ""
            row[f"pastReturn{lag}dPpm"] = _ratio_change_ppm(
                current_mark, previous_mark
            )

            # 公司经营代理决定基本面锚；1-180 日变化用于识别真实扩张、收缩与停产。
            row[f"companyEconomicFlowDelta{lag}dPpm"] = _ratio_change_ppm(
                row["companyEconomicFlowProxy"],
                previous["companyEconomicFlowProxy"] if previous is not None else "",
            )
            row[f"companyAssetDelta{lag}dPpm"] = _ratio_change_ppm(
                row["companyAssetProxy"],
                previous["companyAssetProxy"] if previous is not None else "",
            )
            if lag in covered_market_lags:
                row[f"companyCoveredMarketDelta{lag}d"] = _absolute_change(
                    row["companyCoveredMarketCount"],
                    previous["companyCoveredMarketCount"] if previous is not None else "",
                )
            if lag in faction_lags:
                if lag in faction_flow_lags:
                    row[f"factionEconomicFlowDelta{lag}dPpm"] = _ratio_change_ppm(
                        row["factionEconomicFlowProxy"],
                        previous["factionEconomicFlowProxy"]
                        if previous is not None
                        else "",
                    )
                row[f"factionAssetDelta{lag}dPpm"] = _ratio_change_ppm(
                    row["factionAssetProxy"],
                    previous["factionAssetProxy"] if previous is not None else "",
                )
                row[f"factionMarketDelta{lag}d"] = _absolute_change(
                    row["factionMarketCount"],
                    previous["factionMarketCount"] if previous is not None else "",
                )
            if lag in sector_lags:
                row[f"sectorEconomicFlowDelta{lag}dPpm"] = _ratio_change_ppm(
                    row["sectorEconomicFlowProxy"],
                    previous["sectorEconomicFlowProxy"] if previous is not None else "",
                )
                row[f"sectorAssetDelta{lag}dPpm"] = _ratio_change_ppm(
                    row["sectorAssetProxy"],
                    previous["sectorAssetProxy"] if previous is not None else "",
                )

        for window in (20, 60):
            returns: List[float] = []
            start = max(1, index - (window - 1))
            for return_index in range(start, index + 1):
                earlier = int(rows[return_index - 1]["cleanMarkRaw"])
                later = int(rows[return_index]["cleanMarkRaw"])
                if (
                    int(rows[return_index]["dayId"])
                    - int(rows[return_index - 1]["dayId"])
                    != 1
                    or earlier <= 0
                ):
                    returns = []
                    break
                returns.append((later - earlier) / earlier * 1_000_000.0)
            if len(returns) == window:
                mean = sum(returns) / len(returns)
                variance = sum((value - mean) ** 2 for value in returns) / len(
                    returns
                )
                row[f"realizedVolatility{window}dPpm"] = _round_half_away_float(
                    math.sqrt(max(0.0, variance))
                )
            else:
                row[f"realizedVolatility{window}dPpm"] = ""


def _label_series(rows: List[Dict[str, Any]], horizons: Sequence[int]) -> None:
    horizon_set = set(horizons)
    max_horizon = max(horizons)
    for anchor_index, anchor in enumerate(rows):
        anchor_day = int(anchor["dayId"])
        anchor_mark = int(anchor["cleanMarkRaw"])
        if anchor_mark <= 0:
            raise DatasetError("cleanMarkRaw must be positive")
        peak = anchor_mark
        maximum_drawdown = 0
        for step in range(1, max_horizon + 1):
            target_index = anchor_index + step
            if target_index >= len(rows):
                break
            current = rows[target_index]
            if int(current["dayId"]) != anchor_day + step:
                break
            current_mark = int(current["cleanMarkRaw"])
            if current_mark <= 0:
                raise DatasetError("cleanMarkRaw must be positive")
            peak = max(peak, current_mark)
            drawdown = _round_half_away((peak - current_mark) * 1_000_000, peak)
            maximum_drawdown = max(maximum_drawdown, drawdown)
            if step not in horizon_set:
                continue
            anchor["future_return_ppm_" + str(step)] = _round_half_away(
                (current_mark - anchor_mark) * 1_000_000, anchor_mark
            )
            anchor["max_drawdown_ppm_" + str(step)] = maximum_drawdown
            anchor["target_day_" + str(step)] = int(current["dayId"])


def _longest_consecutive_run(records: Sequence[Mapping[str, Any]]) -> int:
    days = sorted({int(record["dayId"]) for record in records})
    if not days:
        return 0
    longest = 1
    current = 1
    for previous, day in zip(days, days[1:]):
        if day == previous + 1:
            current += 1
            longest = max(longest, current)
        else:
            current = 1
    return longest


def _selected_participant_columns(rows: Sequence[Mapping[str, Any]]) -> List[str]:
    """只发布在全部有效参与者行中完整的参与者列。

    旧归档没有 v3 资金流列；公开事件激活时 `factionFlowPpm` 与 `flowPressureBps`
    也可能是显式空值。MATLAB 特征矩阵把任一缺失值视为整行无效，因此这里整列省略
    可选列，保留这些样本已有的稳定特征，而不是补零或让旧数据整行被过滤。
    """
    participant_rows = [
        row for row in rows if row.get("retailAttentionPpm", "") != ""
    ]
    complete = {
        column
        for column in OPTIONAL_PARTICIPANT_COLUMNS
        if participant_rows and all(row.get(column, "") != "" for row in participant_rows)
    }
    return [
        column
        for column in PARTICIPANT_COLUMNS
        if column not in OPTIONAL_PARTICIPANT_COLUMNS or column in complete
    ]


def _column_order(
    horizons: Sequence[int], participant_columns: Sequence[str]
) -> List[str]:
    columns = [
        "generationId",
        "instrumentId",
        "windowIndex",
        "windowStartDay",
        "windowEndDay",
        "dayId",
        "tick",
        "snapshotHash",
        "instrumentStatus",
        "availability",
    ]
    columns.extend(CORE_COLUMNS)
    columns.extend(participant_columns)
    columns.extend(SIGNAL_COLUMNS)
    columns.extend(COMPANY_FUNDAMENTAL_COLUMNS)
    columns.extend(DERIVED_COLUMNS)
    for horizon in horizons:
        columns.extend(
            (
                "future_return_ppm_" + str(horizon),
                "max_drawdown_ppm_" + str(horizon),
                "target_day_" + str(horizon),
            )
        )
    return columns


def _canonical_json_bytes(value: Mapping[str, Any]) -> bytes:
    return (
        json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True)
        + "\n"
    ).encode("utf-8")


def _write_json_atomic(path: Path, value: Mapping[str, Any]) -> None:
    pending = path.with_name(path.name + ".tmp")
    data = (json.dumps(value, indent=2, sort_keys=True) + "\n").encode("utf-8")
    try:
        pending.write_bytes(data)
        pending.replace(path)
    finally:
        if pending.exists():
            pending.unlink()


def export_dataset(
    input_dir: Path | Sequence[Path],
    output_csv: Path,
    horizons: Sequence[int] = DEFAULT_HORIZONS,
    window_days: int = DEFAULT_WINDOW_DAYS,
    window_stride_days: int = DEFAULT_WINDOW_STRIDE_DAYS,
    require_min_days_per_series: int = 0,
    branch_policy: str = "latest",
) -> Dict[str, Any]:
    """导出输入根下发现的全部分支快照，并写入可复核的 manifest 伴随文件。"""
    checked_horizons = tuple(sorted(set(int(value) for value in horizons)))
    if (
        not checked_horizons
        or checked_horizons[0] <= 0
        or checked_horizons[-1] > MAX_HORIZON_DAYS
    ):
        raise DatasetError(f"horizons must be within 1..{MAX_HORIZON_DAYS} days")
    if window_days <= 0 or window_days > MAX_WINDOW_DAYS:
        raise DatasetError(f"windowDays must be within 1..{MAX_WINDOW_DAYS}")
    if window_stride_days <= 0:
        raise DatasetError("windowStrideDays must be positive")
    if require_min_days_per_series < 0:
        raise DatasetError("requireMinDaysPerSeries must be non-negative")
    if branch_policy not in BRANCH_POLICIES:
        raise DatasetError(
            f"branchPolicy must be one of: {', '.join(BRANCH_POLICIES)}"
        )
    normalized_inputs = _normalize_input_dirs(input_dir)
    include_scope_metadata = (
        len(normalized_inputs) > 1
        or len({entry.scope for entry in normalized_inputs}) > 1
    )
    documents: List[Tuple[str, str | None, Path, Mapping[str, Any]]] = []
    for normalized in normalized_inputs:
        try:
            loaded = _load_documents(normalized.path)
        except DatasetError as failure:
            raise DatasetError(f"{normalized.scope}: {failure}") from failure
        for path, document in loaded:
            documents.append(
                (normalized.scope, normalized.namespace_scope, path, document)
            )
    series, branching = _collect_series(documents, branch_policy)
    series_runs = {
        key: _longest_consecutive_run(records)
        for key, records in series.items()
    }
    if require_min_days_per_series > 0:
        short = [
            f"{generation}/{instrument}={run_days}"
            for (generation, instrument), run_days in sorted(series_runs.items())
            if run_days < require_min_days_per_series
        ]
        if short:
            preview = ", ".join(short[:5])
            suffix = "" if len(short) <= 5 else f" (+{len(short) - 5} more)"
            raise DatasetError(
                "series below required consecutive-day threshold "
                f"{require_min_days_per_series}: {preview}{suffix}"
            )
    rows: List[Dict[str, Any]] = []
    for (generation, instrument), records in sorted(series.items()):
        ordered = sorted(records, key=lambda value: int(value["dayId"]))
        flattened_all = [
            _flatten_record(record, generation, instrument)
            for record in ordered
        ]
        _add_history_features(flattened_all)
        emitted: Dict[int, Dict[str, Any]] = {}
        for window_index, start in enumerate(range(0, len(ordered), window_stride_days)):
            stop = min(start + window_days, len(flattened_all))
            if start >= stop:
                continue
            window_rows = [dict(row) for row in flattened_all[start:stop]]
            # 每个窗口只能使用本窗口内的未来行，不能用窗口外数据偷看标签。
            _label_series(window_rows, checked_horizons)
            window_start_day = int(window_rows[0]["dayId"])
            window_end_day = int(window_rows[-1]["dayId"])
            for row in window_rows:
                row["windowIndex"] = window_index
                row["windowStartDay"] = window_start_day
                row["windowEndDay"] = window_end_day
                day = int(row["dayId"])
                existing = emitted.get(day)
                if existing is None:
                    emitted[day] = row
                    continue
                existing_features = {
                    key: value
                    for key, value in existing.items()
                    if key not in ("windowIndex", "windowStartDay", "windowEndDay")
                    and not key.startswith(("future_return_ppm_", "max_drawdown_ppm_", "target_day_"))
                }
                current_features = {
                    key: value
                    for key, value in row.items()
                    if key not in ("windowIndex", "windowStartDay", "windowEndDay")
                    and not key.startswith(("future_return_ppm_", "max_drawdown_ppm_", "target_day_"))
                }
                if existing_features != current_features:
                    raise DatasetError(
                        f"overlapping windows disagree for {generation}/{instrument} day {day}"
                    )
                existing_labels = sum(
                    1
                    for key, value in existing.items()
                    if key.startswith("future_return_ppm_") and value != ""
                )
                current_labels = sum(
                    1
                    for key, value in row.items()
                    if key.startswith("future_return_ppm_") and value != ""
                )
                if current_labels > existing_labels:
                    emitted[day] = row
        rows.extend(emitted[day] for day in sorted(emitted))

    output_csv.parent.mkdir(parents=True, exist_ok=True)
    participant_columns = _selected_participant_columns(rows)
    columns = _column_order(checked_horizons, participant_columns)
    with output_csv.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=columns, lineterminator="\n")
        writer.writeheader()
        for row in rows:
            writer.writerow({column: row.get(column, "") for column in columns})

    manifest = {
        "scriptVersion": SCRIPT_VERSION,
        "manifestSchemaVersion": training_contract.MANIFEST_SCHEMA_VERSION,
        "dataset": DATASET_ID,
        "schemaVersion": SCHEMA_VERSION,
        "marketModelVersion": MARKET_MODEL_VERSION,
        "trainingContractVersion": training_contract.TRAINING_CONTRACT_VERSION,
        "trainingContractSha256": training_contract.contract_sha256(),
        "horizons": list(checked_horizons),
        "windowDays": window_days,
        "windowStrideDays": window_stride_days,
        "inputFiles": [
            {
                **({"scope": dataset_scope} if include_scope_metadata else {}),
                "name": path.name,
                "sha256": _hash_file(path),
            }
            for dataset_scope, _namespace_scope, path, _document in documents
        ],
        "outputCsv": output_csv.name,
        "outputSha256": _hash_file(output_csv),
        "seriesCount": len(series),
        "rowCount": len(rows),
        "quality": {
            "minConsecutiveDaysPerSeries": min(series_runs.values(), default=0),
            "maxConsecutiveDaysPerSeries": max(series_runs.values(), default=0),
            "labeledRowsByHorizon": {
                str(horizon): sum(
                    1
                    for row in rows
                    if row.get("future_return_ppm_" + str(horizon), "") != ""
                )
                for horizon in checked_horizons
            },
            "branching": branching,
        },
        "columns": columns,
        "schema": training_contract.dataset_schema(
            checked_horizons,
            CORE_COLUMNS,
            participant_columns,
            SIGNAL_COLUMNS,
            COMPANY_FUNDAMENTAL_COLUMNS,
            DERIVED_COLUMNS,
            window_days,
            window_stride_days,
        ),
        "parameterDomains": training_contract.parameter_domain_contracts(),
    }
    manifest["manifestPayloadSha256"] = hashlib.sha256(
        _canonical_json_bytes(manifest)
    ).hexdigest()
    manifest_path = output_csv.with_suffix(output_csv.suffix + ".manifest.json")
    _write_json_atomic(manifest_path, manifest)
    return manifest


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--input",
        required=True,
        action="append",
        type=Path,
        help=(
            "market-dataset-v1 dir, campaign scope dir, shared training archive, "
            "or saves root; repeat to pool independent inputs"
        ),
    )
    parser.add_argument("--output", required=True, type=Path, help="destination CSV")
    parser.add_argument(
        "--horizons",
        default=",".join(str(value) for value in DEFAULT_HORIZONS),
        help="comma-separated forward horizons in days",
    )
    parser.add_argument("--window-days", type=int, default=DEFAULT_WINDOW_DAYS)
    parser.add_argument(
        "--window-stride-days", type=int, default=DEFAULT_WINDOW_STRIDE_DAYS
    )
    parser.add_argument(
        "--require-min-days-per-series",
        type=int,
        default=0,
        help="fail export if any instrument series has fewer consecutive days",
    )
    parser.add_argument(
        "--branch-policy",
        choices=BRANCH_POLICIES,
        default="latest",
        help=(
            "latest follows the newest observed leaf path; all exports every "
            "leaf path as a separate generationId (shared prefixes are repeated)"
        ),
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parse_args(sys.argv[1:] if argv is None else argv)
    try:
        horizons = tuple(int(value) for value in args.horizons.split(",") if value.strip())
        manifest = export_dataset(
            args.input,
            args.output,
            horizons,
            args.window_days,
            args.window_stride_days,
            args.require_min_days_per_series,
            args.branch_policy,
        )
    except (DatasetError, OSError, json.JSONDecodeError) as failure:
        print(f"training export failed: {failure}", file=sys.stderr)
        return 2
    print(json.dumps(manifest, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
