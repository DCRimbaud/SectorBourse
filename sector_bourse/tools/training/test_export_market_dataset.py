"""Unit tests for market-dataset-v1 training export."""

from __future__ import annotations

import csv
import json
import tempfile
import unittest
from pathlib import Path

import export_market_dataset as exporter


def _record(generation: str, instrument: str, day: int, tick: int, mark: int, digest: str) -> dict:
    participant = {
        "seed": 42,
        "retailAttentionPpm": 100000,
        "retailSentimentPpm": 20000,
        "institutionValuationGapPpm": -10000,
        "institutionTargetExposurePpm": 510000,
        "institutionRebalanceRatePpm": 300000,
        "factionBudgetUnits": 1000,
        "factionStrategicTargetPpm": 520000,
        "factionStrategicPressureBps": 1000,
        "externalSavingsRatePpm": 0,
        "externalWithdrawalRatePpm": 0,
        "retailActivityDeltaPpm": 1000,
        "institutionActivityDeltaPpm": 2000,
        "factionActivityDeltaPpm": 3000,
        "retailParticipationPpm": 100000,
        "institutionParticipationPpm": 200000,
        "factionParticipationPpm": 300000,
        "externalFlowPressureBps": 5000,
        "attentionPpm": 400000,
        "liquidityStressPpm": 100000,
        "borrowSupplyHintUnits": 500,
        "sourceSignals": [
            {
                "effectivePressureDeltaBps": -2000,
                "attentionDeltaPpm": 10000,
                "liquidityReductionPpm": 5000,
            }
        ],
    }
    return {
        "generationId": generation,
        "instrumentId": instrument,
        "dayId": day,
        "tick": tick,
        "snapshotHash": digest * 64,
        "instrumentStatus": "ACTIVE",
        "availability": "OPEN",
        "cleanMarkRaw": mark,
        "bidRaw": mark - 10,
        "askRaw": mark + 10,
        "spreadBps": 20,
        "effectiveSpreadBps": 30,
        "lotSizeUnits": 1,
        "baseVolumeAtOpenUnits": 1000,
        "tickBudgetUnits": 1000,
        "dailyPlayerBudgetUnits": 1000,
        "dailyPlayerConsumedUnits": 0,
        "permanentImpactBps": 0,
        "inventoryPressureBps": 0,
        "inventoryPressureCapBps": 40000,
        "previousCleanMarkRaw": mark,
        "participant": participant,
    }


def _write_dataset(directory: Path, records: list[dict], suffix: str = ".json") -> None:
    by_day: dict[int, list[dict]] = {}
    for record in records:
        by_day.setdefault(record["dayId"], []).append(record)
    for day, day_records in sorted(by_day.items()):
        document = {
            "schemaVersion": 1,
            "dataset": "market-dataset-v1",
            "generationId": "generation-a",
            "dayId": day,
            "tick": 0,
            "records": day_records,
        }
        path = directory / f"observations-generation-a-{day}-0{suffix}"
        path.write_text(json.dumps(document), encoding="utf-8")


