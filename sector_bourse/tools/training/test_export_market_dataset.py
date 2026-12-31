"""Unit tests for market-dataset-v1 training export."""

from __future__ import annotations

import copy
import csv
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

import export_market_dataset as exporter
from training_inputs import dataset_scope_for

FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "market-dataset-v1"

EXPECTED_CORE_COLUMNS = (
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

EXPECTED_PARTICIPANT_COLUMNS = (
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

EXPECTED_SIGNAL_COLUMNS = (
    "signalCount",
    "signalEffectivePressureSum",
    "signalPositiveCount",
    "signalNegativeCount",
    "signalAttentionSum",
    "signalLiquiditySum",
)

EXPECTED_ONE_DAY_COLUMNS = (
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
    *EXPECTED_CORE_COLUMNS,
    *EXPECTED_PARTICIPANT_COLUMNS,
    *EXPECTED_SIGNAL_COLUMNS,
    *exporter.COMPANY_FUNDAMENTAL_COLUMNS,
    *exporter.DERIVED_COLUMNS,
    "future_return_ppm_1",
    "max_drawdown_ppm_1",
    "target_day_1",
)

EXPECTED_FULL_CORE = {
    "cleanMarkRaw": "1250000",
    "bidRaw": "1249500",
    "askRaw": "1250500",
    "spreadBps": "800",
    "effectiveSpreadBps": "950",
    "lotSizeUnits": "100",
    "baseVolumeAtOpenUnits": "50000",
    "tickBudgetUnits": "12000",
    "dailyPlayerBudgetUnits": "240000",
    "dailyPlayerConsumedUnits": "30000",
    "permanentImpactBps": "17",
    "inventoryPressureBps": "-23",
    "inventoryPressureCapBps": "40000",
    "previousCleanMarkRaw": "1240000",
}

EXPECTED_FULL_PARTICIPANT = {
    "seed": "424242",
    "retailAttentionPpm": "150000",
    "retailSentimentPpm": "-25000",
    "institutionValuationGapPpm": "12500",
    "institutionTargetExposurePpm": "510000",
    "institutionRebalanceRatePpm": "75000",
    "factionBudgetUnits": "123456",
    "factionStrategicTargetPpm": "480000",
    "factionStrategicPressureBps": "-75",
    "externalSavingsRatePpm": "12000",
    "externalWithdrawalRatePpm": "8000",
    "retailActivityDeltaPpm": "1100",
    "institutionActivityDeltaPpm": "-2200",
    "factionActivityDeltaPpm": "3300",
    "retailParticipationPpm": "120000",
    "institutionParticipationPpm": "210000",
    "factionParticipationPpm": "310000",
    "externalFlowPressureBps": "45",
    "retailFlowPpm": "-1234",
    "institutionFlowPpm": "5678",
    "factionFlowPpm": "42",
    "flowPressureBps": "-89",
    "attentionPpm": "400000",
    "liquidityStressPpm": "90000",
    "borrowSupplyHintUnits": "777",
}

EXPECTED_FULL_SIGNALS = {
    "signalCount": "2",
    "signalEffectivePressureSum": "2250",
    "signalPositiveCount": "1",
    "signalNegativeCount": "1",
    "signalAttentionSum": "9500",
    "signalLiquiditySum": "0",
}


def _fixture_paths() -> list[Path]:
    paths = sorted(FIXTURE_DIR.glob("observations-*.json"))
    if len(paths) != 2:
        raise AssertionError(f"expected two market-dataset fixtures, found {len(paths)}")
    return paths


def _fixture_document(day: int) -> dict:
    for path in _fixture_paths():
        document = json.loads(path.read_text(encoding="utf-8"))
        if document["dayId"] == day:
            return document
    raise AssertionError(f"fixture for day {day} was not found")


def _write_fixture_dataset(directory: Path, suffix: str) -> list[Path]:
    directory.mkdir(parents=True, exist_ok=True)
    written: list[Path] = []
    for source in _fixture_paths():
        name = source.name if suffix == ".json" else source.name + ".data"
        destination = directory / name
        destination.write_bytes(source.read_bytes())
        written.append(destination)
    return written


def _record(
    generation: str,
    instrument: str,
    day: int,
    tick: int,
    mark: int,
    digest: str,
    previous_digest: str | None = None,
) -> dict:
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
        "retailFlowPpm": -1234,
        "institutionFlowPpm": 5678,
        "factionFlowPpm": 42,
        "flowPressureBps": -89,
        "attentionPpm": 400000,
        "liquidityStressPpm": 100000,
        "borrowSupplyHintUnits": 500,
        "sourceSignals": [
            {
                "effectivePressureDeltaBps": -2000,
                "attentionDeltaPpm": 10000,
            }
        ],
        "previousDaySummaryHash": (
            previous_digest * 64 if previous_digest is not None else ""
        ),
    }
    return {
        "generationId": generation,
        "instrumentId": instrument,
        "dayId": day,
        "tick": tick,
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


def _write_dataset(
    directory: Path,
    records: list[dict],
    suffix: str = ".json",
    recorded_at: str | None = None,
) -> None:
    by_day: dict[int, list[dict]] = {}
    for record in records:
        by_day.setdefault(record["dayId"], []).append(record)
    for day, day_records in sorted(by_day.items()):
        document = {
            "schemaVersion": 1,
            "dataset": "market-dataset-v1",
            "marketModelVersion": "market-wave-v2",
            "generationId": "generation-a",
            "dayId": day,
            "tick": 0,
            "records": day_records,
        }
        if recorded_at is not None:
            document["recordedAt"] = recorded_at
        path = directory / f"observations-generation-a-{day}-0{suffix}"
        path.write_text(json.dumps(document), encoding="utf-8")


def _write_document(
    directory: Path,
    filename: str,
    records: list[dict],
    recorded_at: str,
) -> None:
    document = {
        "schemaVersion": 1,
        "dataset": "market-dataset-v1",
        "marketModelVersion": "market-wave-v2",
        "recordedAt": recorded_at,
        "generationId": records[0]["generationId"],
        "dayId": records[0]["dayId"],
        "tick": records[0]["tick"],
        "records": records,
    }
    (directory / filename).write_text(json.dumps(document), encoding="utf-8")


class ExportMarketDatasetTest(unittest.TestCase):
    def test_multiple_campaign_scopes_namespace_identical_generations(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_a = (
                root
                / "saves"
                / "save-a"
                / "sector_bourse"
                / "datasets"
                / "ds-one"
                / "market-dataset-v1"
            )
            input_b = (
                root
                / "saves"
                / "save-b"
                / "sector_bourse"
                / "datasets"
                / "ds-two"
                / "market-dataset-v1"
            )
            input_a.mkdir(parents=True)
            input_b.mkdir(parents=True)
            _write_dataset(
                input_a,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1100000, "b"),
                ],
            )
            _write_dataset(
                input_b,
                [
                    _record("generation-a", "equity:a", 10, 0, 2000000, "c"),
                    _record("generation-a", "equity:a", 11, 0, 2200000, "d"),
                ],
            )
            output = root / "training.csv"
            manifest = exporter.export_dataset([input_a, input_b], output, (1,))

            # 两个存档的 generationId 都是 generation-a，直接合并会冲突；多输入必须前缀作用域名，
            # 让 walk-forward 把不同存档当成独立时间序列而不是同一条行情的重复记录。
            self.assertEqual(2, manifest["seriesCount"])
            self.assertEqual(4, manifest["rowCount"])
            self.assertEqual(
                {"ds-one", "ds-two"},
                {entry["scope"] for entry in manifest["inputFiles"]},
            )
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual(
                [
                    "ds-one::generation-a",
                    "ds-one::generation-a",
                    "ds-two::generation-a",
                    "ds-two::generation-a",
                ],
                [row["generationId"] for row in rows],
            )

    def test_same_scope_inputs_merge_across_save_slots_and_deduplicate_overlap(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            save_a = (
                root / "saves" / "save-a" / "sector_bourse" / "datasets" / "ds-shared"
            )
            save_b = (
                root / "saves" / "save-b" / "sector_bourse" / "datasets" / "ds-shared"
            )
            input_a = save_a / "market-dataset-v1"
            input_b = save_b / "market-dataset-v1"
            input_a.mkdir(parents=True)
            input_b.mkdir(parents=True)
            _write_dataset(
                input_a,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1100000, "b"),
                ],
            )
            _write_dataset(
                input_b,
                [
                    _record("generation-a", "equity:a", 11, 0, 1100000, "b"),
                    _record("generation-a", "equity:a", 12, 0, 1200000, "c"),
                ],
            )
            output = root / "training.csv"
            manifest = exporter.export_dataset([input_a, input_b], output, (1,))

            # 相同 dataset_scope 表示同一战役的不同存档槽：day11 的相同哈希只保留一份，
            # day10/11/12 则拼回一条连续序列并恢复跨槽的 1 日标签。
            self.assertEqual(1, manifest["seriesCount"])
            self.assertEqual(3, manifest["rowCount"])
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual({"generation-a"}, {row["generationId"] for row in rows})
            self.assertEqual(["10", "11", "12"], [row["dayId"] for row in rows])
            self.assertNotEqual("", rows[0]["future_return_ppm_1"])
            self.assertNotEqual("", rows[1]["future_return_ppm_1"])
            self.assertEqual("", rows[2]["future_return_ppm_1"])

    def test_same_scope_conflicting_overlap_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            save_a = (
                root / "saves" / "save-a" / "sector_bourse" / "datasets" / "ds-shared"
            )
            save_b = (
                root / "saves" / "save-b" / "sector_bourse" / "datasets" / "ds-shared"
            )
            input_a = save_a / "market-dataset-v1"
            input_b = save_b / "market-dataset-v1"
            input_a.mkdir(parents=True)
            input_b.mkdir(parents=True)
            _write_dataset(
                input_a,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1100000, "b"),
                ],
            )
            _write_dataset(
                input_b,
                [
                    _record("generation-a", "equity:a", 10, 0, 2000000, "c"),
                    _record("generation-a", "equity:a", 11, 0, 2200000, "d"),
                ],
            )

            # 两份输入在同一战役同一天出现不同状态，却缺少能把后继连接到前驱的分支摘要；
            # 这时不能猜哪份属于同一时间线，必须在建图阶段失败关闭。
            with self.assertRaisesRegex(
                exporter.DatasetError, "cannot disambiguate branch predecessor"
            ):
                exporter.export_dataset([input_a, input_b], root / "training.csv", (1,))

    def test_duplicate_input_path_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_a = root / "ds-shared" / "market-dataset-v1"
            input_a.mkdir(parents=True)
            _write_dataset(
                input_a,
                [
                _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                _record("generation-a", "equity:a", 11, 0, 1100000, "b"),
                ],
            )
            with self.assertRaisesRegex(
                exporter.DatasetError, "duplicate market dataset input directory"
            ):
                exporter.export_dataset([input_a, input_a], root / "training.csv", (1,))

    def test_full_recorder_fixture_exports_stable_columns_manifest_and_signal_features(self) -> None:
        full_day = _fixture_document(10)
        full_record = full_day["records"][0]
        self.assertEqual("TRADABLE", full_record["availability"])
        self.assertEqual("VALID", full_record["participant"]["dataQuality"])
        signals = full_record["participant"]["sourceSignals"]
        self.assertEqual(2, len(signals))
        self.assertNotIn("liquidityReductionPpm", signals[0])
        self.assertNotIn("liquidityReductionPpm", signals[1])

        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_dir = root / "input"
            input_paths = _write_fixture_dataset(input_dir, ".json")
            output = root / "training.csv"
            manifest = exporter.export_dataset(input_dir, output, (1,))

            self.assertEqual(1, manifest["seriesCount"])
            self.assertEqual(2, manifest["rowCount"])
            self.assertEqual(366, manifest["windowDays"])
            self.assertEqual(365, manifest["windowStrideDays"])
            self.assertEqual([1], manifest["horizons"])
            self.assertEqual(list(EXPECTED_ONE_DAY_COLUMNS), manifest["columns"])
            self.assertEqual(
                list(EXPECTED_CORE_COLUMNS),
                manifest["schema"]["featureGroups"]["core"],
            )
            self.assertEqual(
                list(EXPECTED_PARTICIPANT_COLUMNS),
                manifest["schema"]["featureGroups"]["participant"],
            )
            self.assertEqual(
                list(EXPECTED_SIGNAL_COLUMNS),
                manifest["schema"]["featureGroups"]["signal"],
            )
            self.assertEqual(
                ["generationId", "instrumentId", "dayId"],
                manifest["schema"]["identityColumns"],
            )
            self.assertEqual(
                [
                    {
                        "name": path.name,
                        "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                    }
                    for path in input_paths
                ],
                manifest["inputFiles"],
            )
            self.assertEqual(
                hashlib.sha256(output.read_bytes()).hexdigest(),
                manifest["outputSha256"],
            )
            manifest_path = root / "training.csv.manifest.json"
            reloaded = json.loads(manifest_path.read_text(encoding="utf-8"))
            claimed_payload_sha = reloaded.pop("manifestPayloadSha256")
            canonical = (
                json.dumps(
                    reloaded,
                    sort_keys=True,
                    separators=(",", ":"),
                    ensure_ascii=True,
                )
                + "\n"
            ).encode("utf-8")
            self.assertEqual(
                hashlib.sha256(canonical).hexdigest(),
                claimed_payload_sha,
            )
            self.assertEqual(manifest, json.loads(manifest_path.read_text(encoding="utf-8")))

            exported_columns = set(manifest["columns"])
            market_domains = [
                domain
                for domain in manifest["parameterDomains"]
                if domain["sourceDataset"] == "market-dataset-v1"
            ]
            self.assertGreaterEqual(len(market_domains), 3)
            for domain in market_domains:
                self.assertTrue(
                    set(domain["requiredColumns"]).issubset(exported_columns),
                    domain["domainId"],
                )

            with output.open("r", encoding="utf-8", newline="") as handle:
                reader = csv.DictReader(handle)
                self.assertEqual(list(EXPECTED_ONE_DAY_COLUMNS), reader.fieldnames)
                rows = list(reader)

            self.assertEqual(2, len(rows))
            first = rows[0]
            self.assertEqual("generation-full-a", first["generationId"])
            self.assertEqual("equity:full", first["instrumentId"])
            self.assertEqual("0", first["windowIndex"])
            self.assertEqual("10", first["windowStartDay"])
            self.assertEqual("11", first["windowEndDay"])
            self.assertEqual("10", first["dayId"])
            self.assertEqual("42", first["tick"])
            self.assertEqual(
                "1111111111111111111111111111111111111111111111111111111111111111",
                first["snapshotHash"],
            )
            self.assertEqual("ACTIVE", first["instrumentStatus"])
            self.assertEqual("TRADABLE", first["availability"])
            for column, expected in EXPECTED_FULL_CORE.items():
                self.assertEqual(expected, first[column], column)
            for column, expected in EXPECTED_FULL_PARTICIPANT.items():
                self.assertEqual(expected, first[column], column)
            for column, expected in EXPECTED_FULL_SIGNALS.items():
                self.assertEqual(expected, first[column], column)
            self.assertEqual("40000", first["future_return_ppm_1"])
            self.assertEqual("0", first["max_drawdown_ppm_1"])
            self.assertEqual("11", first["target_day_1"])

            second = rows[1]
            self.assertEqual("11", second["dayId"])
            self.assertEqual("43", second["tick"])
            self.assertEqual("1300000", second["cleanMarkRaw"])
            self.assertEqual("TRADABLE", second["availability"])
            for column in EXPECTED_PARTICIPANT_COLUMNS:
                self.assertEqual("", second[column], column)
            for column in EXPECTED_SIGNAL_COLUMNS:
                self.assertEqual("0", second[column], column)
            self.assertEqual("", second["future_return_ppm_1"])
            self.assertEqual("", second["max_drawdown_ppm_1"])
            self.assertEqual("", second["target_day_1"])

    def test_starsector_data_suffix_matches_json_export_for_full_fixture(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            json_dir = root / "json"
            data_dir = root / "data"
            json_inputs = _write_fixture_dataset(json_dir, ".json")
            data_inputs = _write_fixture_dataset(data_dir, ".json.data")
            json_output = root / "json.csv"
            data_output = root / "data.csv"

            json_manifest = exporter.export_dataset(json_dir, json_output, (1,))
            data_manifest = exporter.export_dataset(data_dir, data_output, (1,))

            self.assertEqual(json_output.read_bytes(), data_output.read_bytes())
            self.assertEqual(json_manifest["columns"], data_manifest["columns"])
            self.assertEqual(json_manifest["rowCount"], data_manifest["rowCount"])
            self.assertEqual(
                json_manifest["outputSha256"],
                data_manifest["outputSha256"],
            )
            self.assertEqual(
                [path.name for path in json_inputs],
                [entry["name"] for entry in json_manifest["inputFiles"]],
            )
            self.assertEqual(
                [path.name for path in data_inputs],
                [entry["name"] for entry in data_manifest["inputFiles"]],
            )
            self.assertTrue(
                all(entry["name"].endswith(".json.data") for entry in data_manifest["inputFiles"])
            )

    def test_participant_with_empty_signals_keeps_numeric_columns_and_zero_features(self) -> None:
        document = copy.deepcopy(_fixture_document(10))
        document["records"][0]["participant"]["sourceSignals"] = []
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "observations-generation-full-a-10-42.json").write_text(
                json.dumps(document),
                encoding="utf-8",
            )
            output = root / "training.csv"
            exporter.export_dataset(root, output, (1,))
            with output.open("r", encoding="utf-8", newline="") as handle:
                row = next(csv.DictReader(handle))
            for column, expected in EXPECTED_FULL_PARTICIPANT.items():
                self.assertEqual(expected, row[column], column)
            for column in EXPECTED_SIGNAL_COLUMNS:
                self.assertEqual("0", row[column], column)

    def test_optional_faction_flow_fields_accept_null_and_reject_wrong_types(self) -> None:
        def export_single(document: dict) -> dict:
            with tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                (root / "observations-generation-full-a-10-42.json").write_text(
                    json.dumps(document),
                    encoding="utf-8",
                )
                output = root / "training.csv"
                exporter.export_dataset(root, output, (1,))
                with output.open("r", encoding="utf-8", newline="") as handle:
                    return next(csv.DictReader(handle))

        absent = copy.deepcopy(_fixture_document(10))
        absent["records"][0]["participant"]["factionFlowPpm"] = None
        absent["records"][0]["participant"]["flowPressureBps"] = None
        row = export_single(absent)
        self.assertNotIn("factionFlowPpm", row)
        self.assertNotIn("flowPressureBps", row)
        self.assertEqual("-1234", row["retailFlowPpm"])
        self.assertEqual("5678", row["institutionFlowPpm"])

        for column in ("factionFlowPpm", "flowPressureBps"):
            for label, invalid_value in (
                ("string", "42"),
                ("float", 42.0),
                ("boolean", True),
            ):
                with self.subTest(column=column, label=label):
                    invalid = copy.deepcopy(_fixture_document(10))
                    invalid["records"][0]["participant"][column] = invalid_value
                    with self.assertRaisesRegex(
                        exporter.DatasetError,
                        column + r" must be an integer",
                    ):
                        export_single(invalid)

    def test_legacy_participant_rows_omit_new_flow_columns_without_dropping_sample(
        self,
    ) -> None:
        legacy = copy.deepcopy(_fixture_document(10))
        participant = legacy["records"][0]["participant"]
        for column in (
            "retailFlowPpm",
            "institutionFlowPpm",
            "factionFlowPpm",
            "flowPressureBps",
        ):
            participant.pop(column)
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "observations-generation-full-a-10-42.json").write_text(
                json.dumps(legacy),
                encoding="utf-8",
            )
            output = root / "training.csv"
            manifest = exporter.export_dataset(root, output, (1,))
            with output.open("r", encoding="utf-8", newline="") as handle:
                row = next(csv.DictReader(handle))
        for column in (
            "retailFlowPpm",
            "institutionFlowPpm",
            "factionFlowPpm",
            "flowPressureBps",
        ):
            self.assertNotIn(column, row)
            self.assertNotIn(column, manifest["columns"])
        self.assertEqual("150000", row["retailAttentionPpm"])

    def test_optional_liquidity_reduction_extension_aggregates_and_rejects_invalid_values(
        self,
    ) -> None:
        base = copy.deepcopy(_fixture_document(10))
        base_signals = base["records"][0]["participant"]["sourceSignals"]
        for signal in base_signals:
            self.assertNotIn("liquidityReductionPpm", signal)

        def export_single(document: dict) -> dict:
            with tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                (root / "observations-generation-full-a-10-42.json").write_text(
                    json.dumps(document),
                    encoding="utf-8",
                )
                output = root / "training.csv"
                exporter.export_dataset(root, output, (1,))
                with output.open("r", encoding="utf-8", newline="") as handle:
                    return next(csv.DictReader(handle))

        self.assertEqual("0", export_single(base)["signalLiquiditySum"])

        extended = copy.deepcopy(base)
        extended["records"][0]["participant"]["sourceSignals"][0][
            "liquidityReductionPpm"
        ] = 750
        self.assertEqual("750", export_single(extended)["signalLiquiditySum"])

        for label, invalid_value in (
            ("string", "750"),
            ("null", None),
            ("float", 750.0),
            ("boolean", True),
        ):
            with self.subTest(label=label):
                invalid = copy.deepcopy(base)
                invalid["records"][0]["participant"]["sourceSignals"][0][
                    "liquidityReductionPpm"
                ] = invalid_value
                with self.assertRaisesRegex(
                    exporter.DatasetError,
                    r"liquidityReductionPpm must be an integer",
                ):
                    export_single(invalid)

    def test_rejects_missing_or_wrong_typed_critical_fields(self) -> None:
        cases = (
            (
                "wrong dataset",
                lambda document: document.__setitem__("dataset", "other"),
                "unexpected dataset id",
            ),
            (
                "missing schema version",
                lambda document: document.pop("schemaVersion"),
                "schemaVersion must be an integer",
            ),
            (
                "boolean schema version",
                lambda document: document.__setitem__("schemaVersion", True),
                "schemaVersion must be an integer",
            ),
            (
                "missing document generation",
                lambda document: document.pop("generationId"),
                "generationId must be non-empty text",
            ),
            (
                "records not array",
                lambda document: document.__setitem__("records", {}),
                "records must be an array",
            ),
            (
                "missing record instrument",
                lambda document: document["records"][0].pop("instrumentId"),
                "instrumentId must be non-empty text",
            ),
            (
                "missing record generation",
                lambda document: document["records"][0].pop("generationId"),
                "generationId must be non-empty text",
            ),
            (
                "record generation mismatch",
                lambda document: document["records"][0].__setitem__(
                    "generationId", "generation-other"
                ),
                "record generation differs from document",
            ),
            (
                "boolean record day",
                lambda document: document["records"][0].__setitem__("dayId", True),
                "dayId must be an integer",
            ),
            (
                "string record tick",
                lambda document: document["records"][0].__setitem__("tick", "42"),
                "tick must be an integer",
            ),
            (
                "missing snapshot hash",
                lambda document: document["records"][0].pop("snapshotHash"),
                "snapshotHash must be non-empty text",
            ),
            (
                "missing core mark",
                lambda document: document["records"][0].pop("cleanMarkRaw"),
                "cleanMarkRaw must be an integer",
            ),
            (
                "boolean core amount",
                lambda document: document["records"][0].__setitem__(
                    "dailyPlayerConsumedUnits", True
                ),
                "dailyPlayerConsumedUnits must be an integer",
            ),
            (
                "participant not object",
                lambda document: document["records"][0].__setitem__("participant", []),
                "participant must be a JSON object",
            ),
            (
                "participant numeric type",
                lambda document: document["records"][0]["participant"].__setitem__(
                    "seed", "424242"
                ),
                "seed must be an integer",
            ),
            (
                "source signals not array",
                lambda document: document["records"][0]["participant"].__setitem__(
                    "sourceSignals", {}
                ),
                "participant.sourceSignals must be an array",
            ),
            (
                "missing signal pressure",
                lambda document: document["records"][0]["participant"]["sourceSignals"][0].pop(
                    "effectivePressureDeltaBps"
                ),
                "sourceSignals[0].effectivePressureDeltaBps must be an integer",
            ),
            (
                "float signal attention",
                lambda document: document["records"][0]["participant"]["sourceSignals"][0].__setitem__(
                    "attentionDeltaPpm", 12500.0
                ),
                "sourceSignals[0].attentionDeltaPpm must be an integer",
            ),
        )
        for label, mutate, expected_message in cases:
            with self.subTest(label=label):
                document = copy.deepcopy(_fixture_document(10))
                mutate(document)
                with tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary)
                    (root / "observations-generation-full-a-10-42.json").write_text(
                        json.dumps(document),
                        encoding="utf-8",
                    )
                    with self.assertRaises(exporter.DatasetError) as raised:
                        exporter.export_dataset(root, root / "training.csv", (1,))
                self.assertIn(expected_message, str(raised.exception))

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

    def test_raw_json_precedes_legacy_data_sidecar(self) -> None:
        raw_path = next(
            path
            for path in _fixture_paths()
            if json.loads(path.read_text(encoding="utf-8"))["dayId"] == 10
        )
        raw_document = json.loads(raw_path.read_text(encoding="utf-8"))
        legacy_document = copy.deepcopy(raw_document)
        legacy_document["records"][0]["cleanMarkRaw"] += 1
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / raw_path.name).write_text(
                json.dumps(raw_document),
                encoding="utf-8",
            )
            (root / (raw_path.name + ".data")).write_text(
                json.dumps(legacy_document),
                encoding="utf-8",
            )
            output = root / "training.csv"
            manifest = exporter.export_dataset(root, output, (1,))
            with output.open("r", encoding="utf-8", newline="") as handle:
                row = next(csv.DictReader(handle))

            self.assertEqual(1, manifest["rowCount"])
            self.assertEqual(
                str(raw_document["records"][0]["cleanMarkRaw"]),
                row["cleanMarkRaw"],
            )
            self.assertEqual(
                [raw_path.name],
                [entry["name"] for entry in manifest["inputFiles"]],
            )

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

    def test_same_snapshot_hash_with_different_payload_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            _write_dataset(
                root,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 10, 0, 1000001, "a"),
                ],
            )
            with self.assertRaisesRegex(exporter.DatasetError, "conflicting records"):
                exporter.export_dataset(root, root / "training.csv", (1,))

    def test_replay_branches_are_preserved_and_latest_path_is_default(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            # day10 为共同前缀；随后 A/B 两条路径在同一 generation 下分叉。
            _write_document(
                root,
                "observations-branch-a-10-0.json",
                [_record("generation-a", "equity:a", 10, 0, 1000000, "a")],
                "2026-01-01T00:00:00.000Z",
            )
            for day, digest, previous, mark in (
                (11, "b", "a", 1100000),
                (12, "c", "b", 1200000),
                (13, "d", "c", 1300000),
            ):
                _write_document(
                    root,
                    f"observations-branch-a-{day}-0.json",
                    [
                        _record(
                            "generation-a",
                            "equity:a",
                            day,
                            0,
                            mark,
                            digest,
                            previous,
                        )
                    ],
                    "2026-01-01T00:00:00.000Z",
                )
            for day, digest, previous, mark in (
                (11, "e", "a", 900000),
                (12, "f", "e", 800000),
            ):
                _write_document(
                    root,
                    f"observations-branch-b-{day}-0.json",
                    [
                        _record(
                            "generation-a",
                            "equity:a",
                            day,
                            0,
                            mark,
                            digest,
                            previous,
                        )
                    ],
                    "2026-01-02T00:00:00.000Z",
                )

            latest_output = root / "latest.csv"
            latest_manifest = exporter.export_dataset(
                root, latest_output, (1,), branch_policy="latest"
            )
            with latest_output.open("r", encoding="utf-8", newline="") as handle:
                latest_rows = list(csv.DictReader(handle))
            self.assertEqual(["1000000", "900000", "800000"], [
                row["cleanMarkRaw"] for row in latest_rows
            ])
            self.assertEqual(1, latest_manifest["seriesCount"])
            self.assertEqual(2, latest_manifest["quality"]["branching"]["leafPathsDiscovered"])
            self.assertEqual(1, latest_manifest["quality"]["branching"]["leafPathsSelected"])

            all_output = root / "all.csv"
            all_manifest = exporter.export_dataset(
                root, all_output, (1,), branch_policy="all"
            )
            with all_output.open("r", encoding="utf-8", newline="") as handle:
                all_rows = list(csv.DictReader(handle))
            generations = sorted({row["generationId"] for row in all_rows})
            self.assertEqual(2, all_manifest["seriesCount"])
            self.assertEqual(7, len(all_rows))
            self.assertEqual(2, len(generations))
            self.assertTrue(all("::branch-" in value for value in generations))
            self.assertEqual(
                ["-100000", "100000"],
                sorted(
                    row["future_return_ppm_1"]
                    for row in all_rows
                    if row["dayId"] == "10"
                ),
            )

    def test_portable_archive_root_is_discovered_and_manifest_scope_wins(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            archive = Path(temporary) / "received-training-folder"
            # 收件人重命名了作用域目录；内容清单中的稳定作用域仍然必须优先。
            scope_dir = archive / "renamed-by-recipient"
            dataset_dir = scope_dir / "market-dataset-v1"
            dataset_dir.mkdir(parents=True)
            (scope_dir / "training-archive.json").write_text(
                json.dumps(
                    {
                        "schemaVersion": 1,
                        "format": "sector-bourse-training-archive-v1",
                        "datasetScopeId": "ds-original",
                    }
                ),
                encoding="utf-8",
            )
            _write_dataset(
                dataset_dir,
                [
                    _record("generation-a", "equity:a", 10, 0, 1000000, "a"),
                    _record("generation-a", "equity:a", 11, 0, 1100000, "b"),
                ],
                recorded_at="2026-01-01T00:00:00.000Z",
            )
            output = Path(temporary) / "training.csv"
            manifest = exporter.export_dataset(archive, output, (1,))
            self.assertEqual(2, manifest["rowCount"])
            self.assertEqual("ds-original", dataset_scope_for(dataset_dir))

    def test_portable_archive_with_two_campaigns_namespaces_identical_generations(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            archive = Path(temporary) / "sector_bourse_training"
            for scope, mark in (("ds-one", 1000000), ("ds-two", 2000000)):
                dataset_dir = archive / scope / "market-dataset-v1"
                dataset_dir.mkdir(parents=True)
                (archive / scope / "training-archive.json").write_text(
                    json.dumps(
                        {
                            "schemaVersion": 1,
                            "format": "sector-bourse-training-archive-v1",
                            "datasetScopeId": scope,
                        }
                    ),
                    encoding="utf-8",
                )
                _write_dataset(
                    dataset_dir,
                    [
                        _record("generation-a", "equity:a", 10, 0, mark, "a"),
                        _record("generation-a", "equity:a", 11, 0, mark + 10000, "b"),
                    ],
                    recorded_at="2026-01-01T00:00:00.000Z",
                )
            output = Path(temporary) / "training.csv"
            manifest = exporter.export_dataset(archive, output, (1,))
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))

            self.assertEqual(2, manifest["seriesCount"])
            self.assertEqual(4, manifest["rowCount"])
            self.assertEqual(
                {"ds-one::generation-a", "ds-two::generation-a"},
                {row["generationId"] for row in rows},
            )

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

    def test_overlapping_windows_emit_continuous_unique_rows_and_global_labels(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            dataset = root / "dataset"
            dataset.mkdir()
            records = [
                _record("generation-a", "stock-001", day, 0, 1000 + day, "a")
                for day in range(400)
            ]
            _write_dataset(dataset, records)
            output = root / "market.csv"
            manifest = exporter.export_dataset(
                dataset,
                output,
                horizons=(5,),
                window_days=366,
                window_stride_days=180,
            )
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual(400, len(rows))
            self.assertEqual(400, len({row["dayId"] for row in rows}))
            boundary = next(row for row in rows if row["dayId"] == "365")
            self.assertNotEqual("", boundary["future_return_ppm_5"])
            self.assertEqual(400, manifest["quality"]["maxConsecutiveDaysPerSeries"])
            self.assertEqual(395, manifest["quality"]["labeledRowsByHorizon"]["5"])

    def test_requires_minimum_consecutive_days_before_writing_output(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            dataset = root / "dataset"
            _write_fixture_dataset(dataset, ".json")
            output = root / "market.csv"
            with self.assertRaisesRegex(
                exporter.DatasetError, "below required consecutive-day threshold 10"
            ):
                exporter.export_dataset(
                    dataset,
                    output,
                    horizons=(1,),
                    require_min_days_per_series=10,
                )
            self.assertFalse(output.exists())

    def test_company_and_faction_inertia_features_export_without_entity_one_hot(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            dataset = root / "dataset"
            dataset.mkdir()
            records = []
            for day in range(200):
                record = _record(
                    "generation-a",
                    "stock-001",
                    day,
                    0,
                    1_000 + day,
                    "a",
                )
                covered = 1 + int(day >= 10)
                record["companyFundamentals"] = {
                    "companyId": "company-a",
                    "factionId": "mod_faction_x",
                    "normalizedSector": "industry",
                    "aggregationKind": "FactionSectorConsortium",
                    "listed": True,
                    "marketExistence": "Present",
                    "observationQuality": "Valid",
                    "historyMaturity": "Mature",
                    "ownershipReview": "None",
                    "instrumentLifecycle": "Active",
                    "lifecycleVersion": 1 + day,
                    "validObservationWindows": 10 + day,
                    "coveragePpm": 1_000_000,
                    "economicFlowProxy": 1_000 + day * 10,
                    "assetProxy": 10_000 + day * 100,
                    "coveredMarketIds": [
                        f"market-{index}" for index in range(covered)
                    ],
                    "missingMarketIds": [],
                    "marketExposures": [
                        {
                            "marketId": f"market-{index}",
                            "activeEconomy": True,
                        }
                        for index in range(covered)
                    ],
                    "factionCompanyCount": 3,
                    "factionMarketCount": 5 + int(day >= 10),
                    "factionEconomicFlowProxy": 4_000 + day * 20,
                    "factionAssetProxy": 40_000 + day * 200,
                    "sectorCompanyCount": 2,
                    "sectorEconomicFlowProxy": 2_000 + day * 10,
                    "sectorAssetProxy": 20_000 + day * 100,
                }
                records.append(record)
            _write_dataset(dataset, records)
            output = root / "market.csv"
            manifest = exporter.export_dataset(
                dataset,
                output,
                horizons=(1,),
                window_days=366,
                window_stride_days=180,
            )
            with output.open("r", encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle))
            self.assertEqual("1", rows[0]["companyCoveredMarketCount"])
            self.assertEqual("", rows[0]["companyCoveredMarketDelta1d"])
            self.assertEqual("1", rows[10]["companyCoveredMarketDelta1d"])
            self.assertEqual("10000", rows[1]["companyEconomicFlowDelta1dPpm"])
            self.assertEqual("1000", rows[1]["pastReturn1dPpm"])
            self.assertTrue(rows[20]["realizedVolatility20dPpm"])
            self.assertTrue(rows[60]["realizedVolatility60dPpm"])
            self.assertEqual("180000", rows[180]["pastReturn180dPpm"])
            self.assertEqual("1800000", rows[180]["companyEconomicFlowDelta180dPpm"])
            # 每个声明的派生列都必须在完整历史行真正有值；列名拼错会让 director_forecast
            # 因“全列缺失”过滤掉所有训练行，必须在导出器测试中直接拦住。
            for column in exporter.DERIVED_COLUMNS:
                self.assertNotEqual("", rows[180][column], column)
            self.assertNotIn("factionId", rows[0])
            self.assertNotIn("companyId", rows[0])
            self.assertIn(
                "factionAssetDelta20dPpm",
                manifest["schema"]["featureGroups"]["derived"],
            )
            self.assertIn(
                "factionAssetProxy",
                manifest["schema"]["featureGroups"]["companyFundamental"],
            )

    def test_future_price_changes_do_not_alter_past_feature_columns(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            base_dir = root / "base"
            changed_dir = root / "changed"
            base_dir.mkdir()
            changed_dir.mkdir()
            base_records = []
            changed_records = []
            for day in range(25):
                record = _record(
                    "generation-a", "stock-001", day, 0, 1000 + day, "a"
                )
                record["companyFundamentals"] = {
                    "companyId": "company-a",
                    "factionId": "faction-a",
                    "normalizedSector": "industry",
                    "aggregationKind": "FactionSectorConsortium",
                    "listed": True,
                    "marketExistence": "Present",
                    "observationQuality": "Valid",
                    "historyMaturity": "Mature",
                    "ownershipReview": "None",
                    "instrumentLifecycle": "Active",
                    "lifecycleVersion": day + 1,
                    "validObservationWindows": day + 10,
                    "coveragePpm": 1_000_000,
                    "economicFlowProxy": 1000 + day * 10,
                    "assetProxy": 10000 + day * 100,
                    "coveredMarketIds": ["market-a"],
                    "missingMarketIds": [],
                    "marketExposures": [
                        {"marketId": "market-a", "activeEconomy": True}
                    ],
                    "factionCompanyCount": 1,
                    "factionMarketCount": 1,
                    "factionEconomicFlowProxy": 1000 + day * 10,
                    "factionAssetProxy": 10000 + day * 100,
                    "sectorCompanyCount": 1,
                    "sectorEconomicFlowProxy": 1000 + day * 10,
                    "sectorAssetProxy": 10000 + day * 100,
                }
                base_records.append(record)
                changed = copy.deepcopy(record)
                if day == 24:
                    changed["cleanMarkRaw"] = 999999
                changed_records.append(changed)
            _write_dataset(base_dir, base_records)
            _write_dataset(changed_dir, changed_records)
            base_out = root / "base.csv"
            changed_out = root / "changed.csv"
            manifest = exporter.export_dataset(
                base_dir, base_out, horizons=(1,), window_days=366
            )
            exporter.export_dataset(
                changed_dir, changed_out, horizons=(1,), window_days=366
            )

            schema_groups = manifest["schema"]["featureGroups"]
            all_features = [
                column
                for group in schema_groups.values()
                for column in group
            ]
            for prefix in (
                "future_return_ppm_",
                "max_drawdown_ppm_",
                "target_day_",
            ):
                self.assertFalse(any(column.startswith(prefix) for column in all_features))

            with base_out.open("r", encoding="utf-8", newline="") as handle:
                base_rows = list(csv.DictReader(handle))
            with changed_out.open("r", encoding="utf-8", newline="") as handle:
                changed_rows = list(csv.DictReader(handle))
            compared = [
                column
                for column in manifest["columns"]
                if not column.startswith(
                    ("future_return_ppm_", "max_drawdown_ppm_", "target_day_")
                )
            ]
            for day in range(23):
                base_row = next(row for row in base_rows if row["dayId"] == str(day))
                changed_row = next(
                    row for row in changed_rows if row["dayId"] == str(day)
                )
                for column in compared:
                    self.assertEqual(
                        base_row[column],
                        changed_row[column],
                        f"day {day} feature {column} used a future price",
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

    def test_manifest_v3_publishes_model_lineage_and_parameter_domains(self) -> None:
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
            self.assertEqual(3, manifest["manifestSchemaVersion"])
            self.assertEqual(3, manifest["schema"]["manifestSchemaVersion"])
            self.assertEqual("market-wave-v2", manifest["marketModelVersion"])
            self.assertEqual(
                "market-wave-v2", manifest["schema"]["marketModelVersion"]
            )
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
