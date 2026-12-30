#!/usr/bin/env python3
"""从人工公司目录和已安装 Mod 势力背景中提取候选命名词根。

职责：
  读取仓库内全部人工公司目录分片，剥离组织后缀与行业描述词，得到中英文对齐的品牌词干；
  在提供 `--mods-root` 时读取对应 Mod 的势力描述并按现有主题别名提取弱标签，输出按出现
  次数、类别与主题聚合的候选表，供人工筛选后写入命名 TSV 词库。

边界：
  只读仓库文本和本机 Mod 文件，不启动游戏、不修改正式存档、不自动改写生产词库。不同
  Mod 目录中缺少描述或解析失败时保留该行但标注空背景，不猜测势力背景。

失败语义：
  必需路径缺失、固定表头不符或输出路径不可写时明确失败；候选表不能替代人工语感审查。
"""

from __future__ import annotations

import argparse
import csv
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, Iterable, List, Mapping, Sequence, Set, Tuple


REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_CATALOG_ROOT = (
    REPO_ROOT / "mod" / "sector_bourse" / "data" / "config" / "sector_bourse"
)
DEFAULT_NAMING_ROOT = (
    REPO_ROOT / "rust" / "crates" / "sxb-application" / "data" / "company_naming"
)

# 人工目录里常见的行业描述词放在组织后缀之前。这里只用于“候选提取”而不是运行时匹配，
# 因此允许持续按实际人工目录补充；若剥离后少于两个中文字符，则保留上一轮结果。
ZH_CATEGORY_DESCRIPTORS: Mapping[str, Sequence[str]] = {
    "civil": (
        "民生供给",
        "民生供应",
        "生活供应",
        "民政",
        "生资",
        "民生",
        "生活",
        "消费",
        "供应",
        "商贸",
        "民用",
        "农粮",
        "丰收",
        "市场",
    ),
    "resources": (
        "资源开发",
        "工业服务",
        "资源",
        "材料",
        "采掘",
        "矿业",
        "燃料",
        "能源",
        "采办",
        "回收",
        "打捞",
    ),
    "industry": (
        "精密制造",
        "轨道工坊",
        "船工",
        "船具",
        "船台",
        "船坞",
        "工业",
        "重工",
        "系统",
        "精密",
        "防务",
        "军械",
        "制造",
        "锻造",
        "工造",
        "航电",
        "动力",
        "轨道",
        "修复",
        "回收",
        "承包",
        "安全",
        "围控",
    ),
    "medical_research": (
        "生命科学",
        "高端医疗",
        "野战医疗",
        "野战",
        "生医",
        "医疗",
        "生物",
        "研究",
        "医务",
        "医院",
        "医护",
        "健康",
        "药研",
    ),
    "frontier": (
        "远洋开拓",
        "深空探索",
        "新业",
        "探索",
        "开拓",
        "拓殖",
        "殖民",
        "开发",
        "远洋",
        "深空",
        "外域",
        "归复",
    ),
}

EN_CATEGORY_DESCRIPTORS: Mapping[str, Sequence[str]] = {
    "civil": (
        "provisions",
        "provisioning",
        "living",
        "consumer",
        "civil",
        "supply",
        "supplies",
        "exchange",
        "harvest",
        "agricultural",
        "fisheries",
        "aquaculture",
        "miners",
        "market",
    ),
    "resources": (
        "materials",
        "resources",
        "mining",
        "extraction",
        "salvage",
        "recovery",
        "fuels",
        "fuel",
        "energy",
        "procurement",
        "industrial services",
    ),
    "industry": (
        "heavy industries",
        "industrial systems",
        "industrial",
        "industries",
        "systems",
        "heavy systems",
        "heavy",
        "defense",
        "security",
        "ordnance",
        "precision",
        "fabrication",
        "manufacturing",
        "avionics",
        "dynamics",
        "shipwrights",
        "shipyard",
        "shipyards",
        "slipways",
        "works",
        "restoration",
        "recovery",
        "contracting",
        "containment",
        "rail",
        "orbital",
    ),
    "medical_research": (
        "life sciences",
        "medical systems",
        "medical",
        "biomedical",
        "bioscience",
        "biosystems",
        "research",
        "hospital",
        "infirmary",
        "clinic",
        "health",
        "care",
    ),
    "frontier": (
        "deep space",
        "ventures",
        "exploration",
        "explorations",
        "colonies",
        "colonization",
        "development",
        "frontier",
        "oceanic frontier",
        "outposts",
    ),
}


