"""Unit tests for leak-free offline training evaluation and contracts."""

from __future__ import annotations

import csv
import hashlib
import json
import math
import tempfile
import unittest
from pathlib import Path
from typing import Dict, List, Sequence

import evaluate_walk_forward as evaluator
import training_contract
import training_walk_forward as walk_forward


FEATURE_COLUMNS = (
    "signalCount",
    "signalEffectivePressureSum",
    "signalPositiveCount",
    "signalNegativeCount",
    "signalAttentionSum",
    "signalLiquiditySum",
    "attentionPpm",
    "liquidityStressPpm",
)


def _sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _write_signal_csv(
    path: Path,
    *,
    days: int = 80,
    generations: Sequence[str] = ("generation-a",),
    horizon: int = 5,
    mutate_test_feature: bool = False,
) -> None:
    columns = [
        "generationId",
        "instrumentId",
        "dayId",
        "snapshotHash",
        *FEATURE_COLUMNS,
        "spreadBps",
        "effectiveSpreadBps",
        f"future_return_ppm_{horizon}",
    ]
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=columns, lineterminator="\n")
        writer.writeheader()
        for generation in generations:
            for day in range(days):
                pressure = float(((day % 11) - 5) * 1200)
                attention = 200000.0 + 15000.0 * math.cos(day / 4.0)
                stress = 50000.0 + 4000.0 * math.sin(day / 6.0)
                test_shift = 500000.0 if mutate_test_feature and day >= 34 else 0.0
                target = 0.35 * pressure + 0.04 * (attention - 200000.0) - 0.25 * stress
                target += 5000.0 * math.sin((day + len(generation)) / 5.0)
                row = {
                    "generationId": generation,
                    "instrumentId": "stock-001",
                    "dayId": str(day),
                    "snapshotHash": f"snapshot-{generation}-{day}",
                    "signalCount": "2",
                    "signalEffectivePressureSum": str(int(pressure + test_shift)),
                    "signalPositiveCount": "1" if pressure >= 0 else "0",
                    "signalNegativeCount": "0" if pressure >= 0 else "1",
                    "signalAttentionSum": str(int(attention)),
                    "signalLiquiditySum": str(int(stress)),
                    "attentionPpm": str(int(attention + test_shift)),
                    "liquidityStressPpm": str(int(stress)),
                    "spreadBps": "12",
                    "effectiveSpreadBps": "18",
                    f"future_return_ppm_{horizon}": f"{target:.6f}",
                }
                writer.writerow(row)


class TrainingContractTest(unittest.TestCase):
    def test_has_at_least_five_independent_trainable_domains_and_policy(self) -> None:
        trainable = [
            domain
            for domain in training_contract.PARAMETER_DOMAINS
            if domain.trainable
        ]
        self.assertGreaterEqual(len(trainable), 5)
        ids = [domain.domain_id for domain in training_contract.PARAMETER_DOMAINS]
        self.assertEqual(len(ids), len(set(ids)))
        policy = training_contract.domain_by_id("director_policy")
        self.assertFalse(policy.trainable)
        self.assertRegex(training_contract.contract_sha256(), r"^[0-9a-f]{64}$")


