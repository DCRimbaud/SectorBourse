#!/usr/bin/env python3
"""把训练导出工具打包为可单独下载的分发资产。

职责：
- 生成一个解压即用的源码 ZIP（含 `export_training_data.py` 及全部依赖模块）；
- 生成一个单文件 Python zipapp（`.pyz`），可直接用 `python <文件>.pyz` 运行；
- 写出 SHA-256 清单，供 GitHub Release 上传后核验资产未被替换。

边界：
- 只读取 `tools/training` 中的离线 Python 工具和仓库许可证，不启动游戏、不构建 Mod、
  不包含测试夹具、真实保存、训练数据或玩家本机路径；
- ZIP 内文件时间和权限固定，使同一提交重复打包得到相同字节。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path
from typing import Dict, Sequence

MODULES = (
    "export_training_data.py",
    "export_market_dataset.py",
    "export_company_disruption_dataset.py",
    "collect_training_archive.py",
    "training_contract.py",
    "training_inputs.py",
    "training_branches.py",
)
FIXED_ZIP_TIME = (1980, 1, 1, 0, 0, 0)
_SAFE_VERSION = re.compile(r"^[A-Za-z0-9._-]+$")


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _write_member(
    archive: zipfile.ZipFile,
    name: str,
    content: bytes,
) -> None:
    """以固定元数据写 ZIP 成员，保证相同源码生成相同归档哈希。"""
    info = zipfile.ZipInfo(name, date_time=FIXED_ZIP_TIME)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    archive.writestr(info, content)


def package_training_exporter(
    output_dir: Path,
    version: str,
) -> Dict[str, str]:
    """生成源码 ZIP、单文件 PYZ 与 SHA-256 清单并返回产物路径。"""
    checked_version = version.strip()
    if not checked_version or not _SAFE_VERSION.fullmatch(checked_version):
        raise ValueError("version contains unsupported characters")
    source_dir = Path(__file__).resolve().parent
    repo_root = source_dir.parents[2]
    license_path = repo_root / "LICENSE"
    if not license_path.is_file():
        raise FileNotFoundError(f"repository license is missing: {license_path}")

    module_bytes: Dict[str, bytes] = {}
    for module in MODULES:
        path = source_dir / module
        if not path.is_file():
            raise FileNotFoundError(f"training exporter module is missing: {path}")
        module_bytes[module] = path.read_bytes()
    readme = (source_dir / "README.md").read_text(encoding="utf-8")
    quick_readme = (
        "# Sector Bourse 训练数据一键导出\n\n"
        f"版本：{checked_version}\n\n"
        "## 最简单用法\n\n"
        "1. 解压本包，确保 `export_training_data.py` 与同目录 `.py` 文件在一起。\n"
        "2. 直接双击或在终端运行 `python export_training_data.py`。\n"
        "3. 选择 `sector_bourse_training` 文件夹；脚本会在其旁边生成 `training-export`。\n\n"
        "也可以把收到的训练 ZIP 直接传给脚本：\n\n"
        "```powershell\n"
        "python export_training_data.py \"收到.zip\"\n"
        "```\n\n"
        "脚本只依赖 Python 标准库，不需要安装游戏。\n\n"
        "---\n\n"
        + readme
    ).encode("utf-8")

    output_dir = output_dir.expanduser().resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    archive_base = f"SectorBourse-Training-Export-{checked_version}"
    zip_path = output_dir / f"{archive_base}.zip"
    pyz_path = output_dir / f"{archive_base}.pyz"
    checksum_path = output_dir / "SHA256SUMS-training-exporter.txt"

    # 源码 ZIP：解压后保留一个清晰顶层目录，README/许可证随脚本一起分发。
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in module_bytes.items():
            _write_member(archive, f"{archive_base}/{name}", data)
        _write_member(
            archive,
            f"{archive_base}/README.md",
            quick_readme,
        )
        _write_member(
            archive,
            f"{archive_base}/LICENSE.txt",
            license_path.read_bytes(),
        )

    # 单文件 PYZ：入口固定命名为 __main__.py，其余依赖模块放 zip 根目录。
    with zipfile.ZipFile(pyz_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        _write_member(
            archive,
            "__main__.py",
            module_bytes["export_training_data.py"],
        )
        for module in MODULES:
            if module == "export_training_data.py":
                continue
            _write_member(archive, module, module_bytes[module])

    checksum_lines = [
        f"{_sha256(zip_path)}  {zip_path.name}",
        f"{_sha256(pyz_path)}  {pyz_path.name}",
    ]
    checksum_path.write_text(
        "\n".join(checksum_lines) + "\n",
        encoding="utf-8",
    )
    return {
        "zip": str(zip_path),
        "pyz": str(pyz_path),
        "checksums": str(checksum_path),
        "zipSha256": _sha256(zip_path),
        "pyzSha256": _sha256(pyz_path),
    }


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--output-dir", required=True, type=Path)
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parse_args(sys.argv[1:] if argv is None else argv)
    try:
        result = package_training_exporter(args.output_dir, args.version)
    except (OSError, ValueError, zipfile.BadZipFile) as failure:
        print(f"training exporter packaging failed: {failure}", file=sys.stderr)
        return 2
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