@dataclass
class CandidateStem:
    """一个中英文对齐候选词根的聚合统计。"""

    zh: str
    en: str
    count: int = 0
    categories: Set[str] = field(default_factory=set)
    themes: Set[str] = field(default_factory=set)
    examples: List[str] = field(default_factory=list)
    sources: Set[str] = field(default_factory=set)


def _read_catalog_rows(catalog_root: Path) -> List[Dict[str, str]]:
    """读取基础目录及全部分片；固定表头缺失时立即失败。"""

    if not catalog_root.is_dir():
        raise ValueError(f"catalog root does not exist: {catalog_root}")
    files = [catalog_root / "company_catalog.csv"]
    fragment_dir = catalog_root / "company_catalog.d"
    if fragment_dir.is_dir():
        files.extend(sorted(fragment_dir.glob("*.csv")))
    required = {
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
    }
    rows: List[Dict[str, str]] = []
    seen_paths: Set[Path] = set()
    for path in files:
        resolved = path.resolve()
        if resolved in seen_paths:
            continue
        seen_paths.add(resolved)
        if not path.is_file():
            if path.name == "company_catalog.csv":
                continue
            raise ValueError(f"catalog fragment does not exist: {path}")
        with path.open("r", encoding="utf-8-sig", newline="") as handle:
            reader = csv.DictReader(handle)
            if reader.fieldnames is None or set(reader.fieldnames) != required:
                raise ValueError(f"{path}: company catalog header mismatch")
            for row in reader:
                rows.append(dict(row))
    if not rows:
        raise ValueError(f"no company catalog rows found under {catalog_root}")
    return rows


def _load_forms(forms_path: Path) -> Tuple[List[str], List[str]]:
    """读取公司形式表并返回中英文后缀，长后缀优先剥离。"""

    zh: Set[str] = set()
    en: Set[str] = set()
    with forms_path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            zh_value = (row.get("ZhHans") or "").strip()
            en_value = (row.get("EnUS") or "").strip().lower()
            if zh_value:
                zh.add(zh_value)
            if en_value:
                en.add(en_value)
    return sorted(zh, key=len, reverse=True), sorted(en, key=len, reverse=True)


def _strip_zh_suffixes(value: str, suffixes: Iterable[str], keep_min: int = 2) -> str:
    """循环剥离命中后缀，且始终保留至少 `keep_min` 个中文字符。"""

    current = value.strip()
    ordered = sorted(set(suffixes), key=len, reverse=True)
    changed = True
    while changed:
        changed = False
        for suffix in ordered:
            if not suffix or not current.endswith(suffix):
                continue
            candidate = current[: -len(suffix)].strip()
            if len(candidate) >= keep_min:
                current = candidate
                changed = True
                break
    return current


def _strip_en_suffixes(value: str, suffixes: Iterable[str], keep_min: int = 1) -> str:
    """按词元后缀循环剥离英文描述词，不截断单词。"""

    words = [word for word in re.split(r"\s+", value.strip()) if word]
    ordered = sorted(
        {tuple(suffix.lower().split()) for suffix in suffixes if suffix.strip()},
        key=len,
        reverse=True,
    )
    changed = True
    while changed:
        changed = False
        lower_words = [word.lower() for word in words]
        for suffix_words in ordered:
            count = len(suffix_words)
            if count == 0 or len(words) - count < keep_min:
                continue
            if tuple(lower_words[-count:]) == suffix_words:
                words = words[:-count]
                changed = True
                break
    return " ".join(words)


def extract_brand_stem(
    chinese_name: str,
    english_name: str,
    category_id: str,
    form_zh: Sequence[str],
    form_en: Sequence[str],
) -> Tuple[str, str]:
    """从一条人工公司名提取尽量对齐的中英文品牌词干。"""

    zh_suffixes = list(form_zh) + list(ZH_CATEGORY_DESCRIPTORS.get(category_id, ()))
    en_suffixes = list(form_en) + list(EN_CATEGORY_DESCRIPTORS.get(category_id, ()))
    stem_zh = _strip_zh_suffixes(chinese_name, zh_suffixes)
    stem_en = _strip_en_suffixes(english_name, en_suffixes)
    return stem_zh, stem_en


def _mod_directories(mods_root: Path) -> Dict[str, Path]:
    """仅用 `mod_info.json` 的 id 字段建立 Mod 目录索引，避免解析整份 JSON5。"""

    result: Dict[str, Path] = {}
    if not mods_root.is_dir():
        return result
    id_pattern = re.compile(r'"id"\s*:\s*"([^"]+)"')
    for child in sorted(mods_root.iterdir()):
        info = child / "mod_info.json"
        if not info.is_file():
            continue
        try:
            source = info.read_text(encoding="utf-8-sig", errors="replace")
        except OSError:
            continue
        match = id_pattern.search(source)
        if match is not None:
            result.setdefault(match.group(1).strip(), child)
    return result


