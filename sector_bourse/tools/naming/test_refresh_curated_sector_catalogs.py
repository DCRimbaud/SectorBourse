"""人工固定公司目录的定向测试。"""

from __future__ import annotations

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

    def test_repository_catalogs_match_hand_curated_table(self) -> None:
        curated = refresh.load_curated_names()
        files = [refresh.CATALOG_FILES[0]] + sorted(refresh.CATALOG_FRAGMENT_DIR.glob("*.csv"))
        expected, total, curated_count = refresh.generate_rows(files, curated)

        self.assertEqual(952, total)
        self.assertEqual(612, curated_count)
        for path, rows in expected.items():
            self.assertEqual(rows, refresh.read_catalog_rows(path), str(path))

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
