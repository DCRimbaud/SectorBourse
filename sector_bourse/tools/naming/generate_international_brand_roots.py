#!/usr/bin/env python3
"""生成国际化原子品牌概念表。

英文名为两个简短、可读、有意义的现代英文词拼接（如 BrightHarbor、DeepForge）；
中文名同步取两个自然品牌字面（如 明港、深铸），不是逐词硬译或外语音译。每个概念
按稳定顺序归入一个语义行业，九行业各保留 70 个概念，供运行时随机命名优先使用。

脚本只写 `brand_roots_intl.tsv`；`--check` 只核对文件未漂移。
"""

from __future__ import annotations

import argparse
import csv
from pathlib import Path
from typing import Iterable, Sequence

REPO_ROOT = Path(__file__).resolve().parents[2]
NAMING_ROOT = REPO_ROOT / "rust" / "crates" / "sxb-application" / "data" / "company_naming"
EXISTING_ROOTS = NAMING_ROOT / "brand_roots.tsv"
OUTPUT = NAMING_ROOT / "brand_roots_intl.tsv"
HEADER = ("BrandId", "ZhHans", "EnUS", "Pattern", "Tags", "AllowedCategories", "Pinyin")

# (英文词, 中文品牌字, 拼音)；中文单字与英文词只表达品牌气质，不是一一翻译。
PREFIXES = (
    ("Aero", "航", "hang2"),
    ("Astro", "宇", "yu3"),
    ("Arc", "弧", "hu2"),
    ("Bright", "明", "ming2"),
    ("Clear", "澄", "cheng2"),
    ("Cloud", "云", "yun2"),
    ("Core", "芯", "xin1"),
    ("Deep", "深", "shen1"),
    ("Digital", "数", "shu4"),
    ("Edge", "界", "jie4"),
    ("Element", "元", "yuan2"),
    ("Ever", "恒", "heng2"),
    ("Flux", "流", "liu2"),
    ("Focus", "聚", "ju4"),
    ("Future", "未", "wei4"),
    ("Gale", "风", "feng1"),
    ("Global", "环", "huan2"),
    ("Green", "绿", "lv4"),
    ("Helix", "旋", "xuan2"),
    ("Hyper", "超", "chao1"),
    ("Kinetic", "动", "dong4"),
    ("Light", "光", "guang1"),
    ("Lumen", "曜", "yao4"),
    ("Micro", "微", "wei1"),
    ("Neo", "新", "xin1"),
    ("Nexus", "联", "lian2"),
    ("Nova", "耀", "yao4"),
    ("Omni", "全", "quan2"),
    ("Open", "启", "qi3"),
    ("Orbit", "轨", "gui3"),
    ("Prime", "臻", "zhen1"),
    ("Pulse", "脉", "mai4"),
    ("Quantum", "量", "liang4"),
    ("Rapid", "疾", "ji2"),
    ("Silver", "银", "yin2"),
    ("Solar", "日", "ri4"),
    ("Spark", "焰", "yan4"),
    ("Star", "星", "xing1"),
    ("Swift", "速", "su4"),
    ("Terra", "原", "yuan2"),
    ("True", "真", "zhen1"),
    ("Ultra", "极", "ji2"),
    ("Vector", "矢", "shi3"),
    ("Vision", "视", "shi4"),
    ("Wave", "澜", "lan2"),
    ("Zero", "零", "ling2"),
    ("Verge", "境", "jing4"),
    ("Field", "域", "yu4"),
    ("North", "北", "bei3"),
    ("Atlas", "图", "tu2"),
)

