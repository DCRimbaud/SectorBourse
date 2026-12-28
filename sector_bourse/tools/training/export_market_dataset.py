#!/usr/bin/env python3
"""Export market-dataset-v1 JSON files into a labeled, reproducible CSV."""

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

DATASET_ID = "market-dataset-v1"
SCHEMA_VERSION = 1
SCRIPT_VERSION = "sector-bourse-training-export-v4"
MAX_HORIZON_DAYS = 365
MAX_WINDOW_DAYS = MAX_HORIZON_DAYS + 1
DEFAULT_WINDOW_DAYS = MAX_WINDOW_DAYS
DEFAULT_WINDOW_STRIDE_DAYS = 365
DEFAULT_HORIZONS = training_contract.DEFAULT_HORIZONS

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
    "attentionPpm",
    "liquidityStressPpm",
    "borrowSupplyHintUnits",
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
    "realizedVolatility20dPpm",
    "companyEconomicFlowDelta1dPpm",
    "companyAssetDelta1dPpm",
    "companyCoveredMarketDelta1d",
    "companyEconomicFlowDelta5dPpm",
    "companyAssetDelta5dPpm",
    "companyAssetDelta20dPpm",
    "factionEconomicFlowDelta1dPpm",
    "factionAssetDelta1dPpm",
    "factionMarketDelta1d",
    "factionEconomicFlowDelta5dPpm",
    "factionAssetDelta5dPpm",
    "factionMarketDelta5dPpm",
    "factionAssetDelta20dPpm",
    "factionMarketDelta20dPpm",
    "sectorEconomicFlowDelta1dPpm",
    "sectorAssetDelta1dPpm",
    "sectorEconomicFlowDelta5dPpm",
    "sectorAssetDelta5dPpm",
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