def _read_faction_metadata(
    mod_dir: Path | None, faction_id: str
) -> Tuple[str, str]:
    """尽力读取势力的显示名和背景文本，缺失时返回 `(faction_id, "")`。"""

    if mod_dir is None:
        return faction_id, ""
    display_name = ""
    parts: List[str] = []
    descriptions = mod_dir / "data" / "strings" / "descriptions.csv"
    if descriptions.is_file():
        try:
            with descriptions.open("r", encoding="utf-8-sig", newline="") as handle:
                reader = csv.reader(handle)
                for row in reader:
                    if (
                        len(row) >= 3
                        and row[0].strip() == faction_id
                        and row[1].strip() == "FACTION"
                    ):
                        parts.extend(value.strip() for value in row[2:7] if value.strip())
        except OSError:
            pass
    faction_file = mod_dir / "data" / "world" / "factions" / f"{faction_id}.faction"
    if faction_file.is_file():
        try:
            source = faction_file.read_text(encoding="utf-8-sig", errors="replace")
        except OSError:
            source = ""
        display_match = re.search(
            r'["\']?displayName["\']?\s*:\s*"((?:\\.|[^"\\])*)"',
            source,
        )
        if display_match is not None:
            display_name = display_match.group(1).replace(r"\"", '"').strip()
        description_match = re.search(
            r'["\']?description["\']?\s*:\s*"((?:\\.|[^"\\])*)"',
            source,
        )
        if description_match is not None:
            parts.append(
                description_match.group(1).replace(r"\"", '"').strip()
            )
    return display_name or faction_id, " ".join(part for part in parts if part)


def collect_faction_observations(
    rows: Sequence[Mapping[str, str]], mods_root: Path | None
) -> List[Dict[str, object]]:
    """按 `(SourceModId, FactionId)` 聚合人工目录，导出离线重放所需观察。"""

    mods = _mod_directories(mods_root) if mods_root is not None else {}
    grouped: Dict[Tuple[str, str], Dict[str, object]] = {}
    for row in rows:
        source_mod = row["SourceModId"].strip()
        faction = row["FactionId"].strip()
        key = (source_mod, faction)
        item = grouped.get(key)
        if item is None:
            display_name, description = _read_faction_metadata(
                mods.get(source_mod), faction
            )
            item = {
                "sourceModId": source_mod,
                "factionId": faction,
                "displayName": display_name,
                "description": description,
                "curatedNames": [],
            }
            grouped[key] = item
        names = item["curatedNames"]
        assert isinstance(names, list)
        names.append(
            {
                "categoryId": row["CategoryId"].strip(),
                "chineseName": row["ChineseName"].strip(),
                "englishName": row["EnglishName"].strip(),
            }
        )
    return [grouped[key] for key in sorted(grouped)]


def _load_theme_aliases(aliases_path: Path) -> List[Tuple[str, str]]:
    """读取主题别名表，返回 `(tag, alias)` 列表。"""

    result: List[Tuple[str, str]] = []
    with aliases_path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            tag = (row.get("Tag") or "").strip()
            alias = (row.get("Alias") or "").strip().lower()
            if tag and alias:
                result.append((tag, alias))
    return result


def _matches_alias(text: str, alias: str) -> bool:
    """复刻运行期的 ASCII 词边界语义，用于离线主题弱标签。"""

    if not alias:
        return False
    ascii_word = all(
        ch.isascii() and (ch.isalnum() or ch in " -_") for ch in alias
    )
    if not ascii_word:
        return alias in text
    for match in re.finditer(re.escape(alias), text):
        before = text[match.start() - 1] if match.start() > 0 else ""
        after = text[match.end()] if match.end() < len(text) else ""
        left_ok = not before or not (before.isascii() and (before.isalnum() or before == "_"))
        right_ok = not after or not (after.isascii() and (after.isalnum() or after == "_"))
        if left_ok and right_ok:
            return True
    return False


def _matched_themes(text: str, aliases: Sequence[Tuple[str, str]]) -> Set[str]:
    normalized = text.strip().lower()
    if not normalized:
        return set()
    return {tag for tag, alias in aliases if _matches_alias(normalized, alias)}


def _load_existing_tokens(naming_root: Path) -> Set[str]:
    """读取现有词库中英文词元，作为候选是否已存在的标记。"""

    tokens: Set[str] = set()
    for filename in ("brand_roots.tsv", "brand_modifiers.tsv", "brand_heads.tsv"):
        path = naming_root / filename
        if not path.is_file():
            continue
        with path.open("r", encoding="utf-8", newline="") as handle:
            reader = csv.DictReader(handle, delimiter="\t")
            for row in reader:
                zh = (row.get("ZhHans") or "").strip()
                en = (row.get("EnUS") or "").strip().lower()
                if zh:
                    tokens.add(zh)
                if en:
                    tokens.add(en)
    return tokens


