"""公司停产观察数据集导出器的定向测试。"""

from __future__ import annotations

import csv
import json
import tempfile
import unittest
from pathlib import Path

import export_company_disruption_dataset as exporter


def record(
    company_id: str,
    *,
    income: int = 1_000_000,
    remaining: int | None = 12,
    elapsed: int | None = 3,
    permanent: int | None = 400,
    restart: int | None = 500,
    clean_mark: int | None = 10_000,
) -> dict:
    return {
        "companyId": company_id,
        "instrumentId": f"eq.{company_id}",
        "generationId": "0000000001",
        "dayId": 31,
        "tick": 0,
        "monthlyOperatingIncomeRaw": income,
        "remainingDisruptionDays": remaining,
        "elapsedObservationDays": elapsed,
        "permanentDamageCostRaw": permanent,
        "restartCostRaw": restart,
        "cleanMarkRaw": clean_mark,
        "companyStateHash": "a" * 64,
        "shutdownBaselineStateHash": "b" * 64,
        "lastValidObservationDay": 31,
    }


def document(records: list[dict]) -> dict:
    return {
        "schemaVersion": 1,
        "dataset": exporter.DATASET_ID,
        "recordedAt": "2026-12-25T00:00:00.000Z",
        "generationId": "0000000001",
        "dayId": 31,
        "tick": 0,
        "records": records,
    }


class ExportCompanyDisruptionDatasetTest(unittest.TestCase):
    def test_exports_required_columns_and_preserves_missing_values(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "observations-0000000001-31-0.json"
            source.write_text(
                json.dumps(
                    document(
                        [
                            record("company-a"),
                            record("company-b", remaining=None, permanent=None, restart=None),
                        ]
                    )
                ),
                encoding="utf-8",
            )
            output = root / "company-disruption.csv"
            manifest = exporter.export_dataset(root, output)
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual([row["companyId"] for row in rows], ["company-a", "company-b"])
            self.assertEqual(rows[0]["monthlyOperatingIncomeRaw"], "1000000")
            self.assertEqual(rows[0]["remainingDisruptionDays"], "12")
            self.assertEqual(rows[1]["remainingDisruptionDays"], "")
            self.assertEqual(rows[1]["permanentDamageCostRaw"], "")
            self.assertEqual(rows[1]["cleanMarkRaw"], "10000")
            self.assertTrue(set(exporter.REQUIRED_COLUMNS).issubset(rows[0].keys()))
            self.assertEqual(manifest["rowCount"], 2)
            self.assertEqual(manifest["completeRowCount"], 1)
            self.assertEqual(manifest["incompleteRowCount"], 1)
            self.assertEqual(manifest["outputSha256"], exporter._hash_file(output))

    def test_market_only_dataset_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "observations-market.json").write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "dataset": "market-dataset-v1",
                        "generationId": "0000000001",
                        "dayId": 31,
                        "tick": 0,
                        "records": [],
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaisesRegex(exporter.DatasetError, "unexpected dataset id"):
                exporter.load_rows(root)

    def test_missing_required_column_and_conflicting_duplicate_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            missing = record("company-a")
            missing.pop("cleanMarkRaw")
            (root / "observations-missing.json").write_text(
                json.dumps(document([missing])), encoding="utf-8"
            )
            with self.assertRaisesRegex(exporter.DatasetError, "missing required column"):
                exporter.load_rows(root)

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            first = record("company-a")
            second = record("company-a", income=2_000_000)
            (root / "observations-conflict.json").write_text(
                json.dumps(document([first, second])), encoding="utf-8"
            )
            with self.assertRaisesRegex(exporter.DatasetError, "conflicting duplicate record"):
                exporter.load_rows(root)

    def test_negative_values_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "observations-negative.json").write_text(
                json.dumps(document([record("company-a", permanent=-1)])), encoding="utf-8"
            )
            with self.assertRaisesRegex(exporter.DatasetError, "must be non-negative"):
                exporter.load_rows(root)

    def test_raw_json_precedes_legacy_data_sidecar(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            raw_name = "observations-0000000001-31-0.json"
            (root / raw_name).write_text(
                json.dumps(document([record("company-a", income=1_000_000)])),
                encoding="utf-8",
            )
            (root / (raw_name + ".data")).write_text(
                json.dumps(document([record("company-a", income=2_000_000)])),
                encoding="utf-8",
            )

            rows, sources = exporter.load_rows(root)

            self.assertEqual(1, len(rows))
            self.assertEqual(1_000_000, rows[0]["monthlyOperatingIncomeRaw"])
            self.assertEqual([raw_name], [source["file"] for source in sources])


if __name__ == "__main__":
    unittest.main()