class WalkForwardSplitTest(unittest.TestCase):
    def test_purge_and_embargo_apply_to_both_boundaries(self) -> None:
        folds = walk_forward.walk_forward_folds(
            {"generation-a": list(range(60))},
            horizon_days=5,
            initial_train_days=10,
            validation_days=5,
            test_days=5,
            step_days=5,
            purge_days=5,
            embargo_days=2,
        )
        first = folds[0]
        self.assertEqual((0, 9), (first.train_start, first.train_end))
        self.assertEqual((17, 21), (first.validation_start, first.validation_end))
        self.assertEqual((29, 33), (first.test_start, first.test_end))
        self.assertEqual(7, first.validation_start - first.train_end - 1)
        self.assertEqual(7, first.test_start - first.validation_end - 1)
        walk_forward.validate_fold_isolation(first)
        second = next(fold for fold in folds if fold.fold_index == 1)
        self.assertEqual(14, second.train_end)
        self.assertEqual(22, second.validation_start)
        self.assertEqual(34, second.test_start)

    def test_max_train_days_keeps_recent_rolling_window(self) -> None:
        folds = walk_forward.walk_forward_folds(
            {"generation-a": list(range(120))},
            horizon_days=5,
            initial_train_days=20,
            validation_days=5,
            test_days=5,
            step_days=5,
            purge_days=5,
            embargo_days=2,
            max_train_days=30,
        )
        train_lengths = [
            fold.train_end - fold.train_start + 1 for fold in folds
        ]
        self.assertTrue(all(length <= 30 for length in train_lengths))
        self.assertEqual(30, max(train_lengths))
        self.assertTrue(all(fold.max_train_days == 30 for fold in folds))
        for fold in folds:
            walk_forward.validate_fold_isolation(fold)

    def test_rejects_purge_shorter_than_horizon(self) -> None:
        with self.assertRaisesRegex(
            walk_forward.TrainingSplitError, "at least horizonDays"
        ):
            walk_forward.walk_forward_folds(
                {"generation-a": list(range(100))},
                horizon_days=5,
                initial_train_days=20,
                validation_days=10,
                test_days=10,
                purge_days=4,
            )

    def test_rejects_max_train_days_shorter_than_initial_window(self) -> None:
        with self.assertRaisesRegex(
            walk_forward.TrainingSplitError,
            "maxTrainDays must be at least initialTrainDays",
        ):
            walk_forward.walk_forward_folds(
                {"generation-a": list(range(120))},
                horizon_days=5,
                initial_train_days=20,
                validation_days=5,
                test_days=5,
                max_train_days=19,
            )

    def test_accepts_observed_day_gaps_and_rejects_insufficient_history(self) -> None:
        # 记录缺口不能被补成虚构交易日；折应在实际观察到的日序列上切分，并继续用真实
        # dayId 检查标签隔离。这里的三段分别是 0..2、10..12、20..22。
        folds = walk_forward.walk_forward_folds(
            {"generation-a": [0, 1, 2, 10, 11, 12, 20, 21, 22]},
            horizon_days=1,
            initial_train_days=2,
            validation_days=2,
            test_days=2,
            step_days=2,
            purge_days=1,
            embargo_days=0,
        )
        self.assertGreaterEqual(len(folds), 1)
        first = folds[0]
        self.assertEqual((0, 1), (first.train_start, first.train_end))
        self.assertEqual((10, 11), (first.validation_start, first.validation_end))
        self.assertEqual((20, 21), (first.test_start, first.test_end))
        for fold in folds:
            walk_forward.validate_fold_isolation(fold)
        with self.assertRaisesRegex(
            walk_forward.TrainingSplitError, "no complete walk-forward folds fit"
        ):
            walk_forward.walk_forward_folds(
                {"generation-a": list(range(366))},
                horizon_days=365,
                initial_train_days=1,
                validation_days=1,
                test_days=1,
            )


