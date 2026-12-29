#!/usr/bin/env python3
"""Sector Bourse 训练数据一键导出入口。

职责：提供一个玩家可直接运行的薄入口，自动发现 `sector_bourse_training` 或旧存档根中的
市场观察与公司停产观察，调用既有导出器生成 CSV、manifest 和汇总文件。
边界：不复制业务导出算法、不修改输入数据、不启动游戏；仅处理离线训练归档。
失败语义：输入目录不存在、没有支持的数据集或任一已存在数据集损坏时明确失败，不补造数据。
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any, Sequence

import export_company_disruption_dataset as disruption_exporter
import export_market_dataset as market_exporter
from training_inputs import TrainingInputError

DATASET_ROOT_NAMES = (
    market_exporter.DATASET_ID,
    disruption_exporter.DATASET_ID,
)
DEFAULT_OUTPUT_DIR_NAME = "training-export"
SUMMARY_FILE_NAME = "export-summary.json"


def _require_input_directory(path: Path) -> Path:
    resolved = path.expanduser().resolve()
    if not resolved.exists():
        raise TrainingInputError(f"输入目录不存在：{resolved}")
    if not resolved.is_dir():
        raise TrainingInputError(f"输入路径不是目录：{resolved}")
    return resolved


def _contains_named_dataset(input_root: Path, dataset_name: str) -> bool:
    if input_root.name == dataset_name:
        return True
    return any(
        candidate.is_dir()
        for candidate in input_root.rglob(dataset_name)
    )


def _select_input_folder() -> Path | None:
    """无参数运行时优先用系统文件夹选择框，避免要求玩家记路径参数。"""
    try:
        import tkinter as tk
        from tkinter import filedialog
    except (ImportError, RuntimeError):
        return None
    try:
        root = tk.Tk()
        root.withdraw()
        try:
            root.attributes("-topmost", True)
        except tk.TclError:
            pass
        selected = filedialog.askdirectory(
            title="选择 sector_bourse_training 训练数据文件夹",
            mustexist=True,
        )
        root.destroy()
    except (tk.TclError, RuntimeError, OSError):
        return None
    return Path(selected) if selected else None


def _has_direct_dataset(root: Path) -> bool:
    return any((root / name).is_dir() for name in DATASET_ROOT_NAMES)


def _automatic_input() -> Path | None:
    cwd = Path.cwd()
    for candidate in (
        cwd / "sector_bourse_training",
        cwd / "saves" / "sector_bourse_training",
    ):
        if candidate.is_dir():
            return candidate
    if _has_direct_dataset(cwd):
        return cwd
    try:
        scope_directories = [
            child
            for child in cwd.iterdir()
            if child.is_dir() and child.name.startswith("ds-")
        ]
    except OSError:
        return None
    if any(_has_direct_dataset(child) for child in scope_directories):
        return cwd
    return None


def _default_output_dir(input_root: Path) -> Path:
    return input_root.parent / DEFAULT_OUTPUT_DIR_NAME


def run_export(
    input_dir: Path,
    output_dir: Path | None = None,
    branch_policy: str = "latest",
) -> dict[str, Any]:
    """执行市场与公司停产数据的完整导出并返回汇总结果。"""
    input_root = _require_input_directory(input_dir)
    target_dir = (
        output_dir.expanduser().resolve()
        if output_dir is not None
        else _default_output_dir(input_root)
    )
    target_dir.mkdir(parents=True, exist_ok=True)

    market_present = _contains_named_dataset(input_root, market_exporter.DATASET_ID)
    disruption_present = _contains_named_dataset(
        input_root, disruption_exporter.DATASET_ID
    )
    if not market_present and not disruption_present:
        raise TrainingInputError(
            "未找到 market-dataset-v1 或 company-disruption-observation-v1："
            f"{input_root}"
        )

    summary: dict[str, Any] = {
        "schemaVersion": 1,
        "input": str(input_root),
        "outputDirectory": str(target_dir),
        "branchPolicy": branch_policy,
        "datasets": {},
    }
    if market_present:
        csv_path = target_dir / "market-labeled.csv"
        manifest = market_exporter.export_dataset(
            input_root,
            csv_path,
            branch_policy=branch_policy,
        )
        summary["datasets"]["market"] = {
            "status": "exported",
            "csv": csv_path.name,
            "manifest": csv_path.with_suffix(csv_path.suffix + ".manifest.json").name,
            "rowCount": manifest["rowCount"],
            "seriesCount": manifest["seriesCount"],
            "branching": manifest["quality"]["branching"],
        }
    else:
        summary["datasets"]["market"] = {
            "status": "skipped",
            "reason": "dataset directory not found",
        }

    if disruption_present:
        csv_path = target_dir / "company-disruption.csv"
        manifest = disruption_exporter.export_dataset(input_root, csv_path)
        summary["datasets"]["companyDisruption"] = {
            "status": "exported",
            "csv": csv_path.name,
            "manifest": csv_path.with_name(
                csv_path.name + ".manifest.json"
            ).name,
            "rowCount": manifest["rowCount"],
            "completeRowCount": manifest["completeRowCount"],
        }
    else:
        summary["datasets"]["companyDisruption"] = {
            "status": "skipped",
            "reason": "dataset directory not found",
        }

    summary_path = target_dir / SUMMARY_FILE_NAME
    summary_path.write_text(
        json.dumps(summary, indent=2, ensure_ascii=False, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return summary


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "input_path",
        nargs="?",
        type=Path,
        help="sector_bourse_training、战役作用域目录、旧 saves 根或具体数据集目录",
    )
    parser.add_argument(
        "--input",
        dest="input_option",
        type=Path,
        help="与位置参数等价的显式输入目录，便于脚本调用",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        help=f"CSV 输出目录；默认写入输入目录旁的 {DEFAULT_OUTPUT_DIR_NAME}",
    )
    parser.add_argument(
        "--branch-policy",
        choices=market_exporter.BRANCH_POLICIES,
        default="latest",
        help="市场数据回档分支策略：默认只取最近实际保存的路径，all 导出全部分支",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parse_args(sys.argv[1:] if argv is None else argv)
    if args.input_path is not None and args.input_option is not None:
        print("导出失败：位置参数 input_path 与 --input 不能同时指定", file=sys.stderr)
        return 2
    selected: Path | None = args.input_option or args.input_path
    interactive_selection = selected is None
    if selected is None:
        selected = _automatic_input() or _select_input_folder()
    if selected is None:
        print(
            "导出失败：未选择训练数据目录。请传入 sector_bourse_training 路径，"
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
