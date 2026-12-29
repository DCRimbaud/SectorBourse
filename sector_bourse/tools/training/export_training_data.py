#!/usr/bin/env python3
"""Sector Bourse 训练数据一键导出入口。

职责：
- 接受训练文件夹、ZIP 训练包、旧 `saves` 根、单个 `ds-...` 作用域目录或具体数据集目录；
- 自动发现 `market-dataset-v1` 与 `company-disruption-observation-v1`，调用既有导出器生成
  CSV、manifest 和统一 `export-summary.json`；
- 多个输入可以一起合并，同作用域重复观察由导出器按内容去重，不同战役自动隔离。

边界：
- 本文件只是分发与交互入口，不复制标签、特征、分支重建或停产估值算法；
- 不启动游戏、不修改正式存档、不删除输入目录；
- 不依赖第三方 Python 包，解包只发生在系统临时目录并在导出结束后自动清理。

失败语义：
- 输入路径不存在、ZIP 损坏、ZIP 包含越界路径/符号链接、没有任何受支持数据集，或任一已存在
  数据集损坏时立即失败，不静默跳过损坏数据，也不把半份结果标成成功。
"""

from __future__ import annotations

import argparse
import json
import stat
import sys
import tempfile
import zipfile
from pathlib import Path, PurePosixPath
from typing import Any, List, Sequence

import export_company_disruption_dataset as disruption_exporter
import export_market_dataset as market_exporter
from training_inputs import TrainingInputError

# 两个目录名同时是归档布局约定和数据集中立标识；一键入口只按目录名发现，不猜文件名。
DATASET_ROOT_NAMES = (
    market_exporter.DATASET_ID,
    disruption_exporter.DATASET_ID,
)
DEFAULT_OUTPUT_DIR_NAME = "training-export"
SUMMARY_FILE_NAME = "export-summary.json"
SUMMARY_SCHEMA_VERSION = 2
_ZIP_NAME_HINTS = ("training", "sector_bourse", "sectorbourse")
_DATASET_OUTPUT_FILES = {
    "market": (
        "market-labeled.csv",
        "market-labeled.csv.manifest.json",
    ),
    "companyDisruption": (
        "company-disruption.csv",
        "company-disruption.csv.manifest.json",
    ),
}


def _unique_resolved_inputs(input_values: Sequence[Path]) -> List[Path]:
    """展开用户路径并去重，同时允许普通目录或有效 ZIP 文件。"""
    inputs: List[Path] = []
    if not input_values:
        return inputs
    seen = set()
    for raw_value in input_values:
        path = raw_value.expanduser().resolve()
        if not path.exists():
            raise TrainingInputError(f"输入路径不存在：{path}")
        if not path.is_dir() and not (
            path.is_file() and zipfile.is_zipfile(path)
        ):
            raise TrainingInputError(
                f"输入必须是训练文件夹或有效 ZIP：{path}"
            )
        if path in seen:
            continue
        seen.add(path)
        inputs.append(path)
    return inputs


def _safe_extract_training_zip(zip_path: Path, destination: Path) -> None:
    """把训练 ZIP 解到临时目录，并在写盘前拒绝路径穿越和符号链接。"""
    destination = destination.resolve()
    destination.mkdir(parents=True, exist_ok=True)
    try:
        with zipfile.ZipFile(zip_path, "r") as archive:
            entries: List[tuple[zipfile.ZipInfo, Path]] = []
            # 两阶段处理：先验证全部成员，保证恶意包不会在报错前留下半批解包文件。
            for info in archive.infolist():
                if info.flag_bits & 0x1:
                    raise TrainingInputError(
                        f"不支持加密 ZIP 成员：{info.filename}"
                    )
                normalized_name = info.filename.replace("\\", "/")
                relative = PurePosixPath(normalized_name)
                if (
                    not normalized_name
                    or relative.is_absolute()
                    or ".." in relative.parts
                ):
                    raise TrainingInputError(
                        f"ZIP 包含不安全路径：{info.filename}"
                    )
                unix_mode = (info.external_attr >> 16) & 0xFFFF
                if stat.S_ISLNK(unix_mode):
                    raise TrainingInputError(
                        f"ZIP 不允许包含符号链接：{info.filename}"
                    )
                target = (destination / Path(*relative.parts)).resolve()
                if target != destination and destination not in target.parents:
                    raise TrainingInputError(
                        f"ZIP 成员越出临时解包目录：{info.filename}"
                    )
                entries.append((info, target))

            for info, target in entries:
                if info.is_dir():
                    target.mkdir(parents=True, exist_ok=True)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                with archive.open(info, "r") as source, target.open("wb") as output:
                    # 流式复制避免把大观察文件整体读入内存；临时目录结束时会整体清理。
                    while True:
                        chunk = source.read(1024 * 1024)
                        if not chunk:
                            break
                        output.write(chunk)
    except (zipfile.BadZipFile, OSError, RuntimeError) as failure:
        raise TrainingInputError(f"ZIP 读取失败：{zip_path}：{failure}") from failure


