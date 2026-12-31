"""一键训练数据导出入口的端到端回归测试。"""

from __future__ import annotations

import io
import json
import tempfile
import unittest
import zipfile
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

import export_training_data as one_click


def _market_record(day: int, digest: str, mark: int) -> dict:
    return {
        "generationId": "0000000001",
        "instrumentId": "equity:a",
        "dayId": day,
        "tick": 0,
        "snapshotHash": digest * 64,
        "instrumentStatus": "ACTIVE",
        "availability": "TRADABLE",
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
    }


def _write_manifest(directory: Path, dataset_id: str, records: str) -> None:
    (directory / "dataset.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "dataset": dataset_id,
                "marketModelVersion": "market-wave-v2",
                "createdAt": "2026-01-01T00:00:00.000Z",
                "format": "one JSON document per committed generation/day/tick",
                "records": records,
            }
        ),
        encoding="utf-8",
    )


def _write_market_document(directory: Path, day: int, digest: str, mark: int) -> None:
    (directory / f"observations-0000000001-{day}-0.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "dataset": "market-dataset-v1",
                "marketModelVersion": "market-wave-v2",
                "recordedAt": "2026-01-01T00:00:00.000Z",
                "generationId": "0000000001",
                "dayId": day,
                "tick": 0,
                "records": [_market_record(day, digest, mark)],
            }
        ),
        encoding="utf-8",
    )


def _write_disruption_document(directory: Path) -> None:
    (directory / "observations-0000000001-10-0.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "dataset": "company-disruption-observation-v1",
                "marketModelVersion": "market-wave-v2",
                "recordedAt": "2026-01-01T00:00:00.000Z",
                "generationId": "0000000001",
                "dayId": 10,
                "tick": 0,
                "records": [
                    {
                        "companyId": "company-a",
                        "instrumentId": "eq.company-a",
                        "generationId": "0000000001",
                        "dayId": 10,
                        "tick": 0,
                        "monthlyOperatingIncomeRaw": 500000,
                        "remainingDisruptionDays": 3,
                        "elapsedObservationDays": 2,
                        "permanentDamageCostRaw": None,
                        "restartCostRaw": None,
                        "cleanMarkRaw": 10000,
                        "companyStateHash": "a" * 64,
                        "shutdownBaselineStateHash": "b" * 64,
                        "lastValidObservationDay": 10,
                    }
                ],
            }
        ),
        encoding="utf-8",
    )


def _zip_directory(source_dir: Path, zip_path: Path, root_name: str) -> None:
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for path in sorted(source_dir.rglob("*")):
            if not path.is_file():
                continue
            relative = path.relative_to(source_dir)
            archive.write(path, (Path(root_name) / relative).as_posix())


