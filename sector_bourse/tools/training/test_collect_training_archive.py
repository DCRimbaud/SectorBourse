"""便携训练归档收集器与跨工具发现规则的回归测试。"""

from __future__ import annotations

import csv
import json
import shutil
import tempfile
import unittest
from pathlib import Path

import collect_training_archive as collector
import export_company_disruption_dataset as disruption_exporter
import export_market_dataset as market_exporter


def _market_record(day: int, digest: str, mark: int) -> dict:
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
        "sourceSignals": [],
        "previousDaySummaryHash": "",
    }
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
        "participant": participant,
    }


def _write_dataset_manifest(directory: Path, dataset_id: str, records: str) -> None:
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


def _write_market_document(
    dataset_dir: Path,
    day: int,
    digest: str,
    mark: int,
    recorded_at: str,
    name_suffix: str = "",
) -> None:
    (dataset_dir / f"observations-0000000001-{day}-0{name_suffix}.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "dataset": "market-dataset-v1",
                "marketModelVersion": "market-wave-v2",
                "recordedAt": recorded_at,
                "generationId": "0000000001",
                "dayId": day,
                "tick": 0,
                "records": [_market_record(day, digest, mark)],
            }
        ),
        encoding="utf-8",
    )


def _write_disruption_document(dataset_dir: Path, day: int, income: int) -> None:
    record = {
        "companyId": "company-a",
        "instrumentId": "eq.company-a",
        "generationId": "0000000001",
        "dayId": day,
        "tick": 0,
        "monthlyOperatingIncomeRaw": income,
        "remainingDisruptionDays": 3,
        "elapsedObservationDays": 2,
        "permanentDamageCostRaw": None,
        "restartCostRaw": None,
        "cleanMarkRaw": 10000,
        "companyStateHash": "a" * 64,
        "shutdownBaselineStateHash": "b" * 64,
        "lastValidObservationDay": day,
    }
    (dataset_dir / f"observations-0000000001-{day}-0.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "dataset": "company-disruption-observation-v1",
                "marketModelVersion": "market-wave-v2",
                "recordedAt": "2026-01-01T00:00:00.000Z",
                "generationId": "0000000001",
                "dayId": day,
                "tick": 0,
                "records": [record],
            }
        ),
        encoding="utf-8",
    )


class CollectTrainingArchiveTest(unittest.TestCase):
    def test_collects_multiple_save_slots_into_one_idempotent_shareable_folder(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            saves = Path(temporary) / "saves"
            scope = "ds-shared"
            first_market = (
                saves
                / "save_A"
                / "sector_bourse"
                / "datasets"
                / scope
                / "market-dataset-v1"
            )
            second_market = (
                saves
                / "save_B"
                / "sector_bourse"
                / "datasets"
                / scope
                / "market-dataset-v1"
            )
            first_disruption = first_market.parent / "company-disruption-observation-v1"
            for directory in (
                first_market,
                second_market,
                first_disruption,
            ):
                directory.mkdir(parents=True)
            _write_dataset_manifest(
                first_market,
                "market-dataset-v1",
                "one market observation per instrument",
            )
            _write_dataset_manifest(
                second_market,
                "market-dataset-v1",
                "one market observation per instrument",
            )
            _write_dataset_manifest(
                first_disruption,
                "company-disruption-observation-v1",
                "one disruption observation per company",
            )
            _write_market_document(
                first_market, 10, "a", 1000000, "2026-01-01T00:00:00.000Z"
            )
            # 同一保存槽覆盖后回档重玩：同一天同一 tick 的另一状态也必须保留。
            _write_market_document(
                first_market,
                11,
                "b",
                1100000,
                "2026-01-01T00:00:00.000Z",
                "-old-branch",
            )
            _write_market_document(
                second_market,
                11,
                "c",
                900000,
                "2026-01-02T00:00:00.000Z",
                "-replay",
            )
            _write_disruption_document(first_disruption, 10, 500000)

            archive = saves / "sector_bourse_training"
            first = collector.collect_training_archive([saves], archive)
            second = collector.collect_training_archive([saves], archive)
            scope_dir = archive / scope
            market_files = sorted((scope_dir / "market-dataset-v1").glob("observations-*.json"))

            self.assertEqual(3, len(market_files))
            self.assertEqual(3, first["scopes"][scope]["market-dataset-v1"]["observationFiles"])
            self.assertEqual(3, second["scopes"][scope]["market-dataset-v1"]["observationFiles"])
            self.assertEqual(
                scope,
                json.loads((scope_dir / "training-archive.json").read_text(encoding="utf-8"))[
                    "datasetScopeId"
                ],
            )
            # 归档收集完成后删除临时旧存档槽，后续导出必须仍可独立完成。
            shutil.rmtree(saves / "save_A")
            shutil.rmtree(saves / "save_B")

            market_csv = Path(temporary) / "market.csv"
            market_manifest = market_exporter.export_dataset(archive, market_csv, (1,))
            self.assertEqual(1, market_manifest["seriesCount"])
            self.assertEqual(
                2,
                market_manifest["quality"]["branching"]["leafPathsDiscovered"],
            )

            disruption_csv = Path(temporary) / "disruption.csv"
            disruption_manifest = disruption_exporter.export_dataset(
                archive, disruption_csv
            )
            self.assertEqual(1, disruption_manifest["rowCount"])
            with disruption_csv.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual("500000", rows[0]["monthlyOperatingIncomeRaw"])


if __name__ == "__main__":
    unittest.main()