def _contains_named_dataset(input_root: Path, dataset_name: str) -> bool:
    """判断输入根下是否存在指定数据集目录；单个具体数据集目录本身也算命中。"""
    if input_root.name == dataset_name and input_root.is_dir():
        return True
    return any(candidate.is_dir() for candidate in input_root.rglob(dataset_name))


def _has_direct_dataset(root: Path) -> bool:
    """检查一个作用域或直接展开的归档根是否含任一受支持数据集。"""
    return any((root / name).is_dir() for name in DATASET_ROOT_NAMES)


def _collapse_nested_roots(roots: Sequence[Path]) -> List[Path]:
    """去掉被另一个输入根完整包含的重复根，避免同一目录被递归发现两次后报重。"""
    kept: List[Path] = []
    for candidate in sorted(roots, key=lambda path: (len(path.parts), str(path))):
        if any(candidate == parent or parent in candidate.parents for parent in kept):
            continue
        kept.append(candidate)
    return kept


def _select_input_via_dialog() -> Path | None:
    """无参数运行时打开系统文件夹选择框；没有 Tk 或取消选择时返回空。"""
    try:
        import tkinter as tk
        from tkinter import filedialog
    except (ImportError, RuntimeError):
        return None
    root = None
    try:
        root = tk.Tk()
        root.withdraw()
        try:
            root.attributes("-topmost", True)
        except tk.TclError:
            # 某些窗口管理器不支持置顶属性，不影响选择框本身。
            pass
        selected = filedialog.askdirectory(
            title="选择 sector_bourse_training 训练数据文件夹",
            mustexist=True,
        )
    except (tk.TclError, RuntimeError, OSError):
        return None
    finally:
        if root is not None:
            try:
                root.destroy()
            except tk.TclError:
                pass
    return Path(selected) if selected else None


def _automatic_inputs() -> List[Path]:
    """在当前目录或脚本目录旁发现最常见布局，避免双击后还要手动输入路径。"""
    bases: List[Path] = []
    for candidate in (Path.cwd(), Path(__file__).resolve().parent):
        resolved = candidate.resolve()
        if resolved not in bases:
            bases.append(resolved)

    found: List[Path] = []
    for base in bases:
        for candidate in (
            base / "sector_bourse_training",
            base / "saves" / "sector_bourse_training",
        ):
            if candidate.is_dir():
                found.append(candidate)
        # 当前目录本身就是作用域/旧 saves 根/已解压目录时，允许直接使用。
        if _has_direct_dataset(base):
            found.append(base)
        try:
            # 只扫描直接子目录中的 ds-*，不递归扫整个盘；旧 saves 根仍由导出器自行递归。
            if any(
                child.is_dir()
                and child.name.startswith("ds-")
                and _has_direct_dataset(child)
                for child in base.iterdir()
            ):
                found.append(base)
            # 与脚本放在同一目录的训练 ZIP 是最常见的分享形式，按名称提示筛选后可直接读取。
            for child in base.iterdir():
                lowered = child.name.lower()
                if (
                    child.is_file()
                    and child.suffix.lower() == ".zip"
                    and any(hint in lowered for hint in _ZIP_NAME_HINTS)
                ):
                    found.append(child)
        except OSError:
            continue

    unique: List[Path] = []
    seen = set()
    for path in found:
        resolved = path.resolve()
        if resolved not in seen:
            seen.add(resolved)
            unique.append(resolved)
    return unique


