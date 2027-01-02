"""人工固定公司目录的定向测试。"""

from __future__ import annotations

import re
import unittest
from collections import defaultdict
from pathlib import Path
from tempfile import TemporaryDirectory

import refresh_curated_sector_catalogs as refresh


class CuratedCompanyCatalogTest(unittest.TestCase):
    """验证人工名称表覆盖、品牌区分度和目录静态回写一致性。"""

    def test_table_covers_all_curated_factions_with_distinct_brands(self) -> None:
        curated = refresh.load_curated_names()
        self.assertEqual(68 * len(refresh.SECTOR_ORDER), len(curated))

        by_faction = defaultdict(list)
        for key, (chinese, english) in curated.items():
            source_mod, faction, sector = key
            self.assertIn(sector, refresh.SECTOR_ORDER)
            self.assertLessEqual(len(chinese), 10)
            self.assertLessEqual(len(english), 64)
            self.assertNotIn("\t", chinese)
            self.assertNotIn("\n", english)
            by_faction[(source_mod, faction)].append((chinese, english))

        self.assertEqual(68, len(by_faction))
        for faction, names in by_faction.items():
            self.assertEqual(9, len(names), faction)
            segments = [chinese[:2] for chinese, _ in names]
            self.assertEqual(9, len(set(segments)), f"重复中文品牌前缀: {faction} {segments}")
            english_brands = [english.split()[0].lower() for _, english in names]
            self.assertEqual(
                9,
                len(set(english_brands)),
                f"重复英文品牌首词: {faction} {english_brands}",
            )

    def test_names_follow_interstellar_corporate_style(self) -> None:
        """终审名称必须是星区级企业，而不是裸短名、地方作坊或地面零售店。"""

        curated = refresh.load_curated_names()
        forbidden_tail = re.compile(
            r"(?:合作社|公社|工坊|诊所|医院|农庄|食品社|食品行|机械厂|造船厂|"
            r"冶炼厂|电站|矿场|服务社|家居|百货|零售|商贸|供应|消费|生活)$"
        )
        consumer_forbidden = re.compile(
            r"消费品|收藏品|奢侈品|生活集团|工艺集团|味业集团|家居|百货|零售|"
            r"商贸|供应|消费科技|生活科技|家庭科技|消费系统|生活用品|日用品"
        )
        consumer_forms = (
            "集团",
            "实业",
            "控股",
            "国际",
            "股份",
            "实业集团",
            "控股集团",
            "国际集团",
        )
        fleet_forms = (
            "航务",
            "勤务",
            "服务",
            "保障",
            "船员服务",
            "兵员服务",
            "人员服务",
            "舰队服务",
            "佣兵服务",
            "海事",
            "船务",
        )
        medical_forms = (
            "生物医药",
            "医药科技",
            "生命科学",
            "生物科技",
            "生物",
            "医药",
        )
        advanced_forms = (
            "先进材料",
            "精密材料",
            "材料科技",
            "材料工业",
            "材料系统",
            "材料工程",
            "工业材料",
            "精密系统",
            "精密部件",
            "精密制造",
            "精密工业",
            "精密工程",
            "精密光学",
            "标准部件",
        )
        by_faction: dict[tuple[str, str], list[tuple[str, str]]] = defaultdict(list)
        for (source_mod, faction, sector), (chinese, _english) in curated.items():
            self.assertGreaterEqual(
                len(chinese), 4, f"公司名过短，像项目代号: {source_mod}/{faction}/{sector} {chinese}"
            )
            self.assertIsNone(
                forbidden_tail.search(chinese),
                f"仍含小机构或地面渠道尾部: {source_mod}/{faction}/{sector} {chinese}",
            )
            if sector == "consumer_goods":
                self.assertTrue(
                    chinese.endswith(consumer_forms),
                    f"消费行业须使用真实公司形态: {source_mod}/{faction} {chinese}",
                )
                self.assertIsNone(
                    consumer_forbidden.search(chinese),
                    f"消费行业禁止品类伪后缀或地面渠道词: {source_mod}/{faction} {chinese}",
                )
            if sector == "fleet_services":
                self.assertTrue(
                    chinese.endswith(fleet_forms),
                    f"舰队勤务锚定船员与陆战队员，不得写成普通物流: {source_mod}/{faction} {chinese}",
                )
            if sector == "medical_sciences":
                self.assertTrue(
                    chinese.endswith(medical_forms),
                    f"医药生科锚定药品、器官与研究，不得写成诊疗机构: {source_mod}/{faction} {chinese}",
                )
            if sector == "advanced_materials":
                self.assertTrue(
                    chinese.endswith(advanced_forms),
                    f"先进材料锚定高端零部件与精密制造: {source_mod}/{faction} {chinese}",
                )
            by_faction[(source_mod, faction)].append((chinese, _english))

        for faction, names in by_faction.items():
            group_count = sum(1 for chinese, _ in names if chinese.endswith("集团"))
            self.assertLessEqual(
                group_count,
                3,
                f"集团后缀过度统一: {faction} ({group_count}/9)",
            )
            distinct_tails = {chinese[-2:] for chinese, _ in names}
            self.assertGreaterEqual(
                len(distinct_tails),
                3,
                f"企业尾部过于单一: {faction} {sorted(distinct_tails)}",
            )

    def test_repository_catalogs_match_hand_curated_table(self) -> None:
        curated = refresh.load_curated_names()
        files = [refresh.CATALOG_FILES[0]] + sorted(refresh.CATALOG_FRAGMENT_DIR.glob("*.csv"))
        expected, total, curated_count = refresh.generate_rows(files, curated)

        self.assertEqual(612, total)
        self.assertEqual(612, curated_count)
        for path, rows in expected.items():
            self.assertEqual(rows, refresh.read_catalog_rows(path), str(path))
            self.assertTrue(
                all(row["ProfileId"].startswith("company.sector.") for row in rows),
                f"legacy wide-category rows still present: {path}",
            )

    def test_ticker_allocation_is_deterministic_and_skips_reserved_codes(self) -> None:
        used = set(refresh.RESERVED_TICKERS)
        first = refresh.allocate_ticker("Lonekeep Living", used)
        used.add(first)
        second = refresh.allocate_ticker("Lonekeep Living", used)

        self.assertEqual(first, refresh.allocate_ticker("Lonekeep Living", set(refresh.RESERVED_TICKERS)))
        self.assertRegex(first, r"^[A-Z]{3}$")
        self.assertNotIn(first, refresh.RESERVED_TICKERS)
        self.assertRegex(second, r"^[A-Z]{3}$")
        self.assertNotEqual(first, second)
        self.assertNotIn(second, refresh.RESERVED_TICKERS)

    def test_regenerating_preserves_tickers_for_unchanged_brands(self) -> None:
        """只改一批品牌名时，其余行业的已发布 Ticker 必须保持不动。"""

        legacy = {
            "CompanyId": "company.v1.legacy",
            "ProfileId": "company.civil",
            "SourceModId": "SampleMod",
            "FactionId": "sample",
            "CategoryId": "civil",
            "ChineseName": "样本文娱",
            "EnglishName": "Sample Civil",
            "Ticker": "SAM",
            "CatalogSource": "MANUAL",
            "RuntimeState": "ACTIVE",
        }
        curated = {
            ("SampleMod", "sample", sector): (f"样本{sector[:2]}", f"Brand {sector}")
            for sector in refresh.SECTOR_ORDER
        }
        with TemporaryDirectory() as temporary:
            catalog = Path(temporary) / "sample.csv"
            refresh.write_rows(catalog, [legacy])
            baseline_rows, _, _ = refresh.generate_rows([catalog], curated)
            refresh.write_rows(catalog, baseline_rows[catalog])
            baseline_tickers = {
                row["ProfileId"]: row["Ticker"] for row in baseline_rows[catalog]
            }

            curated[("SampleMod", "sample", "food_production")] = (
                "样本新名",
                "Renamed Provisions",
            )
            changed_rows, _, _ = refresh.generate_rows([catalog], curated)
            changed_by_profile = {
                row["ProfileId"]: row for row in changed_rows[catalog]
            }

        self.assertEqual(
            changed_by_profile["company.sector.sample.food_production"]["Ticker"],
            "REN",
        )
        for sector in refresh.SECTOR_ORDER:
            profile = f"company.sector.sample.{sector}"
            if sector == "food_production":
                self.assertNotEqual(
                    baseline_tickers[profile], changed_by_profile[profile]["Ticker"]
                )
            else:
                self.assertEqual(
                    baseline_tickers[profile], changed_by_profile[profile]["Ticker"]
                )


if __name__ == "__main__":
    unittest.main()
