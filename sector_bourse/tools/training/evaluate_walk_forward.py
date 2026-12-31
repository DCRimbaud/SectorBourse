#!/usr/bin/env python3
"""Offline walk-forward diagnostics with horizon-aware purge and embargo."""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, Iterable, List, Mapping, Sequence, Tuple

import training_contract
import training_walk_forward as walk_forward

TOOL_VERSION = "sector-bourse-walk-forward-evaluator-v3"
MIN_STD = 1e-12
PIVOT_EPSILON = 1e-12


class EvaluationError(ValueError):
    """Raised when offline evaluation cannot be proven leak-free and reproducible."""


@dataclass(frozen=True)
class Row:
    generation_id: str
    instrument_id: str
    day_id: int
    features: Tuple[float, ...]
    target: float
    spread_cost_ppm: float | None
    snapshot_hash: str


@dataclass(frozen=True)
class RidgeModel:
    feature_names: Tuple[str, ...]
    means: Tuple[float, ...]
    scales: Tuple[float, ...]
    coefficients: Tuple[float, ...]
    intercept: float

    def predict(self, features: Sequence[float]) -> float:
        value = self.intercept
        for index, coefficient in enumerate(self.coefficients):
            value += coefficient * ((features[index] - self.means[index]) / self.scales[index])
        return value


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _sha256_json(value: Any) -> str:
    encoded = (
        json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True) + "\n"
    ).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


def _write_json(path: Path, value: Any) -> None:
    pending = path.with_name(path.name + ".tmp")
    pending.write_text(
        json.dumps(value, indent=2, sort_keys=True, ensure_ascii=True) + "\n",
        encoding="utf-8",
    )
    pending.replace(path)


def _round_float(value: float, digits: int = 9) -> float | None:
    if value is None or not math.isfinite(value):
        return None
    rounded = round(float(value), digits)
    return 0.0 if rounded == 0.0 else rounded


def _round_list(values: Sequence[float]) -> List[float | None]:
    return [_round_float(value) for value in values]


def _parse_optional_float(value: str, label: str) -> float | None:
    text = value.strip()
    if text == "":
        return None
    try:
        parsed = float(text)
    except ValueError as failure:
        raise EvaluationError(f"{label} is not a number: {text}") from failure
    if not math.isfinite(parsed):
        raise EvaluationError(f"{label} must be finite")
    return parsed


def _parse_required_int(value: str, label: str) -> int:
    text = value.strip()
    try:
        parsed = int(text)
    except ValueError as failure:
        raise EvaluationError(f"{label} must be an integer: {text}") from failure
    if parsed < 0:
        raise EvaluationError(f"{label} must be non-negative")
    return parsed