class OfflineEvaluationTest(unittest.TestCase):
    def test_evaluator_writes_deterministic_manifest_and_cost_diagnostics(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            csv_path = root / "training.csv"
            _write_signal_csv(csv_path)
            output_dir = root / "evaluation"
            result = evaluator.evaluate_csv(
                csv_path,
                output_dir,
                horizon_days=5,
                domain_id="signal_weights",
                ridge_lambda=5.0,
                initial_train_days=15,
                validation_days=5,
                test_days=5,
                step_days=5,
                embargo_days=2,
                require_manifest=False,
            )
            self.assertGreaterEqual(result["foldCount"], 2)
            self.assertEqual("OFFLINE_DIAGNOSTIC_ONLY", result["status"])
            self.assertFalse(result["productionEligible"])
            self.assertEqual(5, result["config"]["purgeDays"])
            self.assertEqual(2, result["config"]["embargoDays"])
            self.assertIsNone(result["config"]["maxTrainDays"])
            self.assertRegex(result["evaluationSha256"], r"^[0-9a-f]{64}$")
            self.assertTrue((output_dir / "evaluation.json").exists())
            self.assertTrue((output_dir / "fold-summary.csv").exists())
            for fold in result["folds"]:
                self.assertRegex(fold["boundarySha256"], r"^[0-9a-f]{64}$")
                self.assertRegex(fold["trainFitSha256"], r"^[0-9a-f]{64}$")
                self.assertRegex(fold["foldSha256"], r"^[0-9a-f]{64}$")
            cost = result["aggregate"]["costAdjustedDiagnostic"]
            self.assertIsNotNone(cost)
            self.assertEqual(1.0, cost["costCoverage"])
            self.assertFalse(cost["complete"])
            self.assertIn("dataset_has_no_per_trade_fee_columns", cost["limitations"])

            reloaded = json.loads((output_dir / "evaluation.json").read_text(encoding="utf-8"))
            claimed = reloaded.pop("evaluationSha256")
            self.assertEqual(claimed, evaluator._sha256_json(reloaded))

    def test_fit_statistics_use_only_training_rows(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            base_csv = root / "base.csv"
            shifted_csv = root / "shifted.csv"
            _write_signal_csv(base_csv)
            _write_signal_csv(shifted_csv, mutate_test_feature=True)
            base = evaluator.evaluate_csv(
                base_csv,
                root / "base-output",
                horizon_days=5,
                domain_id="signal_weights",
                initial_train_days=15,
                validation_days=5,
                test_days=5,
                step_days=5,
                embargo_days=2,
            )
            shifted = evaluator.evaluate_csv(
                shifted_csv,
                root / "shifted-output",
                horizon_days=5,
                domain_id="signal_weights",
                initial_train_days=15,
                validation_days=5,
                test_days=5,
                step_days=5,
                embargo_days=2,
            )
            self.assertEqual(
                base["folds"][0]["trainFitSha256"],
                shifted["folds"][0]["trainFitSha256"],
            )
            self.assertNotEqual(
                base["folds"][0]["boundarySha256"],
                "",
            )
            self.assertNotEqual(
                base["aggregate"]["test"]["rmsePpm"],
                shifted["aggregate"]["test"]["rmsePpm"],
            )

    def test_manifest_hash_and_digest_are_required_when_requested(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            csv_path = root / "training.csv"
            _write_signal_csv(csv_path)
            manifest_path = root / "training.csv.manifest.json"
            manifest_path.write_text(
                json.dumps(
                    {
                        "manifestSchemaVersion": 2,
                        "outputCsv": csv_path.name,
                        "outputSha256": _sha256(csv_path),
                    }
                ),
                encoding="utf-8",
            )
            evaluator.evaluate_csv(
                csv_path,
                root / "ok",
                horizon_days=5,
                domain_id="signal_weights",
                initial_train_days=15,
                validation_days=5,
                test_days=5,
                require_manifest=True,
            )
            with csv_path.open("a", encoding="utf-8") as handle:
                handle.write("\n")
            with self.assertRaisesRegex(
                evaluator.EvaluationError, "outputSha256"
            ):
                evaluator.evaluate_csv(
                    csv_path,
                    root / "bad",
                    horizon_days=5,
                    domain_id="signal_weights",
                    initial_train_days=15,
                    validation_days=5,
                    test_days=5,
                    require_manifest=True,
                )

    def test_overlapping_duplicates_collapse_and_conflicts_fail(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            base_csv = root / "base.csv"
            _write_signal_csv(base_csv)
            rows: List[Dict[str, str]]
            with base_csv.open("r", encoding="utf-8", newline="") as handle:
                reader = csv.DictReader(handle)
                fieldnames = list(reader.fieldnames or [])
                rows = list(reader)
            duplicate = dict(rows[20])
            duplicate["windowIndex"] = "1"
            duplicate_path = root / "duplicate.csv"
            with duplicate_path.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(
                    handle,
                    fieldnames=fieldnames + ["windowIndex"],
                    lineterminator="\n",
                )
                writer.writeheader()
                for row in rows:
                    row.setdefault("windowIndex", "0")
                    writer.writerow(row)
                writer.writerow(duplicate)
            result = evaluator.evaluate_csv(
                duplicate_path,
                root / "duplicate-output",
                horizon_days=5,
                domain_id="signal_weights",
                initial_train_days=15,
                validation_days=5,
                test_days=5,
                embargo_days=2,
            )
            self.assertEqual(1, result["inputAudit"]["identicalDuplicateRowsCollapsed"])

            conflict = dict(duplicate)
            conflict["future_return_ppm_5"] = str(
                float(conflict["future_return_ppm_5"]) + 1.0
            )
            conflict_path = root / "conflict.csv"
            with conflict_path.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(
                    handle,
                    fieldnames=fieldnames + ["windowIndex"],
                    lineterminator="\n",
                )
                writer.writeheader()
                for row in rows:
                    row.setdefault("windowIndex", "0")
                    writer.writerow(row)
                writer.writerow(conflict)
            with self.assertRaisesRegex(
                evaluator.EvaluationError, "conflicting duplicated row"
            ):
                evaluator.evaluate_csv(
                    conflict_path,
                    root / "conflict-output",
                    horizon_days=5,
                    domain_id="signal_weights",
                    initial_train_days=15,
                    validation_days=5,
                    test_days=5,
                )

    def test_missing_company_domain_columns_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            csv_path = root / "training.csv"
            _write_signal_csv(csv_path)
            with self.assertRaisesRegex(
                evaluator.EvaluationError, "company_disruption_valuation requires"
            ):
                evaluator.evaluate_csv(
                    csv_path,
                    root / "output",
                    horizon_days=5,
                    domain_id="company_disruption_valuation",
                    initial_train_days=15,
                    validation_days=5,
                    test_days=5,
                )


if __name__ == "__main__":
    unittest.main()
