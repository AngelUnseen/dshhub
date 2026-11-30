#!/usr/bin/env python3
"""Static gate for plugin-market frontend rules S20 and S22.

Runs from the repository root via `make web-lint-gate`.

S22 (always active): no message-string branching in web/src/features/plugin/**.
S20 (always active): no internal-distribution wording in plugin UI, locale
resources, or the install-document template.

T04 extension: once the submission service exists, the legacy
`VERSION_EXISTS_MARKERS` anti-pattern in publish-error-utils.ts is also checked
and must be gone. Before T04 that file is intentionally untouched, so the gate
reports the activation state instead of claiming the rule is already enforced.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PLUGIN_DIR = ROOT / "web" / "src" / "features" / "plugin"
PUBLISH_ERROR_UTILS = ROOT / "web" / "src" / "features" / "publish" / "publish-error-utils.ts"
SUBMISSION_SERVICE = PLUGIN_DIR / "plugin-submission-service.ts"
LOCALES = [ROOT / "web" / "src" / "i18n" / "locales" / f"{name}.json" for name in ("zh", "en", "ko", "ru")]
INSTALL_DOC_TEMPLATE = ROOT / "web" / "src" / "docs" / "skill.md.template"

MESSAGE_BRANCH_PATTERNS = [
    re.compile(r"message\s*\.\s*(includes|startsWith|endsWith|indexOf|match|search)\s*\("),
    re.compile(r"\bserverMessage\b"),
    re.compile(r"VERSION_EXISTS_MARKERS"),
]
S20_BANNED = re.compile(r"代发|内部源|私服|推送|internal registry", re.IGNORECASE)
SCOPE_SUFFIXES = {".ts", ".tsx"}


def collect_plugin_sources() -> list[Path]:
    if not PLUGIN_DIR.is_dir():
        return []
    return sorted(path for path in PLUGIN_DIR.rglob("*")
                  if path.is_file() and path.suffix in SCOPE_SUFFIXES)


def scan_message_branching() -> list[str]:
    findings: list[str] = []
    for path in collect_plugin_sources():
        text = path.read_text(encoding="utf-8")
        for line_number, line in enumerate(text.splitlines(), start=1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("*"):
                continue
            for pattern in MESSAGE_BRANCH_PATTERNS:
                if pattern.search(line):
                    findings.append(f"S22 {path.relative_to(ROOT)}:{line_number}: {stripped}")
    return findings


def scan_internal_wording() -> list[str]:
    findings: list[str] = []
    paths = collect_plugin_sources() + LOCALES
    if INSTALL_DOC_TEMPLATE.exists():
        paths.append(INSTALL_DOC_TEMPLATE)
    for path in paths:
        for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
            if S20_BANNED.search(line):
                findings.append(f"S20 {path.relative_to(ROOT)}:{line_number}: {line.strip()}")
    return findings


def scan_legacy_marker_after_t04() -> list[str]:
    if not SUBMISSION_SERVICE.exists():
        print("web-lint-gate: T04 activation pending (plugin submission service not present)")
        return []
    if not PUBLISH_ERROR_UTILS.exists():
        return []
    text = PUBLISH_ERROR_UTILS.read_text(encoding="utf-8")
    if "VERSION_EXISTS_MARKERS" in text:
        return ["S22/T04 web/src/features/publish/publish-error-utils.ts: VERSION_EXISTS_MARKERS must be removed"]
    return []


def main() -> int:
    findings = scan_message_branching() + scan_internal_wording() + scan_legacy_marker_after_t04()
    if findings:
        print("web-lint-gate: FAILED")
        for finding in findings:
            print(f"  {finding}")
        return 1
    print("web-lint-gate: passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
