#!/usr/bin/env python3
"""初始化新语言包，并把公司目录渲染为现有 i18n 语言包分片。

`zh-Hans` 与 `en-US` 直接取公司目录的固定列；未来新增语言在 `i18n/catalog.json`
声明 locale 后，在 `tools/naming/locales/<locale>/company-names.tsv` 提供
`CompanyId\tLocalizedName` 全量翻译，也可用 `--init-locale` 从英文或中文目录生成待译模板。
`--bootstrap-locale` 会一次生成语言目录、注册清单、元数据模板和公司名翻译表，
避免新增语言时手工复制多份文件或漏掉任一注册入口。
常规渲染只写各语言目录下的 `company-names.json` 并补齐对应 manifest 的片段声明；
初始化模式额外写出新语言骨架。两种模式都不修改公司 ID、排序、Ticker、目录 CSV 或业务数据。
"""

from __future__ import annotations

import argparse
import copy
import csv
import io
import json
import os
import re
import tempfile
from pathlib import Path
from typing import Dict, Iterable

REPO_ROOT = Path(__file__).resolve().parents[2]
CATALOG_ROOT = REPO_ROOT / "mod" / "sector_bourse" / "data" / "config" / "sector_bourse"
I18N_ROOT = REPO_ROOT / "src" / "main" / "resources" / "data" / "config" / "sector_bourse" / "i18n"
TRANSLATION_ROOT = REPO_ROOT / "tools" / "naming" / "locales"
MOD_METADATA_LOCALES_ROOT = REPO_ROOT / "mod" / "metadata" / "locales"

UI_FRAGMENTS = ("common.json", "ui.json", "errors.json")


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


def canonical_locale_or_none(value: str) -> str | None:
    """按构建校验器同一规则规范化 locale，拒绝宽松别名而不是静默改名。"""

    if not value or value.strip() != value:
        return None
    parts = value.split("-")
    language = parts[0].lower()
    if not re.fullmatch(r"[a-z]{2,8}", language):
        return None
    if language == "en" and len(parts) == 1:
        return "en-US"
    if language == "zh":
        if len(parts) == 1:
            return "zh-Hans"
        if len(parts) == 2 and parts[1].lower() in ("cn", "hans"):
            return "zh-Hans"
    normalized = language
    for part in parts[1:]:
        if not re.fullmatch(r"[A-Za-z0-9]{1,8}", part):
            return None
        normalized += "-"
        if len(part) == 4 and re.fullmatch(r"[A-Za-z]+", part):
            normalized += part[:1].upper() + part[1:].lower()
        else:
            normalized += part.upper()
    return normalized


def render_translation_template(seed_locale: str) -> str:
    """为全部当前公司编号生成待译表，编号由目录派生而不允许人工手抄。"""

    catalog = load_catalog_names()
    buffer = io.StringIO()
    writer = csv.writer(buffer, delimiter="\t", lineterminator="\n")
    writer.writerow(["CompanyId", "LocalizedName"])
    for company_id, values in sorted(catalog.items()):
        seed = values[1] if seed_locale == "en-US" else values[0]
        writer.writerow([company_id, seed])
    return buffer.getvalue()


def write_text_atomic(path: Path, content: str) -> None:
    """先写同目录临时文件再替换，避免失败时留下半截 JSON 或翻译表。"""

    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = tempfile.NamedTemporaryFile(
        mode="w",
        encoding="utf-8",
        newline="\n",
        dir=str(path.parent),
        prefix=path.name + ".",
        suffix=".tmp",
        delete=False,
    )
    temporary_path = Path(temporary.name)
    try:
        with temporary:
            temporary.write(content)
        os.replace(temporary_path, path)
    finally:
        temporary_path.unlink(missing_ok=True)


def clone_locale_json(source: Path, locale: str) -> str:
    """复制 canonical 分片并只替换 locale 标识，保留键、参数与修订号。"""

    payload = json.loads(source.read_text(encoding="utf-8"))
    if not isinstance(payload, dict):
        raise ValueError(f"locale JSON must be an object: {source}")
    payload["locale"] = locale
    return json.dumps(payload, ensure_ascii=False, indent=2) + "\n"


