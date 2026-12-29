"""训练导出工具发布包的可复现性与可运行性测试。"""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

import package_training_exporter as packager


class PackageTrainingExporterTest(unittest.TestCase):
    def test_builds_reproducible_zip_and_runnable_single_file_pyz(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            first = packager.package_training_exporter(output, "test-version")
            first_hashes = (first["zipSha256"], first["pyzSha256"])
            second = packager.package_training_exporter(output, "test-version")

            self.assertEqual(
                first_hashes,
                (second["zipSha256"], second["pyzSha256"]),
            )
            zip_path = Path(first["zip"])
            with zipfile.ZipFile(zip_path) as archive:
                names = set(archive.namelist())
                self.assertIn(
                    "SectorBourse-Training-Export-test-version/"
                    "export_training_data.py",
                    names,
                )
                self.assertTrue(
                    any(name.endswith("/LICENSE.txt") for name in names)
                )
                self.assertTrue(any(name.endswith("/README.md") for name in names))

            pyz_path = Path(first["pyz"])
            with zipfile.ZipFile(pyz_path) as archive:
                pyz_names = set(archive.namelist())
                self.assertIn("__main__.py", pyz_names)
                self.assertIn("training_branches.py", pyz_names)
                self.assertIn("training_inputs.py", pyz_names)

            help_run = subprocess.run(
                [sys.executable, str(pyz_path), "--help"],
                check=False,
                capture_output=True,
                text=True,
                encoding="utf-8",
            )
            self.assertEqual(0, help_run.returncode, help_run.stderr)
            self.assertIn("Sector Bourse", help_run.stdout)

            checksums = Path(first["checksums"]).read_text(encoding="utf-8")
            self.assertIn(first["zipSha256"], checksums)
            self.assertIn(first["pyzSha256"], checksums)


if __name__ == "__main__":
    unittest.main()
