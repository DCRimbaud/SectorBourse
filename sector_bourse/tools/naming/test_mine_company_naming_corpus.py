"""离线公司命名词库候选提取工具的定向测试。"""

from __future__ import annotations

import csv
import tempfile
import unittest
from pathlib import Path

import mine_company_naming_corpus as miner


class CompanyNamingCorpusTest(unittest.TestCase):
    """验证品牌词干剥离、Mod 背景读取和主题弱标签聚合。"""

    def test_extract_brand_stem_strips_form_and_category_descriptor(self) -> None:
        forms = miner._load_forms(
            Path(__file__).parent / "fixtures" / "company_forms.tsv"
        )
        zh, en = miner.extract_brand_stem(
            "羽巢民生合作社",
            "Feathernest Provisions Cooperative",
            "civil",
            forms[0],
            forms[1],
        )
        self.assertEqual("羽巢", zh)
        self.assertEqual("Feathernest", en)

    def test_ascii_boundary_matches_cjk_neighbors_but_not_inflections(self) -> None:
        self.assertTrue(miner._matches_alias("次-德尔塔ai领域", "ai"))
        self.assertFalse(miner._matches_alias("revolutionary", "revolution"))

    def test_aggregate_candidates_reads_mod_background_themes(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            catalog_root = root / "catalog"
            fragment_dir = catalog_root / "company_catalog.d"
            fragment_dir.mkdir(parents=True)
            header = [
                "CompanyId",
                "ProfileId",
                "SourceModId",
                "FactionId",
                "CategoryId",
                "ChineseName",
                "EnglishName",
                "Ticker",
                "CatalogSource",
                "RuntimeState",
            ]
            with (fragment_dir / "TestMod.csv").open(
                "w", encoding="utf-8", newline=""
            ) as handle:
                writer = csv.writer(handle)
                writer.writerow(header)
                writer.writerow(
                    [
                        "company.test.1",
                        "company.test.civil",
                        "TestMod",
                        "test_faction",
                        "civil",
                        "羽巢民生合作社",
                        "Feathernest Provisions Cooperative",
                        "FNC",
                        "MANUAL",
                        "PUBLIC",
                    ]
                )
            mod_dir = root / "mods" / "TestMod"
            strings_dir = mod_dir / "data" / "strings"
            strings_dir.mkdir(parents=True)
            (mod_dir / "mod_info.json").write_text(
                '{"id":"TestMod","name":"Test Mod"}', encoding="utf-8"
            )
            (strings_dir / "descriptions.csv").write_text(
                "id,type,text1,text2,text3,text4,text5\n"
                'test_faction,FACTION,采矿与重工业集团，提供民生服务。,,,,',
                encoding="utf-8",
            )
            forms_path = Path(__file__).parent / "fixtures" / "company_forms.tsv"
            form_zh, form_en = miner._load_forms(forms_path)
            aliases = [
                ("mining", "采矿"),
                ("heavy_industry", "重工业"),
                ("services", "服务"),
            ]
            rows = miner._read_catalog_rows(catalog_root)
            candidates = miner.aggregate_candidates(
                rows,
                form_zh,
                form_en,
                root / "mods",
                aliases,
            )
            self.assertEqual(1, len(candidates))
            candidate = candidates[0]
            self.assertEqual("羽巢", candidate.zh)
            self.assertEqual("Feathernest", candidate.en)
            self.assertEqual({"mining", "heavy_industry", "services"}, candidate.themes)


if __name__ == "__main__":
    unittest.main()
