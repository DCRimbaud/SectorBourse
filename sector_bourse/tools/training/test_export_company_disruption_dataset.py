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
    day: int = 31,
    income: int = 1_000_000,
    remaining: int | None = 12,
    elapsed: int | None = 3,
    permanent: int | None = 400,
    restart: int | None = 500,
    clean_mark: int | None = 10_000,
    snapshot_hash: str | None = None,
    previous_hash: str | None = None,
) -> dict:
    row = {
        "companyId": company_id,
        "instrumentId": f"eq.{company_id}",
        "generationId": "0000000001",
        "dayId": day,
        "tick": 0,
        "monthlyOperatingIncomeRaw": income,
        "remainingDisruptionDays": remaining,
        "elapsedObservationDays": elapsed,
        "permanentDamageCostRaw": permanent,
        "restartCostRaw": restart,
        "cleanMarkRaw": clean_mark,
        "companyStateHash": "a" * 64,
        "shutdownBaselineStateHash": "b" * 64,
        "lastValidObservationDay": day,
    }
    if snapshot_hash is not None:
        row["marketSnapshotHash"] = snapshot_hash
    if previous_hash is not None:
        row["marketPreviousDaySummaryHash"] = previous_hash
    return row


def document(
    records: list[dict],
    recorded_at: str = "2026-12-25T00:00:00.000Z",
) -> dict:
    first = records[0]
    return {
        "schemaVersion": 1,
        "dataset": exporter.DATASET_ID,
        "marketModelVersion": "market-wave-v2",
        "recordedAt": recorded_at,
        "generationId": first["generationId"],
        "dayId": first["dayId"],
        "tick": first["tick"],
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
                        "marketModelVersion": "market-wave-v2",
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

    def test_market_linked_replay_branches_are_preserved(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            snapshot_a = "a" * 64
            snapshot_b = "b" * 64
            snapshot_c = "c" * 64
            snapshot_d = "d" * 64
            documents = [
                (
                    "observations-day-30.json",
                    document(
                        [
                            record(
                                "company-a",
                                day=30,
                                income=900_000,
                                snapshot_hash=snapshot_a,
                            )
                        ],
                        recorded_at="2026-01-01T00:00:00.000Z",
                    ),
                ),
                (
                    "observations-old-branch.json",
                    document(
                        [
                            record(
                                "company-a",
                                day=31,
                                income=1_000_000,
                                snapshot_hash=snapshot_b,
                                previous_hash=snapshot_a,
                            )
                        ],
                        recorded_at="2026-01-01T00:00:00.000Z",
                    ),
                ),
                (
                    "observations-new-branch-31.json",
                    document(
                        [
                            record(
                                "company-a",
                                day=31,
                                income=2_000_000,
                                snapshot_hash=snapshot_c,
                                previous_hash=snapshot_a,
                            )
                        ],
                        recorded_at="2026-01-02T00:00:00.000Z",
                    ),
                ),
                (
                    "observations-new-branch-32.json",
                    document(
                        [
                            record(
                                "company-a",
                                day=32,
                                income=2_100_000,
                                snapshot_hash=snapshot_d,
                                previous_hash=snapshot_c,
                            )
                        ],
                        recorded_at="2026-01-02T00:00:00.000Z",
                    ),
                ),
            ]
            for name, payload in documents:
                (root / name).write_text(json.dumps(payload), encoding="utf-8")

            latest_output = root / "latest.csv"
            latest_manifest = exporter.export_dataset(
                root, latest_output, branch_policy="latest"
            )
            with latest_output.open("r", encoding="utf-8", newline="") as handle:
                latest_rows = list(csv.DictReader(handle))
            self.assertEqual(
                ["900000", "2000000", "2100000"],
                [row["monthlyOperatingIncomeRaw"] for row in latest_rows],
            )
            self.assertEqual(
                2,
                latest_manifest["branchResolution"]["leafPathsDiscovered"],
            )
            self.assertEqual(1, latest_manifest["branchResolution"]["leafPathsSelected"])

            all_output = root / "all.csv"
            all_manifest = exporter.export_dataset(
                root, all_output, branch_policy="all"
            )
            with all_output.open("r", encoding="utf-8", newline="") as handle:
                all_rows = list(csv.DictReader(handle))
            generations = {row["generationId"] for row in all_rows}
            self.assertEqual(2, len(generations))
            self.assertTrue(all("::branch-" in value for value in generations))
            self.assertEqual(5, len(all_rows))
            self.assertEqual(2, all_manifest["branchResolution"]["leafPathsSelected"])
            self.assertEqual(
                4, len({row["marketSnapshotHash"] for row in all_rows})
            )

    def test_legacy_prefix_can_continue_into_market_linked_rows(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            documents = [
                document([record("company-a", day=30, income=900_000)]),
                document(
                    [
                        record(
                            "company-a",
                            day=31,
                            income=1_000_000,
                            snapshot_hash="b" * 64,
                            previous_hash="a" * 64,
                        )
                    ],
                    recorded_at="2026-01-02T00:00:00.000Z",
                ),
            ]
            for index, payload in enumerate(documents):
                (root / f"observations-{index}.json").write_text(
                    json.dumps(payload), encoding="utf-8"
                )

            rows, _sources = exporter.load_rows(root)
            self.assertEqual([900_000, 1_000_000], [
                row["monthlyOperatingIncomeRaw"] for row in rows
            ])
            manifest = exporter.export_dataset(root, root / "linked.csv")
            self.assertEqual(
                1,
                manifest["branchResolution"]["legacySyntheticNodes"],
            )

    def test_same_market_snapshot_with_different_company_state_fails_closed(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            snapshot = "c" * 64
            for index, income in enumerate((1_000_000, 2_000_000)):
                payload = document(
                    [
                        record(
                            "company-a",
                            income=income,
                            snapshot_hash=snapshot,
                        )
                    ],
                    recorded_at=f"2026-01-0{index + 1}T00:00:00.000Z",
                )
                (root / f"observations-{index}.json").write_text(
                    json.dumps(payload), encoding="utf-8"
                )
            with self.assertRaisesRegex(
                exporter.DatasetError, "conflicting company observations share market snapshot"
            ):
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