class ExportTrainingDataTest(unittest.TestCase):
    def test_exports_market_and_disruption_into_one_output_directory(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_root = root / "sector_bourse_training"
            scope = input_root / "ds-example"
            market = scope / "market-dataset-v1"
            disruption = scope / "company-disruption-observation-v1"
            market.mkdir(parents=True)
            disruption.mkdir(parents=True)
            (scope / "training-archive.json").write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "format": "sector-bourse-training-archive-v1",
                        "datasetScopeId": "ds-example",
                    }
                ),
                encoding="utf-8",
            )
            _write_manifest(
                market,
                "market-dataset-v1",
                "one market observation per instrument",
            )
            _write_manifest(
                disruption,
                "company-disruption-observation-v1",
                "one disruption observation per company",
            )
            _write_market_document(market, 10, "a", 1000000)
            _write_market_document(market, 11, "b", 1100000)
            _write_disruption_document(disruption)
            output = root / "exported"

            summary = one_click.run_export(input_root, output)

            self.assertEqual("exported", summary["datasets"]["market"]["status"])
            self.assertEqual(2, summary["datasets"]["market"]["rowCount"])
            self.assertEqual(
                "exported",
                summary["datasets"]["companyDisruption"]["status"],
            )
            self.assertTrue((output / "market-labeled.csv").is_file())
            self.assertTrue((output / "company-disruption.csv").is_file())
            self.assertTrue((output / "export-summary.json").is_file())

    def test_cli_accepts_positional_folder_and_skips_missing_optional_dataset(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_root = root / "received-training"
            market = input_root / "ds-example" / "market-dataset-v1"
            market.mkdir(parents=True)
            _write_manifest(
                market,
                "market-dataset-v1",
                "one market observation per instrument",
            )
            _write_market_document(market, 10, "a", 1000000)
            output = root / "exported"

            with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                exit_code = one_click.main(
                    [str(input_root), "--output-dir", str(output)]
                )
            summary = json.loads(
                (output / "export-summary.json").read_text(encoding="utf-8")
            )

            self.assertEqual(0, exit_code)
            self.assertEqual("exported", summary["datasets"]["market"]["status"])
            self.assertEqual(
                "skipped",
                summary["datasets"]["companyDisruption"]["status"],
            )

    def test_missing_supported_dataset_fails_clear(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with self.assertRaisesRegex(
                one_click.TrainingInputError,
                "未找到.*market-dataset-v1",
            ):
                one_click.run_export(root, root / "exported")

    def test_zips_multiple_inputs_and_nested_roots_merge_without_errors(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            market_archive = root / "market-source"
            market = market_archive / "ds-market" / "market-dataset-v1"
            market.mkdir(parents=True)
            _write_manifest(
                market,
                "market-dataset-v1",
                "one market observation per instrument",
            )
            _write_market_document(market, 10, "a", 1000000)
            market_zip = root / "received-market-training.zip"
            _zip_directory(market_archive, market_zip, "sector_bourse_training")

            disruption_archive = root / "disruption-source"
            disruption = (
                disruption_archive
                / "ds-disruption"
                / "company-disruption-observation-v1"
            )
            disruption.mkdir(parents=True)
            _write_manifest(
                disruption,
                "company-disruption-observation-v1",
                "one disruption observation per company",
            )
            _write_disruption_document(disruption)

            output = root / "exported"
            summary = one_click.run_export(
                [
                    market_zip,
                    disruption_archive,
                    disruption,
                ],
                output,
            )

            self.assertEqual("exported", summary["datasets"]["market"]["status"])
            self.assertEqual(
                "exported",
                summary["datasets"]["companyDisruption"]["status"],
            )
            self.assertEqual(3, len(summary["inputs"]))

    def test_zip_path_traversal_is_rejected_before_extracting(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            malicious = root / "training.zip"
            with zipfile.ZipFile(malicious, "w") as archive:
                archive.writestr("../escaped.txt", "must-not-write")

            with self.assertRaisesRegex(
                one_click.TrainingInputError, "ZIP 包含不安全路径"
            ):
                one_click.run_export(malicious, root / "exported")
            self.assertFalse((root / "escaped.txt").exists())

    def test_failed_rerun_preserves_previous_complete_output(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_root = root / "training"
            market = input_root / "ds-example" / "market-dataset-v1"
            market.mkdir(parents=True)
            _write_manifest(
                market,
                "market-dataset-v1",
                "one market observation per instrument",
            )
            _write_market_document(market, 10, "a", 1000000)
            output = root / "exported"
            one_click.run_export(input_root, output)
            previous_csv = (output / "market-labeled.csv").read_bytes()
            previous_summary = (output / "export-summary.json").read_bytes()

            (market / "observations-0000000001-10-0.json").write_text(
                "{broken json",
                encoding="utf-8",
            )
            with self.assertRaises((one_click.market_exporter.DatasetError, json.JSONDecodeError)):
                one_click.run_export(input_root, output)
            self.assertEqual(
                previous_csv,
                (output / "market-labeled.csv").read_bytes(),
            )
            self.assertEqual(
                previous_summary,
                (output / "export-summary.json").read_bytes(),
            )


if __name__ == "__main__":
    unittest.main()
