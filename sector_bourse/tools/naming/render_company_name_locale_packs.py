#!/usr/bin/env python3
"""把公司目录渲染为现有 i18n 语言包分片。

`zh-Hans` 与 `en-US` 直接取公司目录的固定列；未来新增语言在 `i18n/catalog.json`
声明 locale 后，在 `tools/naming/locales/<locale>/company-names.tsv` 提供
`CompanyId\tLocalizedName` 全量翻译，也可用 `--init-locale` 从英文或中文目录生成待译模板。
脚本只写各语言目录下的 `company-names.json` 并补齐对应 manifest 的片段声明，
不修改公司 ID、排序、Ticker、目录 CSV 或业务数据。
"""

from __future__ import annotations

import argparse
import csv
import json
from pathlib import Path
from typing import Dict, Iterable

REPO_ROOT = Path(__file__).resolve().parents[2]
CATALOG_ROOT = REPO_ROOT / "mod" / "sector_bourse" / "data" / "config" / "sector_bourse"
I18N_ROOT = REPO_ROOT / "src" / "main" / "resources" / "data" / "config" / "sector_bourse" / "i18n"
TRANSLATION_ROOT = REPO_ROOT / "tools" / "naming" / "locales"


def load_catalog_names() -> Dict[str, tuple[str, str]]:
    names: Dict[str, tuple[str, str]] = {}
    paths = [CATALOG_ROOT / "company_catalog.csv", *sorted((CATALOG_ROOT / "company_catalog.d").glob("*.csv"))]
    for path in paths:
        with path.open(encoding="utf-8-sig", newline="") as handle:
            for row in csv.DictReader(handle):
                company_id = row["CompanyId"].strip()
                if company_id in names:
                    raise ValueError(f"duplicate company id {company_id}")
                names[company_id] = (row["ChineseName"].strip(), row["EnglishName"].strip())
    if not names:
        raise ValueError("company catalog is empty")
    return names


def load_translated_names(locale: str, expected: set[str]) -> Dict[str, str]:
    path = TRANSLATION_ROOT / locale / "company-names.tsv"
    if not path.exists():
        raise FileNotFoundError(f"missing company name translation pack: {path}")
    names: Dict[str, str] = {}
    with path.open(encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        if reader.fieldnames != ["CompanyId", "LocalizedName"]:
            raise ValueError(f"invalid locale pack header: {path}")
        for row in reader:
            company_id = row["CompanyId"].strip()
            name = row["LocalizedName"].strip()
            if not company_id or not name:
                raise ValueError(f"blank locale pack entry in {path}")
            if company_id in names:
                raise ValueError(f"duplicate locale pack company id {company_id}")
            names[company_id] = name
    if set(names) != expected:
        missing = sorted(expected - set(names))[:8]
        extra = sorted(set(names) - expected)[:8]
        raise ValueError(f"locale pack coverage mismatch for {locale}: missing={missing} extra={extra}")
    return names


def render_locale(
    locale: str, names: Dict[str, str], max_length: int, source_revision: str
) -> str:
    messages = {
        f"sxb.company.name.{company_id}": {"text": name, "maxLength": max_length}
        for company_id, name in sorted(names.items())
    }
    payload = {
        "schema": "sector_bourse.i18n.v1",
        "locale": locale,
        "sourceRevision": source_revision,
        "fallbackLocale": "en-US",
        "messages": messages,
    }
    return json.dumps(payload, ensure_ascii=False, indent=2) + "\n"


def manifest_path_for(locale: str) -> Path:
    """返回 locale 对应运行期 manifest 路径；保持与加载器同一目录约定。"""

    return I18N_ROOT / locale / "manifest.json"


def ensure_manifest_fragment(locale: str) -> None:
    """确保非检查模式写出的公司名分片会被运行期加载器实际加载。"""

    path = manifest_path_for(locale)
    manifest = json.loads(path.read_text(encoding="utf-8"))
    fragments = manifest.get("fragments")
    if not isinstance(fragments, list):
        raise ValueError(f"invalid manifest fragments: {path}")
    if "company-names.json" in fragments:
        return
    fragments.append("company-names.json")
    path.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
        newline="\n",
    )