def _default_output_dir(first_input: Path) -> Path:
    """默认把派生结果放在第一个输入旁边，不写回只读或分享来的输入目录。"""
    return first_input.parent / DEFAULT_OUTPUT_DIR_NAME


def run_export(
    input_paths: Path | Sequence[Path],
    output_dir: Path | None = None,
    branch_policy: str = "latest",
) -> dict[str, Any]:
    """对一个或多个文件夹/ZIP 执行导出，并返回可审计的统一摘要。"""
    if isinstance(input_paths, Path):
        requested_inputs = [input_paths]
    else:
        requested_inputs = list(input_paths)
    normalized_inputs = _unique_resolved_inputs(requested_inputs)
    if not normalized_inputs:
        raise TrainingInputError("至少需要一个训练文件夹或 ZIP 输入")
    if branch_policy not in market_exporter.BRANCH_POLICIES:
        raise TrainingInputError(
            f"未知分支策略：{branch_policy}"
        )

    target_dir = (
        output_dir.expanduser().resolve()
        if output_dir is not None
        else _default_output_dir(normalized_inputs[0])
    )
    target_dir.mkdir(parents=True, exist_ok=True)
    summary_path = target_dir / SUMMARY_FILE_NAME

    input_records = [
        {
            "path": str(path),
            "kind": "zip" if path.is_file() else "directory",
        }
        for path in normalized_inputs
    ]
    summary: dict[str, Any] = {
        "schemaVersion": SUMMARY_SCHEMA_VERSION,
        "input": str(normalized_inputs[0]),
        "inputs": input_records,
        "outputDirectory": str(target_dir),
        "branchPolicy": branch_policy,
        "datasets": {},
    }

    with tempfile.TemporaryDirectory(prefix="sxb-training-export-") as scratch_name:
        scratch_root = Path(scratch_name)
        export_roots: List[Path] = []
        for index, source in enumerate(normalized_inputs):
            if source.is_file():
                extracted = scratch_root / f"input-{index}"
                _safe_extract_training_zip(source, extracted)
                export_roots.append(extracted)
            else:
                export_roots.append(source)
        export_roots = _collapse_nested_roots(export_roots)

        market_roots = [
            root
            for root in export_roots
            if _contains_named_dataset(root, market_exporter.DATASET_ID)
        ]
        disruption_roots = [
            root
            for root in export_roots
            if _contains_named_dataset(root, disruption_exporter.DATASET_ID)
        ]
        market_present = bool(market_roots)
        disruption_present = bool(disruption_roots)
        if not market_present and not disruption_present:
            joined = "；".join(str(path) for path in normalized_inputs)
            raise TrainingInputError(
                "输入中未找到 market-dataset-v1 或 "
                f"company-disruption-observation-v1：{joined}"
            )

        # 先写入目标目录内的临时舞台，只有所有已存在数据集都成功后才替换正式产物；
        # 解析或导出失败时旧 CSV/manifest/summary 保持原样，不会留下半套新结果。
        with tempfile.TemporaryDirectory(
            prefix=".export-stage-",
            dir=str(target_dir),
        ) as stage_name:
            stage_dir = Path(stage_name)
            if market_present:
                csv_path = stage_dir / "market-labeled.csv"
                manifest = market_exporter.export_dataset(
                    market_roots,
                    csv_path,
                    branch_policy=branch_policy,
                )
                summary["datasets"]["market"] = {
                    "status": "exported",
                    "csv": csv_path.name,
                    "manifest": csv_path.with_suffix(
                        csv_path.suffix + ".manifest.json"
                    ).name,
                    "rowCount": manifest["rowCount"],
                    "seriesCount": manifest["seriesCount"],
                    "branching": manifest["quality"]["branching"],
                }
            else:
                summary["datasets"]["market"] = {
                    "status": "skipped",
                    "reason": "dataset directory not found in any input",
                }

            if disruption_present:
                csv_path = stage_dir / "company-disruption.csv"
                manifest = disruption_exporter.export_dataset(
                    disruption_roots,
                    csv_path,
                    branch_policy=branch_policy,
                )
                summary["datasets"]["companyDisruption"] = {
                    "status": "exported",
                    "csv": csv_path.name,
                    "manifest": csv_path.with_name(
                        csv_path.name + ".manifest.json"
                    ).name,
                    "rowCount": manifest["rowCount"],
                    "completeRowCount": manifest["completeRowCount"],
                    "branching": manifest["branchResolution"],
                }
            else:
                summary["datasets"]["companyDisruption"] = {
                    "status": "skipped",
                    "reason": "dataset directory not found in any input",
                }

            for produced in sorted(stage_dir.iterdir()):
                if produced.is_file():
                    produced.replace(target_dir / produced.name)
            # 本次跳过且输入确实不含该类数据时，清掉旧输出，保证目录整体对应本次摘要。
            for dataset_name, result in summary["datasets"].items():
                if result["status"] != "skipped":
                    continue
                for stale_name in _DATASET_OUTPUT_FILES[dataset_name]:
                    stale_path = target_dir / stale_name
                    if stale_path.exists():
                        stale_path.unlink()

            pending_summary = target_dir / (SUMMARY_FILE_NAME + ".tmp")
            try:
                pending_summary.write_text(
                    json.dumps(
                        summary,
                        indent=2,
                        ensure_ascii=False,
                        sort_keys=True,
                    )
                    + "\n",
                    encoding="utf-8",
                )
                pending_summary.replace(summary_path)
            finally:
                if pending_summary.exists():
                    pending_summary.unlink()
    return summary


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "input_paths",
        nargs="*",
        type=Path,
        help="一个或多个训练文件夹/ZIP；无参数时自动发现或打开选择框",
    )
    parser.add_argument(
        "--input",
        dest="input_options",
        action="append",
        default=[],
        type=Path,
        help="与位置参数等价的显式输入，可重复传入",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        help=f"CSV 输出目录；默认写入第一个输入旁的 {DEFAULT_OUTPUT_DIR_NAME}",
    )
    parser.add_argument(
        "--branch-policy",
        choices=market_exporter.BRANCH_POLICIES,
        default="latest",
        help="回档分支策略：latest 取最近实际保存路径，all 导出全部末端路径",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parse_args(sys.argv[1:] if argv is None else argv)
    selected: List[Path] = list(args.input_paths) + list(args.input_options)
    interactive_selection = not selected
    if not selected:
        selected = _automatic_inputs()
    if not selected:
        chosen = _select_input_via_dialog()
        if chosen is not None:
            selected = [chosen]
    if not selected:
        print(
            "导出失败：未选择训练数据。请传入训练文件夹/ZIP 路径，"
            "或安装可用的 Tk 图形界面后重新双击运行。",
            file=sys.stderr,
        )
        return 2
    try:
        summary = run_export(selected, args.output_dir, args.branch_policy)
    except (
        market_exporter.DatasetError,
        disruption_exporter.DatasetError,
        TrainingInputError,
        OSError,
        json.JSONDecodeError,
    ) as failure:
        print(f"导出失败：{failure}", file=sys.stderr)
        if interactive_selection and sys.stdin.isatty():
            input("按回车键退出...")
        return 2

    print(f"导出完成：{summary['outputDirectory']}")
    for name, result in summary["datasets"].items():
        if result["status"] == "exported":
            print(f"  {name}: {result['csv']} ({result['rowCount']} 行)")
        else:
            print(f"  {name}: 未找到，已跳过")
    if interactive_selection and sys.stdin.isatty():
        input("按回车键退出...")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