def bootstrap_locale_pack(locale: str, seed_locale: str) -> list[Path]:
    """创建可立即构建的新语言骨架，所有写入在 prereq 校验通过后才发生。"""

    if canonical_locale_or_none(locale) != locale:
        raise ValueError(f"locale must use a canonical tag: {locale}")
    if locale in ("en-US", "zh-Hans"):
        raise ValueError(f"locale is already maintained by the project: {locale}")

    catalog_path = I18N_ROOT / "catalog.json"
    catalog_config = json.loads(catalog_path.read_text(encoding="utf-8"))
    if not isinstance(catalog_config, dict):
        raise ValueError(f"invalid locale catalog: {catalog_path}")
    locales = catalog_config.get("locales")
    if not isinstance(locales, list):
        raise ValueError(f"invalid locale catalog: {catalog_path}")
    if locale in locales:
        raise ValueError(f"locale is already registered: {locale}")

    locale_dir = I18N_ROOT / locale
    metadata_path = MOD_METADATA_LOCALES_ROOT / f"{locale}.json"
    template_path = TRANSLATION_ROOT / locale / "company-names.tsv"
    for path in (locale_dir, metadata_path, template_path):
        if path.exists():
            raise ValueError(f"refusing to overwrite existing locale artifact: {path}")

    canonical_dir = I18N_ROOT / "en-US"
    manifest_path = canonical_dir / "manifest.json"
    metadata_seed_path = MOD_METADATA_LOCALES_ROOT / "en-US.json"
    for path in (canonical_dir, manifest_path, metadata_seed_path):
        if not path.exists():
            raise FileNotFoundError(f"missing canonical locale template: {path}")

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if not isinstance(manifest, dict) or not isinstance(manifest.get("sourceRevision"), str):
        raise ValueError(f"invalid canonical manifest: {manifest_path}")
    fragments = manifest.get("fragments")
    if not isinstance(fragments, list) or not set(fragments).issuperset(
        set(UI_FRAGMENTS) | {"company-names.json"}
    ):
        raise ValueError(f"canonical manifest lacks required fragments: {manifest_path}")

    metadata = json.loads(metadata_seed_path.read_text(encoding="utf-8"))
    if not isinstance(metadata, dict):
        raise ValueError(f"locale metadata must be an object: {metadata_seed_path}")

    catalog_names = load_catalog_names()
    if seed_locale == "en-US":
        seed_names = {company_id: values[1] for company_id, values in catalog_names.items()}
    else:
        seed_names = {company_id: values[0] for company_id, values in catalog_names.items()}

    pending: list[tuple[Path, str]] = []
    pending.append(
        (
            locale_dir / "manifest.json",
            clone_locale_json(manifest_path, locale),
        )
    )
    for fragment in UI_FRAGMENTS:
        source = canonical_dir / fragment
        if not source.is_file():
            raise FileNotFoundError(f"missing canonical locale fragment: {source}")
        pending.append((locale_dir / fragment, clone_locale_json(source, locale)))
    pending.append(
        (
            locale_dir / "company-names.json",
            render_locale(locale, seed_names, 128, manifest["sourceRevision"]),
        )
    )
    pending.append(
        (
            metadata_path,
            json.dumps(copy.deepcopy(metadata), ensure_ascii=False, indent=2) + "\n",
        )
    )
    pending.append((template_path, render_translation_template(seed_locale)))

    updated_catalog = copy.deepcopy(catalog_config)
    updated_catalog["locales"] = [*locales, locale]
    pending_catalog = catalog_path

    created_files: list[Path] = []
    created_dirs: list[Path] = []
    try:
        for directory in (
            locale_dir,
            template_path.parent,
            metadata_path.parent,
        ):
            missing: list[Path] = []
            cursor = directory
            while not cursor.exists():
                missing.append(cursor)
                cursor = cursor.parent
            directory.mkdir(parents=True, exist_ok=True)
            created_dirs.extend(reversed(missing))
        for path, content in pending:
            write_text_atomic(path, content)
            created_files.append(path)
        write_text_atomic(
            pending_catalog,
            json.dumps(updated_catalog, ensure_ascii=False, indent=2) + "\n",
        )
    except Exception:
        for path in reversed(created_files):
            path.unlink(missing_ok=True)
        for directory in reversed(created_dirs):
            try:
                directory.rmdir()
            except OSError:
                pass
        raise

    return [path for path, _ in pending]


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
    write_text_atomic(path, render_translation_template(seed_locale))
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
    actions.add_argument(
        "--bootstrap-locale",
        metavar="LOCALE",
        help="一次生成新语言目录、注册清单、元数据模板与公司名翻译表",
    )
    parser.add_argument(
        "--seed",
        choices=("en-US", "zh-Hans"),
        default="en-US",
        help="初始化翻译模板时使用的参考语言，默认英文",
    )
    args = parser.parse_args()
    if args.bootstrap_locale:
        try:
            created = bootstrap_locale_pack(args.bootstrap_locale, args.seed)
        except (OSError, ValueError) as exc:
            raise SystemExit(str(exc)) from exc
        for path in created:
            print(f"created {path}")
        print(
            f"registered {args.bootstrap_locale}; translate the seeded files, "
            "then run this script without --bootstrap-locale"
        )
        return 0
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
