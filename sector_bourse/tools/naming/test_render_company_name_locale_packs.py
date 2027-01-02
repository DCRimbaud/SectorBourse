"""公司名语言包生成脚本的离线门禁。"""

from __future__ import annotations

import csv
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import render_company_name_locale_packs as locale_packs


class RenderCompanyNameLocalePacksTest(unittest.TestCase):
    """验证新语言模板、manifest 补齐与固定公司名渲染不依赖手抄编号。"""

    def _write_catalog(self, root: Path) -> None:
        catalog_root = root / "company_catalog"
        fragment_root = catalog_root / "company_catalog.d"
        fragment_root.mkdir(parents=True)
        with (catalog_root / "company_catalog.csv").open(
            "w", encoding="utf-8", newline=""
        ) as handle:
            writer = csv.writer(handle)
            writer.writerow(
                [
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
            )
            writer.writerow(
                [
                    "company.v1.alpha",
                    "company.sector.alpha.heavy_industry",
                    "SampleMod",
                    "alpha",
                    "industry",
                    "甲方工业",
                    "Alpha Industries",
                    "AAA",
                    "CURATED_DEFAULT",
                    "DORMANT",
                ]
            )
            writer.writerow(
                [
                    "company.v1.beta",
                    "company.sector.beta.food_production",
                    "SampleMod",
                    "beta",
                    "civil",
                    "乙方农产",
                    "Beta Agrifoods",
                    "BBB",
                    "CURATED_DEFAULT",
                    "DORMANT",
                ]
            )

    def test_init_locale_creates_complete_tsv_and_manifest_marks_fragment(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            catalog_root = root / "company_catalog"
            i18n_root = root / "i18n"
            locale_root = root / "translations"
            self._write_catalog(root)
            (i18n_root / "fr-FR").mkdir(parents=True)
            (i18n_root / "catalog.json").write_text(
                json.dumps(
                    {
                        "schema": "sector_bourse.i18n.catalog.v1",
                        "fallbackLocale": "en-US",
                        "locales": ["en-US", "zh-Hans", "fr-FR"],
                    }
                ),
                encoding="utf-8",
            )
            manifest_path = i18n_root / "fr-FR" / "manifest.json"
            manifest_path.write_text(
                json.dumps(
                    {
                        "schema": "sector_bourse.i18n.manifest.v1",
                        "locale": "fr-FR",
                        "sourceRevision": "content:test",
                        "fallbackLocale": "en-US",
                        "fragments": ["common.json", "ui.json", "errors.json"],
                    }
                ),
                encoding="utf-8",
            )
            with mock.patch.object(locale_packs, "CATALOG_ROOT", catalog_root), mock.patch.object(
                locale_packs, "I18N_ROOT", i18n_root
            ), mock.patch.object(locale_packs, "TRANSLATION_ROOT", locale_root):
                template = locale_packs.initialize_locale_template("fr-FR", "en-US")
                with template.open(encoding="utf-8", newline="") as handle:
                    rows = list(csv.DictReader(handle, delimiter="\t"))
                self.assertEqual(
                    rows,
                    [
                        {
                            "CompanyId": "company.v1.alpha",
                            "LocalizedName": "Alpha Industries",
                        },
                        {
                            "CompanyId": "company.v1.beta",
                            "LocalizedName": "Beta Agrifoods",
                        },
                    ],
                )
                locale_packs.ensure_manifest_fragment("fr-FR")
                locale_packs.check_manifest_fragment("fr-FR")

            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            self.assertEqual(
                manifest["fragments"],
                ["common.json", "ui.json", "errors.json", "company-names.json"],
            )

    def test_render_locale_keeps_manifest_revision_and_all_company_keys(self) -> None:
        rendered = locale_packs.render_locale(
            "fr-FR",
            {"company.v1.alpha": "Industries Alpha"},
            128,
            "content:test",
        )
        payload = json.loads(rendered)
        self.assertEqual("content:test", payload["sourceRevision"])
        self.assertEqual(
            "Industries Alpha",
            payload["messages"]["sxb.company.name.company.v1.alpha"]["text"],
        )


if __name__ == "__main__":
    unittest.main()
