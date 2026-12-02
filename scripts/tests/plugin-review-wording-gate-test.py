#!/usr/bin/env python3
"""S20 regression checks for the review page wording gate."""
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
spec = spec_from_file_location("plugin_web_lint_gate", SCRIPTS / "check-plugin-web-lint-gate.py")
gate = module_from_spec(spec)
spec.loader.exec_module(gate)


class PluginReviewWordingGateTest(unittest.TestCase):
    def test_flags_internal_wording_on_the_review_page(self):
        page_path = "web/src/pages/dashboard/review-detail.tsx"
        with TemporaryDirectory() as directory:
            root = Path(directory)
            page = root / page_path
            page.parent.mkdir(parents=True)
            with patch.multiple(gate, ROOT=root, PLUGIN_DIR=root / "unused",
                                LOCALES=[], INSTALL_DOC_TEMPLATE=root / "unused.template"):
                page.write_text("const notice = '该版本尚未上架，通过后才会进入插件市场与索引'\n", encoding="utf-8")
                self.assertEqual([], gate.scan_internal_wording())

                page.write_text("const notice = '已推送到内部源'\n", encoding="utf-8")
                findings = gate.scan_internal_wording()
                self.assertEqual(1, len(findings))
                self.assertTrue(findings[0].startswith(f"S20 {page_path}:1:"), findings)


if __name__ == "__main__":
    unittest.main()