class ExportMarketDatasetTest(unittest.TestCase):
    def test_reads_starsector_data_suffix(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1200000, "b"),
                ],
                suffix=".json.data",
            )
            manifest = exporter.export_dataset(root, root / "training.csv", (1,))

            self.assertEqual(2, manifest["rowCount"])

    def test_exports_labels_and_signal_features(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1200000, "b"),
                    _record("generation-a", "equity:a", 12, 0, 900000, "c"),
                ],
            )
            output = root / "training.csv"
            manifest = exporter.export_dataset(root, output, (1, 2))

            self.assertEqual(3, manifest["rowCount"])
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual("200000", rows[0]["future_return_ppm_1"])
            self.assertEqual("-100000", rows[0]["future_return_ppm_2"])
            self.assertEqual("250000", rows[0]["max_drawdown_ppm_2"])
            self.assertEqual("-2000", rows[0]["signalEffectivePressureSum"])
            self.assertTrue((root / "training.csv.manifest.json").exists())

    def test_gap_stops_far_labels(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1010000, "b"),
                    _record("generation-a", "equity:a", 13, 0, 1050000, "c"),
                ],
            )
            output = root / "training.csv"
            exporter.export_dataset(root, output, (1, 2, 3))
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual("10000", rows[0]["future_return_ppm_1"])
            self.assertEqual("", rows[0]["future_return_ppm_2"])
            self.assertEqual("", rows[1]["future_return_ppm_1"])

    def test_duplicate_tick_requires_identical_snapshot(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 10, 0, 1000000, "b"),
                ],
            )
            with self.assertRaises(exporter.DatasetError):
                exporter.export_dataset(root, root / "training.csv", (1,))

    def test_window_does_not_use_future_rows_outside_the_window(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1010000, "b"),
                    _record("generation-a", "equity:a", 12, 0, 1020000, "c"),
                    _record("generation-a", "equity:a", 13, 0, 1200000, "d"),
                ],
            )
            output = root / "training.csv"
            exporter.export_dataset(
                root,
                output,
                (1, 3),
                window_days=3,
                window_stride_days=3,
            )
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual("10000", rows[0]["future_return_ppm_1"])
            self.assertEqual("", rows[0]["future_return_ppm_3"])
            self.assertEqual("0", rows[0]["windowIndex"])
            self.assertEqual("12", rows[0]["windowEndDay"])

    def test_365_day_horizon_requires_366_daily_points(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            short_root = root / "short"
            short_root.mkdir()
            _write_dataset(
                short_root,
                [
                    _record(
                        "generation-a",
                        "equity:a",
                        day,
                        0,
                        1_000_000 + day * 1_000,
                        "a",
                    )
                    for day in range(365)
                ],
            )
            short_output = root / "short.csv"
            exporter.export_dataset(
                short_root,
                short_output,
                (365,),
                window_days=365,
                window_stride_days=365,
            )
            with short_output.open("r", encoding="utf-8", newline="") as handle:
                short_rows = list(csv.DictReader(handle))
            self.assertEqual("", short_rows[0]["future_return_ppm_365"])
            self.assertEqual("", short_rows[0]["target_day_365"])

            full_root = root / "full"
            full_root.mkdir()
            _write_dataset(
                full_root,
                [
                    _record(
                        "generation-a",
                        "equity:a",
                        day,
                        0,
                        1_000_000 + day * 1_000,
                        "b",
                    )
                    for day in range(366)
                ],
            )
            full_output = root / "full.csv"
            manifest = exporter.export_dataset(full_root, full_output, (365,))
            with full_output.open("r", encoding="utf-8", newline="") as handle:
                full_rows = list(csv.DictReader(handle))
            self.assertEqual(366, manifest["windowDays"])
            self.assertEqual("365000", full_rows[0]["future_return_ppm_365"])
            self.assertEqual("365", full_rows[0]["target_day_365"])
            self.assertEqual("", full_rows[-1]["future_return_ppm_365"])

    def test_rejects_window_larger_than_366_daily_points(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with self.assertRaisesRegex(exporter.DatasetError, r"1\.\.366"):
                exporter.export_dataset(
                    root,
                    root / "training.csv",
                    (1,),
                    window_days=367,
                )

    def test_cli_window_defaults_materialize_full_label_range(self) -> None:
        args = exporter._parse_args(
            [
                "--input",
                "observations",
                "--output",
                "training.csv",
            ]
        )
        self.assertEqual(366, args.window_days)
        self.assertEqual(365, args.window_stride_days)

    def test_manifest_v2_publishes_schema_and_independent_parameter_domains(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1010000, "b"),
                ],
            )
            output = root / "training.csv"
            manifest = exporter.export_dataset(root, output, (1,))
            manifest_path = root / "training.csv.manifest.json"
            self.assertTrue(manifest_path.exists())
            self.assertFalse((root / "training.csv.manifest.json.tmp").exists())
            self.assertEqual(2, manifest["manifestSchemaVersion"])
            self.assertEqual(2, manifest["schema"]["manifestSchemaVersion"])
            self.assertEqual(366, manifest["schema"]["windowPolicy"]["maxWindowDays"])
            self.assertEqual(
                [1], manifest["schema"]["labelPolicy"]["horizons"]
            )
            trainable = [
                domain
                for domain in manifest["parameterDomains"]
                if domain["trainable"]
            ]
            self.assertGreaterEqual(len(trainable), 5)
            self.assertEqual(
                len(manifest["parameterDomains"]),
                len({domain["domainId"] for domain in manifest["parameterDomains"]}),
            )
            self.assertRegex(manifest["trainingContractSha256"], r"^[0-9a-f]{64}$")
            self.assertRegex(manifest["manifestPayloadSha256"], r"^[0-9a-f]{64}$")
            reloaded = json.loads(manifest_path.read_text(encoding="utf-8"))
            self.assertEqual(manifest, reloaded)


if __name__ == "__main__":
    unittest.main()