# (英文词, 中文品牌字, 拼音)
HEADS = (
    ("Bay", "湾", "wan1"),
    ("Bloom", "华", "hua2"),
    ("Bridge", "桥", "qiao2"),
    ("Byte", "节", "jie2"),
    ("Core", "核", "he2"),
    ("Crest", "冠", "guan4"),
    ("Forge", "铸", "zhu4"),
    ("Gate", "门", "men2"),
    ("Harbor", "港", "gang3"),
    ("Labs", "研", "yan2"),
    ("Link", "络", "luo4"),
    ("Nest", "巢", "chao2"),
    ("Path", "道", "dao4"),
    ("Peak", "巅", "dian1"),
    ("Point", "点", "dian3"),
    ("Pulse", "律", "lv4"),
    ("Reach", "际", "ji4"),
    ("Ridge", "脊", "ji3"),
    ("Rock", "岩", "yan2"),
    ("Sphere", "寰", "huan2"),
    ("Stream", "溪", "xi1"),
    ("Vault", "库", "ku4"),
    ("Wave", "涛", "tao1"),
    ("Works", "工", "gong1"),
    ("World", "世", "shi4"),
)

SECTORS = (
    ("food_production", "agriculture;aquaculture;consumer", "C"),
    ("consumer_goods", "consumer;luxury;hospitality;trade", "C"),
    ("mining", "mining;industrial;asteroid", "R"),
    ("refining", "refining;manufacturing;industrial", "R;I"),
    ("energy_processing", "energy;fuel;high_tech", "R;I"),
    ("heavy_industry", "heavy_industry;shipbuilding;manufacturing;defense", "I"),
    ("fleet_services", "services;navy;logistics", "C"),
    ("medical_sciences", "medicine;biotech;pharmaceuticals;research", "M"),
    ("advanced_materials", "high_tech;manufacturing;domain;research", "I"),
)

TARGET_PER_SECTOR = 70


def _existing_names() -> tuple[set[str], set[str]]:
    zh: set[str] = set()
    en: set[str] = set()
    with EXISTING_ROOTS.open(encoding="utf-8", newline="") as handle:
        for row in csv.DictReader(handle, delimiter="\t"):
            zh.add(row["ZhHans"])
            en.add(row["EnUS"].lower())
    return zh, en


def build_rows() -> list[tuple[str, ...]]:
    used_zh, used_en = _existing_names()
    rows: list[list[str]] = []
    per_sector = [0] * len(SECTORS)
    valid_index = 0
    for prefix_en, prefix_zh, prefix_pinyin in PREFIXES:
        for head_en, head_zh, head_pinyin in HEADS:
            if prefix_zh == head_zh:
                continue
            sector_index = valid_index % len(SECTORS)
            valid_index += 1
            if per_sector[sector_index] >= TARGET_PER_SECTOR:
                continue
            brand_zh = prefix_zh + head_zh
            brand_en = prefix_en + head_en
            if brand_zh in used_zh or brand_en.lower() in used_en:
                continue
            used_zh.add(brand_zh)
            used_en.add(brand_en.lower())
            _, tags, categories = SECTORS[sector_index]
            rows.append(
                [
                    f"root.i{len(rows) + 1:04d}",
                    brand_zh,
                    brand_en,
                    "VALUE",
                    tags,
                    categories,
                    f"{prefix_pinyin} {head_pinyin}",
                ]
            )
            per_sector[sector_index] += 1
    if any(count < TARGET_PER_SECTOR for count in per_sector):
        raise ValueError(f"insufficient unique international roots: {per_sector}")
    return [tuple(row) for row in rows]


def render(rows: Iterable[Sequence[str]]) -> str:
    lines = ["\t".join(HEADER)]
    lines.extend("\t".join(row) for row in rows)
    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="只检查输出文件是否与生成结果一致")
    args = parser.parse_args()
    expected = render(build_rows())
    if args.check:
        if not OUTPUT.exists() or OUTPUT.read_text(encoding="utf-8") != expected:
            raise SystemExit(f"international root table is stale: {OUTPUT}")
        print(f"checked {OUTPUT} ({len(expected.splitlines()) - 1} roots)")
        return 0
    OUTPUT.write_text(expected, encoding="utf-8", newline="\n")
    print(f"written {OUTPUT} ({len(expected.splitlines()) - 1} roots)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