def validate_manifest(
    csv_path: Path, manifest_path: Path | None, require_manifest: bool
) -> Dict[str, Any] | None:
    candidate = (
        manifest_path
        if manifest_path is not None
        else csv_path.with_suffix(csv_path.suffix + ".manifest.json")
    )
    if not candidate.exists():
        if require_manifest:
            raise EvaluationError(f"manifest is required but missing: {candidate}")
        return None
    try:
        manifest = json.loads(candidate.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as failure:
        raise EvaluationError(f"cannot read manifest {candidate}: {failure}") from failure
    if not isinstance(manifest, dict):
        raise EvaluationError("manifest root must be a JSON object")
    schema_version = manifest.get("manifestSchemaVersion", 1)
    if schema_version not in (1, 2, 3):
        raise EvaluationError(f"unsupported manifest schema version: {schema_version}")
    if schema_version >= 3 and manifest.get("marketModelVersion") != training_contract.MARKET_MODEL_VERSION:
        raise EvaluationError(
            "manifest marketModelVersion differs from the current training contract"
        )
    expected_name = manifest.get("outputCsv")
    if expected_name and expected_name != csv_path.name:
        raise EvaluationError(
            f"manifest outputCsv {expected_name!r} does not match {csv_path.name!r}"
        )
    expected_hash = manifest.get("outputSha256")
    if expected_hash and expected_hash != _sha256_file(csv_path):
        raise EvaluationError("CSV SHA-256 differs from manifest outputSha256")
    payload_hash = manifest.get("manifestPayloadSha256")
    if payload_hash is not None:
        payload = {key: value for key, value in manifest.items() if key != "manifestPayloadSha256"}
        if payload_hash != _sha256_json(payload):
            raise EvaluationError("manifest payload SHA-256 is inconsistent")
    return manifest


def select_feature_columns(
    domain_id: str, available_columns: Iterable[str]
) -> Tuple[str, ...]:
    domain = training_contract.domain_by_id(domain_id)
    if not domain.trainable:
        raise EvaluationError(f"domain {domain_id} is a policy contract, not trainable")
    available = set(available_columns)
    if domain_id == "director_forecast":
        preferred = (
            "signalCount",
            "signalEffectivePressureSum",
            "signalPositiveCount",
            "signalNegativeCount",
            "signalAttentionSum",
            "signalLiquiditySum",
            "attentionPpm",
            "liquidityStressPpm",
            "spreadBps",
            "effectiveSpreadBps",
            "baseVolumeAtOpenUnits",
            "dailyPlayerBudgetUnits",
            "permanentImpactBps",
            "inventoryPressureBps",
            "externalFlowPressureBps",
            "retailActivityDeltaPpm",
            "institutionActivityDeltaPpm",
            "factionActivityDeltaPpm",
            "flowPressureBps",
            "retailFlowPpm",
            "institutionFlowPpm",
            "factionFlowPpm",
            "eventCount",
            "eventPressureBps",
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
            "factionMarketDelta5d",
            "factionAssetDelta20dPpm",
            "factionMarketDelta20d",
            "sectorEconomicFlowDelta1dPpm",
            "sectorAssetDelta1dPpm",
            "sectorEconomicFlowDelta5dPpm",
            "sectorAssetDelta5dPpm",
        )
        selected = tuple(column for column in preferred if column in available)
        if len(selected) < 2:
            raise EvaluationError(
                "director_forecast diagnostics need at least two supported market features"
            )
        return selected
    missing = [column for column in domain.required_columns if column not in available]
    if missing:
        raise EvaluationError(
            f"domain {domain_id} requires unavailable columns: {', '.join(missing)}"
        )
    return domain.required_columns


def _cost_for_row(row: Mapping[str, str]) -> float | None:
    spread = _parse_optional_float(row.get("spreadBps", ""), "spreadBps")
    effective = _parse_optional_float(
        row.get("effectiveSpreadBps", ""), "effectiveSpreadBps"
    )
    values = []
    for value in (spread, effective):
        if value is not None:
            if value < 0.0:
                raise EvaluationError("spread cost columns must be non-negative")
            values.append(value)
    if not values:
        return None
    return max(values) * 100.0


def load_rows(
    csv_path: Path,
    horizon_days: int,
    feature_columns: Sequence[str],
) -> Tuple[List[Row], int, int]:
    target_column = f"future_return_ppm_{horizon_days}"
    try:
        handle = csv_path.open("r", encoding="utf-8", newline="")
    except OSError as failure:
        raise EvaluationError(f"cannot open CSV {csv_path}: {failure}") from failure
    with handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames is None:
            raise EvaluationError("CSV has no header")
        available = set(reader.fieldnames)
        required = ["generationId", "instrumentId", "dayId", target_column]
        missing_required = [column for column in required if column not in available]
        if missing_required:
            raise EvaluationError(
                f"CSV misses required columns: {', '.join(missing_required)}"
            )
        missing_features = [column for column in feature_columns if column not in available]
        if missing_features:
            raise EvaluationError(
                f"CSV misses feature columns: {', '.join(missing_features)}"
            )

        by_identity: Dict[Tuple[str, str, int], Row] = {}
        raw_hash: Dict[Tuple[str, str, int], str] = {}
        incomplete_rows = 0
        duplicate_rows = 0
        for line_number, raw in enumerate(reader, start=2):
            generation = (raw.get("generationId") or "").strip()
            instrument = (raw.get("instrumentId") or "").strip()
            if not generation or not instrument:
                raise EvaluationError(f"line {line_number}: blank generationId/instrumentId")
            day = _parse_required_int(raw.get("dayId", ""), f"line {line_number}.dayId")
            identity = (generation, instrument, day)
            snapshot_hash = (raw.get("snapshotHash") or "").strip()
            previous_hash = raw_hash.get(identity)
            if previous_hash is not None and snapshot_hash and previous_hash and snapshot_hash != previous_hash:
                raise EvaluationError(f"conflicting snapshotHash for {identity}")
            if snapshot_hash:
                raw_hash[identity] = snapshot_hash

            target = _parse_optional_float(
                raw.get(target_column, ""), f"line {line_number}.{target_column}"
            )
            features = [
                _parse_optional_float(raw.get(column, ""), f"line {line_number}.{column}")
                for column in feature_columns
            ]
            if target is None or any(value is None for value in features):
                incomplete_rows += 1
                continue
            cost = _cost_for_row(raw)
            row = Row(
                generation_id=generation,
                instrument_id=instrument,
                day_id=day,
                features=tuple(float(value) for value in features if value is not None),
                target=float(target),
                spread_cost_ppm=cost,
                snapshot_hash=snapshot_hash,
            )
            existing = by_identity.get(identity)
            if existing is not None:
                if existing.features != row.features or existing.target != row.target:
                    raise EvaluationError(
                        f"conflicting duplicated row for {identity}; "
                        "overlapping windows must collapse identically"
                    )
                duplicate_rows += 1
                continue
            by_identity[identity] = row

    rows = sorted(
        by_identity.values(),
        key=lambda value: (value.generation_id, value.day_id, value.instrument_id),
    )
    if not rows:
        raise EvaluationError("no complete labeled rows remain after validation")
    return rows, incomplete_rows, duplicate_rows


def _solve_linear(matrix: List[List[float]], vector: List[float]) -> List[float]:
    size = len(vector)
    augmented = [matrix[row][:] + [vector[row]] for row in range(size)]
    for column in range(size):
        pivot_row = max(range(column, size), key=lambda row: abs(augmented[row][column]))
        pivot = augmented[pivot_row][column]
        if abs(pivot) <= PIVOT_EPSILON:
            raise EvaluationError("ridge normal matrix is singular")
        if pivot_row != column:
            augmented[column], augmented[pivot_row] = augmented[pivot_row], augmented[column]
        pivot = augmented[column][column]
        for index in range(column, size + 1):
            augmented[column][index] /= pivot
        for row in range(size):
            if row == column:
                continue
            factor = augmented[row][column]
            if factor == 0.0:
                continue
            for index in range(column, size + 1):
                augmented[row][index] -= factor * augmented[column][index]
    return [augmented[row][size] for row in range(size)]


def fit_ridge(
    training_rows: Sequence[Row],
    feature_names: Sequence[str],
    ridge_lambda: float,
) -> RidgeModel:
    if not training_rows:
        raise EvaluationError("ridge fit requires non-empty training rows")
    if not math.isfinite(ridge_lambda) or ridge_lambda < 0.0:
        raise EvaluationError("ridgeLambda must be finite and non-negative")
    count = len(training_rows)
    dimension = len(feature_names)
    if dimension <= 0:
        raise EvaluationError("ridge fit requires at least one feature")
    means: List[float] = []
    scales: List[float] = []
    for column in range(dimension):
        mean = sum(row.features[column] for row in training_rows) / count
        if count > 1:
            variance = (
                sum((row.features[column] - mean) ** 2 for row in training_rows)
                / (count - 1)
            )
            std = math.sqrt(max(0.0, variance))
        else:
            std = 0.0
        means.append(mean)
        scales.append(std if std > MIN_STD and math.isfinite(std) else 1.0)
    target_mean = sum(row.target for row in training_rows) / count
    centered = [
        [
            (row.features[column] - means[column]) / scales[column]
            for column in range(dimension)
        ]
        for row in training_rows
    ]
    gram = [[0.0 for _ in range(dimension)] for _ in range(dimension)]
    rhs = [0.0 for _ in range(dimension)]
    for row_index, row in enumerate(training_rows):
        residual_target = row.target - target_mean
        values = centered[row_index]
        for left in range(dimension):
            rhs[left] += values[left] * residual_target
            for right in range(dimension):
                gram[left][right] += values[left] * values[right]
    for index in range(dimension):
        gram[index][index] += ridge_lambda
    coefficients = _solve_linear(gram, rhs)
    return RidgeModel(
        feature_names=tuple(feature_names),
        means=tuple(means),
        scales=tuple(scales),
        coefficients=tuple(coefficients),
        intercept=target_mean,
    )


def _metrics(actual: Sequence[float], predicted: Sequence[float]) -> Dict[str, Any]:
    if not actual or len(actual) != len(predicted):
        raise EvaluationError("metrics require equal non-empty actual/predicted arrays")
    count = len(actual)
    errors = [prediction - truth for truth, prediction in zip(actual, predicted)]
    mae = sum(abs(error) for error in errors) / count
    rmse = math.sqrt(sum(error * error for error in errors) / count)
    actual_mean = sum(actual) / count
    predicted_mean = sum(predicted) / count
    covariance = sum(
        (truth - actual_mean) * (prediction - predicted_mean)
        for truth, prediction in zip(actual, predicted)
    )
    actual_var = sum((truth - actual_mean) ** 2 for truth in actual)
    predicted_var = sum((prediction - predicted_mean) ** 2 for prediction in predicted)
    correlation = (
        covariance / math.sqrt(actual_var * predicted_var)
        if actual_var > MIN_STD and predicted_var > MIN_STD
        else None
    )
    nonzero = [
        (truth, prediction)
        for truth, prediction in zip(actual, predicted)
        if truth != 0.0
    ]
    directional_accuracy: float | None = None
    if nonzero:
        directional_accuracy = sum(
            1
            for truth, prediction in nonzero
            if (truth > 0.0 and prediction > 0.0)
            or (truth < 0.0 and prediction < 0.0)
        ) / len(nonzero)
    positive = [(truth, prediction) for truth, prediction in zip(actual, predicted) if truth > 0.0]
    negative = [(truth, prediction) for truth, prediction in zip(actual, predicted) if truth < 0.0]
    balanced: float | None = None
    if positive and negative:
        sensitivity = sum(1 for _truth, prediction in positive if prediction > 0.0) / len(positive)
        specificity = sum(1 for _truth, prediction in negative if prediction < 0.0) / len(negative)
        balanced = (sensitivity + specificity) / 2.0
    return {
        "count": count,
        "positiveCount": len(positive),
        "negativeCount": len(negative),
        "zeroCount": count - len(positive) - len(negative),
        "maePpm": _round_float(mae),
        "rmsePpm": _round_float(rmse),
        "correlation": _round_float(correlation) if correlation is not None else None,
        "directionalAccuracy": _round_float(directional_accuracy)
        if directional_accuracy is not None
        else None,
        "balancedDirectionalAccuracy": _round_float(balanced)
        if balanced is not None
        else None,
    }


def _model_digest(model: RidgeModel) -> str:
    return _sha256_json(
        {
            "featureNames": list(model.feature_names),
            "means": _round_list(model.means),
            "scales": _round_list(model.scales),
            "coefficients": _round_list(model.coefficients),
            "intercept": _round_float(model.intercept),
        }
    )


def _cost_adjusted_metrics(
    actual: Sequence[float],
    predicted: Sequence[float],
    costs: Sequence[float | None],
) -> Dict[str, Any] | None:
    covered = [
        (truth, prediction, cost)
        for truth, prediction, cost in zip(actual, predicted, costs)
        if cost is not None
    ]
    if not covered:
        return None
    gross: List[float] = []
    net: List[float] = []
    for truth, prediction, cost in covered:
        position = 1.0 if prediction > 0.0 else -1.0 if prediction < 0.0 else 0.0
        gross.append(position * truth)
        net.append(position * truth - abs(position) * cost)
    return {
        "modelVersion": "observed-spread-upper-bound-v1",
        "costCoverage": _round_float(len(covered) / len(actual)),
        "complete": False,
        "limitations": [
            "dataset_has_no_per_trade_fee_columns",
            "impact_is_not_a_per_trade_execution_cost",
        ],
        "selectedGrossMeanPpm": _round_float(sum(gross) / len(gross)),
        "selectedNetMeanPpm": _round_float(sum(net) / len(net)),
        "netPositiveRate": _round_float(sum(1 for value in net if value > 0.0) / len(net)),
    }


def _fold_rows(
    rows_by_generation: Mapping[str, Sequence[Row]], spec: walk_forward.FoldSpec
) -> Tuple[List[Row], List[Row], List[Row]]:
    train: List[Row] = []
    validation: List[Row] = []
    test: List[Row] = []
    for row in rows_by_generation[spec.generation_id]:
        if spec.train_start <= row.day_id <= spec.train_end:
            train.append(row)
        elif spec.validation_start <= row.day_id <= spec.validation_end:
            validation.append(row)
        elif spec.test_start <= row.day_id <= spec.test_end:
            test.append(row)
    return train, validation, test


def evaluate_csv(
    csv_path: Path,
    output_dir: Path,
    *,
    horizon_days: int,
    domain_id: str,
    ridge_lambda: float = 1000.0,
    initial_train_days: int = 60,
    validation_days: int = 15,
    test_days: int = 15,
    step_days: int | None = None,
    purge_days: int | None = None,
    embargo_days: int = 1,
    max_train_days: int | None = None,
    manifest_path: Path | None = None,
    require_manifest: bool = False,
) -> Dict[str, Any]:
    if horizon_days <= 0 or horizon_days > 365:
        raise EvaluationError("horizonDays must be within 1..365")
    if not math.isfinite(ridge_lambda) or ridge_lambda < 0.0:
        raise EvaluationError("ridgeLambda must be finite and non-negative")
    manifest = validate_manifest(csv_path, manifest_path, require_manifest)
    try:
        with csv_path.open("r", encoding="utf-8", newline="") as handle:
            columns = list(csv.DictReader(handle).fieldnames or [])
    except OSError as failure:
        raise EvaluationError(f"cannot read CSV header {csv_path}: {failure}") from failure
    feature_columns = select_feature_columns(domain_id, columns)
    rows, incomplete_rows, duplicate_rows = load_rows(csv_path, horizon_days, feature_columns)
    rows_by_generation: Dict[str, List[Row]] = {}
    for row in rows:
        rows_by_generation.setdefault(row.generation_id, []).append(row)
    day_map = {
        generation: [row.day_id for row in rows_by_generation[generation]]
        for generation in sorted(rows_by_generation)
    }
    for generation, days in list(day_map.items()):
        unique_days = sorted(set(days))
        day_map[generation] = unique_days
    try:
        specs = walk_forward.walk_forward_folds(
            day_map,
            horizon_days=horizon_days,
            initial_train_days=initial_train_days,
            validation_days=validation_days,
            test_days=test_days,
            step_days=step_days,
            purge_days=purge_days,
            embargo_days=embargo_days,
            max_train_days=max_train_days,
        )
    except walk_forward.TrainingSplitError as failure:
        raise EvaluationError(str(failure)) from failure

    grouped: Dict[int, List[walk_forward.FoldSpec]] = {}
    for spec in specs:
        grouped.setdefault(spec.fold_index, []).append(spec)

    fold_payloads: List[Dict[str, Any]] = []
    summary_rows: List[Dict[str, Any]] = []
    pooled_test_actual: List[float] = []
    pooled_test_predicted: List[float] = []
    pooled_test_mean_baseline: List[float] = []
    pooled_test_costs: List[float | None] = []
    pooled_validation_actual: List[float] = []
    pooled_validation_predicted: List[float] = []
    total_counts = {"train": 0, "validation": 0, "test": 0}

    for fold_index in sorted(grouped):
        fold_specs = sorted(grouped[fold_index], key=lambda value: value.generation_id)
        train_rows: List[Row] = []
        validation_rows: List[Row] = []
        test_rows: List[Row] = []
        for spec in fold_specs:
            split_train, split_validation, split_test = _fold_rows(rows_by_generation, spec)
            train_rows.extend(split_train)
            validation_rows.extend(split_validation)
            test_rows.extend(split_test)
        if not train_rows or not validation_rows or not test_rows:
            raise EvaluationError(f"fold {fold_index} has an empty train/validation/test set")
        train_rows.sort(key=lambda value: (value.generation_id, value.day_id, value.instrument_id))
        validation_rows.sort(
            key=lambda value: (value.generation_id, value.day_id, value.instrument_id)
        )
        test_rows.sort(key=lambda value: (value.generation_id, value.day_id, value.instrument_id))

        model = fit_ridge(train_rows, feature_columns, ridge_lambda)
        validation_pred = [model.predict(row.features) for row in validation_rows]
        test_pred = [model.predict(row.features) for row in test_rows]
        validation_actual = [row.target for row in validation_rows]
        test_actual = [row.target for row in test_rows]
        test_mean_baseline = [model.intercept for _ in test_rows]
        test_costs = [row.spread_cost_ppm for row in test_rows]
        fitted_digest = _model_digest(model)
        boundary_hash = _sha256_json(
            {
                "specs": [spec.as_dict() for spec in fold_specs],
                "horizonDays": horizon_days,
                "purgeDays": specs[0].purge_days,
                "embargoDays": specs[0].embargo_days,
            }
        )
        fold_payload = {
            "foldIndex": fold_index,
            "horizonDays": horizon_days,
            "purgeDays": specs[0].purge_days,
            "embargoDays": specs[0].embargo_days,
            "generationBoundaries": [spec.as_dict() for spec in fold_specs],
            "boundarySha256": boundary_hash,
            "rowCounts": {
                "train": len(train_rows),
                "validation": len(validation_rows),
                "test": len(test_rows),
            },
            "featureCount": len(feature_columns),
            "trainFitSha256": fitted_digest,
            "validation": _metrics(validation_actual, validation_pred),
            "test": _metrics(test_actual, test_pred),
            "trainMeanBaseline": _metrics(test_actual, test_mean_baseline),
            "zeroBaseline": _metrics(test_actual, [0.0] * len(test_rows)),
            "costAdjustedDiagnostic": _cost_adjusted_metrics(
                test_actual, test_pred, test_costs
            ),
        }
        fold_payload["foldSha256"] = _sha256_json(fold_payload)
        fold_payloads.append(fold_payload)
        total_counts["train"] += len(train_rows)
        total_counts["validation"] += len(validation_rows)
        total_counts["test"] += len(test_rows)
        pooled_test_actual.extend(test_actual)
        pooled_test_predicted.extend(test_pred)
        pooled_test_mean_baseline.extend(test_mean_baseline)
        pooled_test_costs.extend(test_costs)
        pooled_validation_actual.extend(validation_actual)
        pooled_validation_predicted.extend(validation_pred)
        summary_rows.append(
            {
                "foldIndex": fold_index,
                "trainRows": len(train_rows),
                "validationRows": len(validation_rows),
                "testRows": len(test_rows),
                "trainFitSha256": fitted_digest,
                "testMaePpm": fold_payload["test"]["maePpm"],
                "testRmsePpm": fold_payload["test"]["rmsePpm"],
                "testBalancedDirectionalAccuracy": fold_payload["test"][
                    "balancedDirectionalAccuracy"
                ],
                "boundarySha256": boundary_hash,
            }
        )

    domain = training_contract.domain_by_id(domain_id)
    result = {
        "toolVersion": TOOL_VERSION,
        "status": "OFFLINE_DIAGNOSTIC_ONLY",
        "productionEligible": False,
        "productionBlockers": [
            "underlying_parameter_domains_not_frozen",
            "formal_cost_model_not_complete",
            "real_campaign_dataset_not_verified",
        ],
        "inputCsv": csv_path.name,
        "inputCsvSha256": _sha256_file(csv_path),
        "manifestVerified": manifest is not None,
        "manifestSchemaVersion": manifest.get("manifestSchemaVersion", 1)
        if manifest is not None
        else None,
        "trainingContractSha256": training_contract.contract_sha256(),
        "domain": domain.as_dict(),
        "featureColumns": list(feature_columns),
        "ridgeLambda": _round_float(ridge_lambda),
        "config": {
            "horizonDays": horizon_days,
            "initialTrainDays": initial_train_days,
            "validationDays": validation_days,
            "testDays": test_days,
            "stepDays": test_days if step_days is None else step_days,
            "purgeDays": specs[0].purge_days,
            "embargoDays": specs[0].embargo_days,
            "maxTrainDays": max_train_days,
        },
        "inputAudit": {
            "completeRows": len(rows),
            "incompleteRowsSkipped": incomplete_rows,
            "identicalDuplicateRowsCollapsed": duplicate_rows,
        },
        "foldCount": len(fold_payloads),
        "totalRowCounts": total_counts,
        "folds": fold_payloads,
        "aggregate": {
            "validation": _metrics(
                pooled_validation_actual, pooled_validation_predicted
            ),
            "test": _metrics(pooled_test_actual, pooled_test_predicted),
            "trainMeanBaseline": _metrics(
                pooled_test_actual, pooled_test_mean_baseline
            ),
            "zeroBaseline": _metrics(pooled_test_actual, [0.0] * len(pooled_test_actual)),
            "costAdjustedDiagnostic": _cost_adjusted_metrics(
                pooled_test_actual, pooled_test_predicted, pooled_test_costs
            ),
        },
    }
    result["evaluationSha256"] = _sha256_json(result)

    output_dir.mkdir(parents=True, exist_ok=True)
    _write_json(output_dir / "evaluation.json", result)
    summary_path = output_dir / "fold-summary.csv"
    fieldnames = [
        "foldIndex",
        "trainRows",
        "validationRows",
        "testRows",
        "trainFitSha256",
        "testMaePpm",
        "testRmsePpm",
        "testBalancedDirectionalAccuracy",
        "boundarySha256",
    ]
    with summary_path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=fieldnames, lineterminator="\n")
        writer.writeheader()
        for summary in summary_rows:
            writer.writerow(
                {
                    key: ""
                    if summary.get(key) is None
                    else summary.get(key)
                    for key in fieldnames
                }
            )
    return result


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--csv", required=True, type=Path)
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--horizon-days", required=True, type=int)
    parser.add_argument(
        "--domain",
        default="director_forecast",
        choices=[domain.domain_id for domain in training_contract.PARAMETER_DOMAINS],
    )
    parser.add_argument("--ridge-lambda", type=float, default=1000.0)
    parser.add_argument("--initial-train-days", type=int, default=60)
    parser.add_argument("--validation-days", type=int, default=15)
    parser.add_argument("--test-days", type=int, default=15)
    parser.add_argument("--step-days", type=int, default=None)
    parser.add_argument("--purge-days", type=int, default=None)
    parser.add_argument("--embargo-days", type=int, default=1)
    parser.add_argument("--max-train-days", type=int, default=None)
    parser.add_argument("--manifest", type=Path, default=None)
    parser.add_argument("--require-manifest", action="store_true")
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parse_args(sys.argv[1:] if argv is None else argv)
    try:
        result = evaluate_csv(
            args.csv,
            args.output_dir,
            horizon_days=args.horizon_days,
            domain_id=args.domain,
            ridge_lambda=args.ridge_lambda,
            initial_train_days=args.initial_train_days,
            validation_days=args.validation_days,
            test_days=args.test_days,
            step_days=args.step_days,
            purge_days=args.purge_days,
            embargo_days=args.embargo_days,
            max_train_days=args.max_train_days,
            manifest_path=args.manifest,
            require_manifest=args.require_manifest,
        )
    except (EvaluationError, OSError, json.JSONDecodeError) as failure:
        print(f"offline walk-forward evaluation failed: {failure}", file=sys.stderr)
        return 2
    print(
        "OFFLINE_WALK_FORWARD_EVALUATION=PASS "
        f"folds={result['foldCount']} domain={args.domain} "
        f"purge={result['config']['purgeDays']} embargo={result['config']['embargoDays']} "
        f"output={args.output_dir / 'evaluation.json'}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