def _collect_series(
    documents: Sequence[Tuple[Path, Mapping[str, Any]]]
) -> Dict[Tuple[str, str], List[Mapping[str, Any]]]:
    by_identity: Dict[Tuple[str, str, int], Mapping[str, Any]] = {}
    for path, document in documents:
        document_generation = _require_text(
            document.get("generationId"), f"{path.name}.generationId"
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
            key = (generation, instrument, day)
            existing = by_identity.get(key)
            if existing is None or tick > _require_int(existing.get("tick"), "existing.tick"):
                by_identity[key] = record
                continue
            if tick == _require_int(existing.get("tick"), "existing.tick"):
                existing_hash = _require_text(existing.get("snapshotHash"), "snapshotHash")
                current_hash = _require_text(record.get("snapshotHash"), "snapshotHash")
                if existing_hash != current_hash:
                    raise DatasetError(
                        f"conflicting records for generation={generation} "
                        f"instrument={instrument} day={day} tick={tick}"
                    )

    result: Dict[Tuple[str, str], List[Mapping[str, Any]]] = defaultdict(list)
    for (generation, instrument, _day), record in sorted(by_identity.items()):
        result[(generation, instrument)].append(record)
    return dict(result)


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
        row[column] = (
            _require_int(participant_mapping.get(column), column)
            if participant_mapping is not None and column in participant_mapping
            else ""
        )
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


def _add_history_features(rows: List[Dict[str, Any]]) -> None:
    """只使用当前和过去连续日，生成回报、波动、经营与扩张惯性特征。"""
    for index, row in enumerate(rows):
        for lag in (1, 5, 20):
            lookback = index - lag
            consecutive = (
                lookback >= 0
                and int(row["dayId"]) - int(rows[lookback]["dayId"]) == lag
            )
            current_mark = int(row["cleanMarkRaw"])
            previous_mark = (
                int(rows[lookback]["cleanMarkRaw"]) if consecutive else ""
            )
            row[f"pastReturn{lag}dPpm"] = _ratio_change_ppm(
                current_mark, previous_mark
            )
            if lag == 1:
                row["companyEconomicFlowDelta1dPpm"] = _ratio_change_ppm(
                    row["companyEconomicFlowProxy"],
                    rows[lookback]["companyEconomicFlowProxy"] if consecutive else "",
                )
                row["companyAssetDelta1dPpm"] = _ratio_change_ppm(
                    row["companyAssetProxy"],
                    rows[lookback]["companyAssetProxy"] if consecutive else "",
                )
                row["companyCoveredMarketDelta1d"] = _absolute_change(
                    row["companyCoveredMarketCount"],
                    rows[lookback]["companyCoveredMarketCount"] if consecutive else "",
                )
                row["factionEconomicFlowDelta1dPpm"] = _ratio_change_ppm(
                    row["factionEconomicFlowProxy"],
                    rows[lookback]["factionEconomicFlowProxy"] if consecutive else "",
                )
                row["factionAssetDelta1dPpm"] = _ratio_change_ppm(
                    row["factionAssetProxy"],
                    rows[lookback]["factionAssetProxy"] if consecutive else "",
                )
                row["factionMarketDelta1d"] = _absolute_change(
                    row["factionMarketCount"],
                    rows[lookback]["factionMarketCount"] if consecutive else "",
                )
                row["sectorEconomicFlowDelta1dPpm"] = _ratio_change_ppm(
                    row["sectorEconomicFlowProxy"],
                    rows[lookback]["sectorEconomicFlowProxy"] if consecutive else "",
                )
                row["sectorAssetDelta1dPpm"] = _ratio_change_ppm(
                    row["sectorAssetProxy"],
                    rows[lookback]["sectorAssetProxy"] if consecutive else "",
                )
            elif lag == 5:
                row["companyEconomicFlowDelta5dPpm"] = _ratio_change_ppm(
                    row["companyEconomicFlowProxy"],
                    rows[lookback]["companyEconomicFlowProxy"] if consecutive else "",
                )
                row["companyAssetDelta5dPpm"] = _ratio_change_ppm(
                    row["companyAssetProxy"],
                    rows[lookback]["companyAssetProxy"] if consecutive else "",
                )
                row["factionEconomicFlowDelta5dPpm"] = _ratio_change_ppm(
                    row["factionEconomicFlowProxy"],
                    rows[lookback]["factionEconomicFlowProxy"] if consecutive else "",
                )
                row["factionAssetDelta5dPpm"] = _ratio_change_ppm(
                    row["factionAssetProxy"],
                    rows[lookback]["factionAssetProxy"] if consecutive else "",
                )
                row["factionMarketDelta5d"] = _absolute_change(
                    row["factionMarketCount"],
                    rows[lookback]["factionMarketCount"] if consecutive else "",
                )
                row["sectorEconomicFlowDelta5dPpm"] = _ratio_change_ppm(
                    row["sectorEconomicFlowProxy"],
                    rows[lookback]["sectorEconomicFlowProxy"] if consecutive else "",
                )
                row["sectorAssetDelta5dPpm"] = _ratio_change_ppm(
                    row["sectorAssetProxy"],
                    rows[lookback]["sectorAssetProxy"] if consecutive else "",
                )
            elif lag == 20:
                row["companyAssetDelta20dPpm"] = _ratio_change_ppm(
                    row["companyAssetProxy"],
                    rows[lookback]["companyAssetProxy"] if consecutive else "",
                )
                row["factionAssetDelta20dPpm"] = _ratio_change_ppm(
                    row["factionAssetProxy"],
                    rows[lookback]["factionAssetProxy"] if consecutive else "",
                )
                row["factionMarketDelta20d"] = _absolute_change(
                    row["factionMarketCount"],
                    rows[lookback]["factionMarketCount"] if consecutive else "",
                )

        returns: List[float] = []
        start = max(1, index - 19)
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
        if len(returns) == 20:
            mean = sum(returns) / len(returns)
            variance = sum((value - mean) ** 2 for value in returns) / len(returns)
            row["realizedVolatility20dPpm"] = _round_half_away_float(
                math.sqrt(max(0.0, variance))
            )
        else:
            row["realizedVolatility20dPpm"] = ""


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


def _column_order(horizons: Sequence[int]) -> List[str]:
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
    columns.extend(PARTICIPANT_COLUMNS)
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
    input_dir: Path,
    output_csv: Path,
    horizons: Sequence[int] = DEFAULT_HORIZONS,
    window_days: int = DEFAULT_WINDOW_DAYS,
    window_stride_days: int = DEFAULT_WINDOW_STRIDE_DAYS,
    require_min_days_per_series: int = 0,
) -> Dict[str, Any]:
    """Export all observation files and write a manifest sidecar."""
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
    documents = _load_documents(input_dir)
    series = _collect_series(documents)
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
    columns = _column_order(checked_horizons)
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
        "trainingContractVersion": training_contract.TRAINING_CONTRACT_VERSION,
        "trainingContractSha256": training_contract.contract_sha256(),
        "horizons": list(checked_horizons),
        "windowDays": window_days,
        "windowStrideDays": window_stride_days,
        "inputFiles": [
            {"name": path.name, "sha256": _hash_file(path)} for path, _document in documents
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
        },
        "columns": columns,
        "schema": training_contract.dataset_schema(
            checked_horizons,
            CORE_COLUMNS,
            PARTICIPANT_COLUMNS,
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
    parser.add_argument("--input", required=True, type=Path, help="market-dataset-v1 directory")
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
        )
    except (DatasetError, OSError, json.JSONDecodeError) as failure:
        print(f"training export failed: {failure}", file=sys.stderr)
        return 2
    print(json.dumps(manifest, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