def check_manifest_fragment(locale: str) -> None:
    """检查 manifest 是否声明公司名分片，避免生成文件存在但运行期不加载。"""

    path = manifest_path_for(locale)
    manifest = json.loads(path.read_text(encoding="utf-8"))
    fragments = manifest.get("fragments")
    if not isinstance(fragments, list) or "company-names.json" not in fragments:
        raise SystemExit(f"manifest missing company-names.json fragment: {path}")


def initialize_locale_template(locale: str, seed_locale: str) -> Path:
    """为已声明的新 locale 创建完整 CompanyId 翻译模板，避免漏公司或手抄 ID。"""

    catalog_config = json.loads((I18N_ROOT / "catalog.json").read_text(encoding="utf-8"))
    if locale not in catalog_config.get("locales", []):
        raise SystemExit(f"locale must be added to i18n/catalog.json first: {locale}")
    if locale in ("zh-Hans", "en-US"):
        raise SystemExit("zh-Hans and en-US are generated directly from company_catalog")
    path = TRANSLATION_ROOT / locale / "company-names.tsv"
    if path.exists():
        raise SystemExit(f"translation template already exists: {path}")
    catalog = load_catalog_names()
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.writer(handle, delimiter="\t", lineterminator="\n")
        writer.writerow(["CompanyId", "LocalizedName"])
        for company_id, values in sorted(catalog.items()):
            seed = values[1] if seed_locale == "en-US" else values[0]
            writer.writerow([company_id, seed])
    return path


def expected_fragments() -> Iterable[tuple[Path, str]]:
    catalog = load_catalog_names()
    ids = set(catalog)
    catalog_config = json.loads((I18N_ROOT / "catalog.json").read_text(encoding="utf-8"))
    for locale in catalog_config["locales"]:
        manifest = json.loads(
            manifest_path_for(locale).read_text(encoding="utf-8")
        )
        source_revision = manifest.get("sourceRevision")
        if not isinstance(source_revision, str) or not source_revision.startswith(
            "content:"
        ):
            raise ValueError(f"invalid manifest sourceRevision for {locale}")
        if locale == "zh-Hans":
            names = {company_id: values[0] for company_id, values in catalog.items()}
            max_length = 10
        elif locale == "en-US":
            names = {company_id: values[1] for company_id, values in catalog.items()}
            max_length = 64
        else:
            names = load_translated_names(locale, ids)
            max_length = 128
        yield I18N_ROOT / locale / "company-names.json", render_locale(
            locale, names, max_length, source_revision
        )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_mutually_exclusive_group()
    actions.add_argument("--check", action="store_true")
    actions.add_argument(
        "--init-locale",
        metavar="LOCALE",
        help="从公司目录生成待翻译的 company-names.tsv 模板",
    )
    parser.add_argument(
        "--seed",
        choices=("en-US", "zh-Hans"),
        default="en-US",
        help="初始化翻译模板时使用的参考语言，默认英文",
    )
    args = parser.parse_args()
    if args.init_locale:
        path = initialize_locale_template(args.init_locale, args.seed)
        print(f"created translation template {path}; translate values then run without --init-locale")
        return 0
    fragments = list(expected_fragments())
    for path, expected in fragments:
        locale = path.parent.name
        if args.check:
            if not path.exists() or path.read_text(encoding="utf-8") != expected:
                raise SystemExit(f"stale company name locale pack: {path}")
            check_manifest_fragment(locale)
        else:
            path.write_text(expected, encoding="utf-8", newline="\n")
            ensure_manifest_fragment(locale)
            print(f"written {path}")
    if args.check:
        print(f"checked {len(fragments)} company name locale packs")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
