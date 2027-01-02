#!/usr/bin/env python3
"""把人工审定的九行业固定公司名写回公司目录。

职责：
  读取 `curated_sector_names.tsv` 中逐势力、逐行业手写的品牌名，补齐稳定的
  `company.sector.<势力>.<行业>` 目录行；旧五条宽类回退行保持原样。

边界：
  只修改仓库内 `company_catalog.csv` 与 `company_catalog.d/*.csv`。这里不做随机命名，
  不从旧公司名自动抽词，也不读取游戏存档或运行进程。股票代码按英文品牌名和固定规则
  确定性分配，并由写回的静态 CSV 固定下来。

失败语义：
  人工名称表缺项、重项、覆盖势力不一致、名称或 Ticker 冲突、表头不匹配时立即失败；
  `--check` 只检查仓库文件是否与人工名称表和生成规则一致。
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import re
import struct
import sys
from collections import defaultdict
from pathlib import Path
from typing import Dict, List, Mapping, Sequence, Set, Tuple


REPO_ROOT = Path(__file__).resolve().parents[2]
CATALOG_ROOT = (
    REPO_ROOT / "mod" / "sector_bourse" / "data" / "config" / "sector_bourse"
)
CATALOG_FILES = (CATALOG_ROOT / "company_catalog.csv",)
CATALOG_FRAGMENT_DIR = CATALOG_ROOT / "company_catalog.d"
CURATED_NAME_TABLE = Path(__file__).resolve().with_name("curated_sector_names.tsv")

CATALOG_HEADER = [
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
CURATED_HEADER = [
    "SourceModId",
    "FactionId",
    "SectorId",
    "ChineseName",
    "EnglishName",
]

# 行业顺序同时固定 Ticker 分配顺序，避免不同排序实现写出不同结果。
SECTOR_ORDER = (
    "food_production",
    "consumer_goods",
    "mining",
    "refining",
    "energy_processing",
    "heavy_industry",
    "advanced_materials",
    "fleet_services",
    "medical_sciences",
)
CATEGORY_BY_SECTOR = {
    "food_production": "civil",
    "consumer_goods": "civil",
    "mining": "resources",
    "refining": "resources",
    "energy_processing": "resources",
    "heavy_industry": "industry",
    "advanced_materials": "industry",
    "fleet_services": "civil",
    "medical_sciences": "medical_research",
}

# 这些词只说明行业，不应抢走股票代码的前三位；真正区分公司的词是前面的品牌部分。
TICKER_DESCRIPTOR_WORDS = {
    "advanced",
    "consumer",
    "energy",
    "fleet",
    "food",
    "foods",
    "health",
    "healthcare",
    "heavy",
    "industries",
    "industry",
    "living",
    "manufacturing",
    "materials",
    "medical",
    "metallurgy",
    "mining",
    "renewal",
    "resources",
    "services",
    "systems",
    "technologies",
    "technology",
}

# 避免自动代码顺带生成粗俗缩写或容易引起误读的常见英文词。
RESERVED_TICKERS = {
    "ASS",
    "CUM",
    "DIE",
    "FAG",
    "FUK",
    "GAY",
    "KKK",
    "LOL",
    "NAZ",
    "NIG",
    "PEE",
    "POO",
    "RIP",
    "SEX",
    "TIT",
    "WTF",
}


def sanitize_profile_component(value: str) -> str:
    """复刻 Rust 目录 profile 中势力 ID 的稳定规范化。"""

    output: List[str] = []
    for character in value.strip():
        if character.isascii() and character.isalnum():
            output.append(character.lower())
        elif character in "_-:.":
            output.append(character)
        else:
            output.append("_")
    return "".join(output) or "unknown"


def portable_company_id(
    source_mod_id: str, faction_id: str, category_id: str, profile_id: str
) -> str:
    """复刻 Rust 的长度前缀规范哈希，保证人工条目与运行时身份算法一致。"""

    buffer = bytearray()
    for value in (
        "sxb.company.identity.v1",
        source_mod_id,
        faction_id,
        category_id,
        profile_id,
    ):
        encoded = value.encode("utf-8")
        buffer.extend(struct.pack(">I", len(encoded)))
        buffer.extend(encoded)
    return "company.v1." + hashlib.sha256(buffer).hexdigest()


def read_catalog_rows(path: Path) -> List[Dict[str, str]]:
    """读取单个目录文件；表头或编码边界不符时直接拒绝，避免写错文件。"""

    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames != CATALOG_HEADER:
            raise ValueError(f"{path}: company catalog header mismatch")
        return list(reader)


def load_curated_names(path: Path = CURATED_NAME_TABLE) -> Dict[Tuple[str, str, str], Tuple[str, str]]:
    """读取逐条审定的人工名称表，并拒绝缺列、空名或超长显示文本。"""

    entries: Dict[Tuple[str, str, str], Tuple[str, str]] = {}
    with path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        if reader.fieldnames != CURATED_HEADER:
            raise ValueError(f"{path}: curated name header mismatch")
        for line_number, row in enumerate(reader, start=2):
            source_mod = row["SourceModId"].strip()
            faction = row["FactionId"].strip()
            sector = row["SectorId"].strip()
            chinese = row["ChineseName"].strip()
            english = row["EnglishName"].strip()
            if not source_mod or not faction or sector not in CATEGORY_BY_SECTOR:
                raise ValueError(f"{path}:{line_number}: invalid faction or sector key")
            if not chinese or not english:
                raise ValueError(f"{path}:{line_number}: empty curated company name")
            if len(chinese) > 10:
                raise ValueError(f"{path}:{line_number}: Chinese name exceeds 10 characters")
            if len(english) > 64:
                raise ValueError(f"{path}:{line_number}: English name exceeds 64 characters")
            key = (source_mod, faction, sector)
            if key in entries:
                raise ValueError(f"{path}:{line_number}: duplicate curated key {key}")
            entries[key] = (chinese, english)
    if not entries:
        raise ValueError(f"{path}: curated name table is empty")
    return entries


def _brand_letters(english_name: str) -> str:
    """取出英文名中的品牌字母，供 Ticker 候选与确定性回退共用。"""

    tokens = re.findall(r"[A-Za-z]+", english_name)
    brand_tokens = [
        token for token in tokens if token.lower() not in TICKER_DESCRIPTOR_WORDS
    ]
    if not brand_tokens:
        brand_tokens = tokens
    return "".join(brand_tokens).upper()


def _ticker_candidates(english_name: str) -> List[str]:
    """从品牌词生成可读的三字母候选，优先品牌首字母和品牌前缀。"""

    tokens = [token.upper() for token in re.findall(r"[A-Za-z]+", english_name)]
    brand_tokens = [
        token for token in tokens if token.lower() not in TICKER_DESCRIPTOR_WORDS
    ]
    descriptor_tokens = [
        token for token in tokens if token.lower() in TICKER_DESCRIPTOR_WORDS
    ]
    if not brand_tokens:
        brand_tokens = tokens
    brand_letters = "".join(brand_tokens)
    initials = "".join(token[0] for token in brand_tokens + descriptor_tokens)
    candidates: List[str] = []

    def add(candidate: str) -> None:
        if len(candidate) == 3 and candidate.isalpha() and candidate not in candidates:
            candidates.append(candidate)

    add(initials[:3])
    add(brand_letters[:3])
    if len(brand_tokens) >= 2:
        add(brand_tokens[0][:2] + brand_tokens[1][:1])
        add(brand_tokens[0][:1] + brand_tokens[1][:2])
    if brand_tokens and descriptor_tokens:
        add(brand_tokens[0][:2] + descriptor_tokens[0][:1])
        add(brand_tokens[0][:1] + descriptor_tokens[0][:2])
    for token in brand_tokens + descriptor_tokens:
        if len(token) >= 3:
            add(token[:3])
    compact = "".join(tokens)
    for index in range(len(compact) - 2):
        add(compact[index : index + 3])
    return candidates


def _ticker_to_index(value: str) -> int:
    """把 AAA..ZZZ 映射成 0..17575，供冲突时按相邻代码滚动。"""

    return (
        (ord(value[0]) - ord("A")) * 26 * 26
        + (ord(value[1]) - ord("A")) * 26
        + (ord(value[2]) - ord("A"))
    )


def _index_to_ticker(value: int) -> str:
    """把 0..17575 还原成三字母 Ticker。"""

    value %= 26**3
    return (
        chr(ord("A") + (value // (26 * 26)) % 26)
        + chr(ord("A") + (value // 26) % 26)
        + chr(ord("A") + value % 26)
    )


def allocate_ticker(english_name: str, used: Set[str]) -> str:
    """分配全库唯一的三字母 Ticker；冲突时从品牌前缀起作确定性顺延。"""

    for candidate in _ticker_candidates(english_name):
        if candidate not in used and candidate not in RESERVED_TICKERS:
            return candidate
    letters = _brand_letters(english_name)
    base = (letters[:3] + "AAA")[:3]
    start = _ticker_to_index(base)
    for offset in range(26**3):
        candidate = _index_to_ticker(start + offset)
        if candidate not in used and candidate not in RESERVED_TICKERS:
            return candidate
    raise ValueError("all 3-letter Ticker values are exhausted")


def generate_rows(
    files: Sequence[Path],
    curated_names: Mapping[Tuple[str, str, str], Tuple[str, str]],
) -> Tuple[Dict[Path, List[Dict[str, str]]], int, int]:
    """保留原五宽类行，并用人工表重建全部势力的九条语义行业行。"""

    data: Dict[Path, List[Dict[str, str]]] = {}
    legacy_by_faction: Dict[Tuple[str, str], List[Dict[str, str]]] = defaultdict(list)
    faction_file: Dict[Tuple[str, str], Path] = {}
    used_zh: Set[str] = set()
    used_en: Set[str] = set()
    legacy_tickers: Set[str] = set()
    existing_curated_by_profile: Dict[Tuple[str, str, str], Dict[str, str]] = {}
    existing_curated_tickers: Set[str] = set()

    # 先收集所有势力原有的五条宽类回退记录；它们决定哪些势力属于已适配。
    for path in files:
        rows = read_catalog_rows(path)
        data[path] = rows
        for row in rows:
            if row["ProfileId"].startswith("company.sector."):
                # 已生成的行业行是 Ticker 稳定性的输入证据：先完整收集并检查格式和
                # 重复，稍后只给“英文品牌未变”的行保留代码，避免改一批名称时顺带
                # 把其他势力的代码滚动到别的 Ticker。
                source_mod = row["SourceModId"].strip()
                faction = row["FactionId"].strip()
                profile = row["ProfileId"].strip()
                ticker = row["Ticker"].strip()
                if not re.fullmatch(r"[A-Z]{3}", ticker):
                    raise ValueError(
                        f"invalid existing curated Ticker: {(source_mod, faction, profile)} {ticker}"
                    )
                if ticker in existing_curated_tickers:
                    raise ValueError(f"existing curated Ticker collision: {ticker}")
                existing_curated_tickers.add(ticker)
                profile_key = (source_mod, faction, profile)
                if profile_key in existing_curated_by_profile:
                    raise ValueError(
                        f"duplicate existing curated profile: {profile_key}"
                    )
                existing_curated_by_profile[profile_key] = {
                    "EnglishName": row["EnglishName"].strip(),
                    "Ticker": ticker,
                }
                continue
            key = (row["SourceModId"], row["FactionId"])
            previous = faction_file.get(key)
            if previous is not None and previous != path:
                raise ValueError(f"faction spans multiple catalog files: {key}")
            faction_file[key] = path
            legacy_by_faction[key].append(row)
            if row["ChineseName"] in used_zh or row["EnglishName"].lower() in used_en:
                raise ValueError(f"legacy catalog name collision: {key}")
            if not re.fullmatch(r"[A-Z]{3}", row["Ticker"]):
                raise ValueError(f"invalid legacy Ticker: {key} {row['Ticker']}")
            if row["Ticker"] in legacy_tickers:
                raise ValueError(f"legacy catalog Ticker collision: {row['Ticker']}")
            used_zh.add(row["ChineseName"])
            used_en.add(row["EnglishName"].lower())
            legacy_tickers.add(row["Ticker"])

    overlapping_tickers = legacy_tickers & existing_curated_tickers
    if overlapping_tickers:
        raise ValueError(
            f"curated and legacy catalog Ticker collision: {sorted(overlapping_tickers)[0]}"
        )

    # 只有英文品牌仍与人工表一致的行才锚定旧 Ticker；本批改名的行释放旧代码，
    # 再从未被回退名和未改名行业占用的代码中重新分配。
    used_tickers: Set[str] = set(legacy_tickers)
    stable_tickers: Dict[Tuple[str, str, str], str] = {}
    for source_mod, faction in legacy_by_faction:
        for sector in SECTOR_ORDER:
            profile = (
                f"company.sector.{sanitize_profile_component(faction)}.{sector}"
            )
            current = existing_curated_by_profile.get((source_mod, faction, profile))
            curated_english = curated_names[(source_mod, faction, sector)][1]
            if current is None or current["EnglishName"] != curated_english:
                continue
            stable_tickers[(source_mod, faction, profile)] = current["Ticker"]
            used_tickers.add(current["Ticker"])

    # 人工名称必须恰好覆盖全部已适配势力 x 9 个行业，缺项和多余项都要显式失败。
    expected_keys = {
        (source_mod, faction, sector)
        for source_mod, faction in legacy_by_faction
        for sector in SECTOR_ORDER
    }
    actual_keys = set(curated_names)
    if expected_keys != actual_keys:
        missing = sorted(expected_keys - actual_keys)
        extra = sorted(actual_keys - expected_keys)
        raise ValueError(
            "curated name coverage mismatch: "
            f"missing={missing[:8]} extra={extra[:8]}"
        )

    generated_by_file: Dict[Path, List[Dict[str, str]]] = defaultdict(list)
    for source_mod, faction in sorted(
        legacy_by_faction, key=lambda item: (item[0].lower(), item[1].lower())
    ):
        for sector in SECTOR_ORDER:
            chinese, english = curated_names[(source_mod, faction, sector)]
            if chinese in used_zh or english.lower() in used_en:
                raise ValueError(
                    f"curated company name collision: {(source_mod, faction, sector)} "
                    f"{(chinese, english)}"
                )
            used_zh.add(chinese)
            used_en.add(english.lower())
            category = CATEGORY_BY_SECTOR[sector]
            profile = (
                f"company.sector.{sanitize_profile_component(faction)}.{sector}"
            )
            ticker = stable_tickers.get((source_mod, faction, profile))
            if ticker is None:
                ticker = allocate_ticker(english, used_tickers)
                used_tickers.add(ticker)
            generated_by_file[faction_file[(source_mod, faction)]].append(
                {
                    "CompanyId": portable_company_id(
                        source_mod, faction, category, profile
                    ),
                    "ProfileId": profile,
                    "SourceModId": source_mod,
                    "FactionId": faction,
                    "CategoryId": category,
                    "ChineseName": chinese,
                    "EnglishName": english,
                    "Ticker": ticker,
                    "CatalogSource": "CURATED_DEFAULT",
                    "RuntimeState": "DORMANT",
                }
            )

    output: Dict[Path, List[Dict[str, str]]] = {}
    for path, current_rows in data.items():
        legacy_rows = [
            row
            for row in current_rows
            if not row["ProfileId"].startswith("company.sector.")
        ]
        output[path] = legacy_rows + sorted(
            generated_by_file.get(path, []),
            key=lambda row: (row["FactionId"].lower(), row["ProfileId"]),
        )
    total_rows = sum(len(rows) for rows in output.values())
    return output, total_rows, len(curated_names)


def write_rows(path: Path, rows: Sequence[Mapping[str, str]]) -> None:
    """使用无 BOM UTF-8 和固定十列顺序写入目录，避免 Java 首行校验失败。"""

    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(
            handle,
            fieldnames=CATALOG_HEADER,
            quoting=csv.QUOTE_ALL,
            lineterminator="\n",
        )
        writer.writeheader()
        writer.writerows(rows)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check",
        action="store_true",
        help="只验证目录中的固定名是否与人工名称表一致",
    )
    args = parser.parse_args(argv)
    curated_names = load_curated_names()
    files = [CATALOG_FILES[0]] + sorted(CATALOG_FRAGMENT_DIR.glob("*.csv"))
    expected, total, curated_count = generate_rows(files, curated_names)
    changed: List[Path] = []
    for path, rows in expected.items():
        current = read_catalog_rows(path)
        if current != rows:
            changed.append(path)
            if not args.check:
                write_rows(path, rows)
    if args.check and changed:
        print(
            "curated catalog drift: " + ", ".join(str(path) for path in changed),
            file=sys.stderr,
        )
        return 1
    print(
        ("checked " if args.check else "written ")
        + f"{len(files)} files, {total} rows "
        + f"({curated_count} hand-curated sector names)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