def aggregate_candidates(
    rows: Sequence[Mapping[str, str]],
    form_zh: Sequence[str],
    form_en: Sequence[str],
    mods_root: Path | None,
    aliases: Sequence[Tuple[str, str]],
) -> List[CandidateStem]:
    """按中英文词干对齐聚合人工公司目录，并附加类别/主题弱标签。"""

    mods = _mod_directories(mods_root) if mods_root is not None else {}
    backgrounds: Dict[Tuple[str, str], str] = {}
    aggregate: Dict[Tuple[str, str], CandidateStem] = {}
    for row in rows:
        category = row["CategoryId"].strip()
        source_mod = row["SourceModId"].strip()
        faction = row["FactionId"].strip()
        zh_stem, en_stem = extract_brand_stem(
            row["ChineseName"].strip(),
            row["EnglishName"].strip(),
            category,
            form_zh,
            form_en,
        )
        if not zh_stem or not en_stem:
            continue
        key = (zh_stem, en_stem.lower())
        entry = aggregate.get(key)
        if entry is None:
            entry = CandidateStem(zh=zh_stem, en=en_stem)
            aggregate[key] = entry
        entry.count += 1
        entry.categories.add(category)
        entry.sources.add(source_mod)
        example = f"{row['ChineseName']} / {row['EnglishName']}"
        if example not in entry.examples and len(entry.examples) < 3:
            entry.examples.append(example)
        background_key = (source_mod, faction)
        background = backgrounds.get(background_key)
        if background is None:
            _, background = _read_faction_metadata(mods.get(source_mod), faction)
            backgrounds[background_key] = background
        entry.themes.update(_matched_themes(background, aliases))
    return sorted(
        aggregate.values(),
        key=lambda item: (-item.count, -len(item.categories), item.zh, item.en),
    )


def _write_tsv(
    candidates: Sequence[CandidateStem],
    existing_tokens: Set[str],
    only_new: bool,
    output: Path | None,
) -> None:
    columns = [
        "ChineseStem",
        "EnglishStem",
        "Count",
        "Categories",
        "Themes",
        "Sources",
        "ExistingToken",
        "Examples",
    ]
    handle = (
        output.open("w", encoding="utf-8", newline="")
        if output is not None
        else sys.stdout
    )
    try:
        writer = csv.writer(handle, delimiter="\t", lineterminator="\n")
        writer.writerow(columns)
        for item in candidates:
            existing = item.zh in existing_tokens or item.en.lower() in existing_tokens
            if only_new and existing:
                continue
            writer.writerow(
                [
                    item.zh,
                    item.en,
                    str(item.count),
                    ";".join(sorted(item.categories)),
                    ";".join(sorted(item.themes)),
                    ";".join(sorted(item.sources)),
                    "1" if existing else "0",
                    " | ".join(item.examples),
                ]
            )
    finally:
        if output is not None:
            handle.close()


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog-root", type=Path, default=DEFAULT_CATALOG_ROOT)
    parser.add_argument("--naming-root", type=Path, default=DEFAULT_NAMING_ROOT)
    parser.add_argument(
        "--mods-root",
        type=Path,
        default=None,
        help="Starsector mods directory; when set, extracts faction background themes.",
    )
    parser.add_argument("--output", type=Path, default=None)
    parser.add_argument("--only-new", action="store_true")
    parser.add_argument(
        "--export-factions",
        type=Path,
        default=None,
        help="export curated faction observations as JSON for offline regeneration",
    )
    args = parser.parse_args(argv)

    rows = _read_catalog_rows(args.catalog_root)
    if args.export_factions is not None:
        import json

        observations = collect_faction_observations(rows, args.mods_root)
        args.export_factions.parent.mkdir(parents=True, exist_ok=True)
        args.export_factions.write_text(
            json.dumps(observations, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )
        return 0
    form_zh, form_en = _load_forms(args.naming_root / "company_forms.tsv")
    aliases = _load_theme_aliases(args.naming_root / "theme_aliases.tsv")
    candidates = aggregate_candidates(
        rows, form_zh, form_en, args.mods_root, aliases
    )
    existing_tokens = _load_existing_tokens(args.naming_root)
    _write_tsv(candidates, existing_tokens, args.only_new, args.output)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError) as failure:
        print(f"company naming corpus error: {failure}", file=sys.stderr)
        raise SystemExit(2)
