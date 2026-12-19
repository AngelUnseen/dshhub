#!/usr/bin/env python3
"""Static gate for plugin-market frontend rules S20, S22 and S26.

Runs from the repository root via `make web-lint-gate`.

S20 (always active): no internal-distribution wording in plugin UI, locale
resources, or the install-document template.
S22 (always active): no message-string branching in web/src/features/plugin/**.
S26 (always active): the user side never discloses scan evidence. Three rules
over the *user-side surface set*:
  * no user-side surface may reference `security-disclosure`, `verdict-meta`,
    `capability-labels` or `red-line-labels`;
  * no file under web/src (outside the exempt governance surfaces) may render
    the governance-only i18n prefix (`plugin.scan.`) or its constant — wider
    than the user-side roots on purpose, so a governance key cannot be
    re-exported through an unrelated shared module and rendered from there;
  * no user-side surface may mention a view count (PRD §11 acceptance 4).
  Plus PRD §11 acceptance 23: plugin surfaces must never read as a security
  endorsement ("安全 / 已认证 / 无风险 / 通过安全检测").

Scope discipline (the reason this file has a companion JSON):
`scripts/s26-user-side-scope.json` is the single source of truth for *which*
files count as user-side, and it is read by this gate **and** by
`web/src/features/plugin/s26-user-side-disclosure.test.ts`. T07 first shipped a
page whitelist (only `pages/plugins.tsx` + `pages/plugin-detail.tsx`) and QA
showed two whole classes of escape: a `shared/components/*` relay component that
the page merely imports, and `pages/dashboard/my-plugins.tsx`, which did not
exist when the whitelist was written. Both defences shared that hole. The scope
is therefore "cover everything, exempt governance narrowly": every page, every
shared component and every `features/plugin` module is user-side by default;
the exemptions are listed with a per-entry reason in the JSON and none of them
is a whole feature directory.

Exemption granularity matters as much as the exemption list: a *file-level*
exemption on `features/plugin/plugin-contracts.ts` turned out to be a laundering
channel — QA hid `plugin.scan.verdict.clear` in an exported constant there and
both defences stayed green. That entry is therefore a *line-level* exemption
(`lineExempt.match` in the JSON): only the exact
`PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX` declaration line is allowed, any other
`plugin.scan.` / disclosure-module / viewCount occurrence in that file is
flagged. Line matches are plain substring containment so the python and vitest
implementations cannot diverge.

`--list-scope` prints the resolved scope as JSON so a reviewer can diff the
gate's view against the test's without reading either implementation.

T04 extension: once the submission service exists, the legacy
`VERSION_EXISTS_MARKERS` anti-pattern in publish-error-utils.ts is also checked
and must be gone. Before T04 that file is intentionally untouched, so the gate
reports the activation state instead of claiming the rule is already enforced.
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PLUGIN_DIR = ROOT / "web" / "src" / "features" / "plugin"
PUBLISH_ERROR_UTILS = ROOT / "web" / "src" / "features" / "publish" / "publish-error-utils.ts"
SUBMISSION_SERVICE = PLUGIN_DIR / "plugin-submission-service.ts"
LOCALES = [ROOT / "web" / "src" / "i18n" / "locales" / f"{name}.json" for name in ("zh", "en", "ko", "ru")]
INSTALL_DOC_TEMPLATE = ROOT / "web" / "src" / "docs" / "skill.md.template"

# 用户侧扫描面唯一真源：本脚本与 s26-user-side-disclosure.test.ts 共读这一份。
S26_SCOPE_FILE = ROOT / "scripts" / "s26-user-side-scope.json"
# 架构版本号：两侧都断言同一个数字，JSON 改结构时两侧会一起红，不会一方静默读错字段。
S26_SCOPE_SCHEMA_VERSION = 1

MESSAGE_BRANCH_PATTERNS = [
    re.compile(r"message\s*\.\s*(includes|startsWith|endsWith|indexOf|match|search)\s*\("),
    re.compile(r"\bserverMessage\b"),
    re.compile(r"VERSION_EXISTS_MARKERS"),
]
S20_BANNED = re.compile(r"代发|内部源|私服|推送|internal registry", re.IGNORECASE)
SCOPE_SUFFIXES = {".ts", ".tsx"}

# --- S26: 用户侧披露全撤 -----------------------------------------------------

# 这四类组件是治理侧资产；出现在用户侧页面就等于把 v2.20 ② 撤掉的披露搬回来。
S26_DISCLOSURE_MODULES = (
    "security-disclosure",
    "verdict-meta",
    "capability-labels",
    "red-line-labels",
)

# 治理侧专用键与其常量名。契约文件对它们的"豁免"不再写死在这里——
# 由 scope JSON 的 lineExempt 逐行放行（见 _line_exempt_matches），整文件豁免是洗白通道。
S26_GOVERNANCE_I18N_PREFIX = "plugin.scan."
S26_GOVERNANCE_I18N_CONSTANT = "PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX"

# PRD §11 验收 23：用户侧不得出现任何"安全背书"措辞。
# `(?<!不)安全` 放行"不安全的路径"这类**拒绝原因**（它的语义与本条禁令相反）。
S26_ENDORSEMENT = re.compile(
    r"已认证|无风险|通过安全检测|(?<!不)安全|\bno risk\b|\bcertified safe\b|\bpassed security\b",
    re.IGNORECASE,
)


def load_scope() -> dict:
    """读取并校验用户侧扫描面。缺失或架构版本不符直接判失败，不降级为"跳过"。"""
    if not S26_SCOPE_FILE.is_file():
        raise SystemExit(f"web-lint-gate: FAILED - missing scope file {_rel(S26_SCOPE_FILE)}")
    scope = json.loads(S26_SCOPE_FILE.read_text(encoding="utf-8"))
    actual = scope.get("schemaVersion")
    if actual != S26_SCOPE_SCHEMA_VERSION:
        raise SystemExit(
            f"web-lint-gate: FAILED - {_rel(S26_SCOPE_FILE)} schemaVersion={actual}, "
            f"gate expects {S26_SCOPE_SCHEMA_VERSION}; update both consumers together"
        )
    return scope


def _rel(path: Path) -> str:
    """报告里的路径统一用正斜杠：与 scope JSON、vitest 侧输出同一形态（Windows 下 Path 默认给反斜杠）。"""
    return path.relative_to(ROOT).as_posix()


def _collect_tree(root: Path, suffixes: set[str]) -> list[Path]:
    if not root.is_dir():
        return []
    return sorted(path for path in root.rglob("*") if path.is_file() and path.suffix in suffixes)


def _file_exempt(relative_path: str, exemptions: list[dict]) -> bool:
    """文件级豁免：整文件退出扫描面（目录或单文件）。带 lineExempt 的条目不在此列——那个文件仍在扫描面里。"""
    for entry in exemptions:
        if "lineExempt" in entry:
            continue
        exempt = entry["path"].rstrip("/")
        if relative_path == exempt or relative_path.startswith(f"{exempt}/"):
            return True
    return False


def _line_exempt_matches(relative_path: str, exemptions: list[dict]) -> tuple[str, ...]:
    """行级豁免：该文件只有命中 match 子串的代码行被放行，其余照查。match 是普通子串匹配，
    不用正则——两侧（python 与 vitest）对"包含即放行"的语义不可能有第二种实现。"""
    matches: list[str] = []
    for entry in exemptions:
        if "lineExempt" not in entry:
            continue
        exempt = entry["path"].rstrip("/")
        if relative_path == exempt or relative_path.startswith(f"{exempt}/"):
            matches.append(entry["lineExempt"]["match"])
    return tuple(matches)


def resolve_scope(section: dict, scope: dict) -> list[Path]:
    """把 JSON 里的 roots / exemptions / suffixes 解析成文件清单。两侧实现必须逐字对齐。"""
    suffixes = set(scope["suffixes"])
    test_suffixes = tuple(scope["testSuffixes"])
    exemptions = scope["userSide"]["exemptions"]
    resolved: dict[str, Path] = {}
    for root_spec in section["roots"]:
        if isinstance(root_spec, str):
            root_path, basename_prefix = root_spec, ""
        else:
            root_path = root_spec["path"]
            basename_prefix = root_spec.get("basenamePrefix", "")
        for path in _collect_tree(ROOT / root_path, suffixes):
            if path.name.endswith(test_suffixes):
                continue
            relative_path = path.relative_to(ROOT).as_posix()
            if _file_exempt(relative_path, exemptions):
                continue
            if basename_prefix and not path.name.startswith(basename_prefix):
                continue
            resolved[relative_path] = path
    return [resolved[key] for key in sorted(resolved)]


def collect_user_side_sources(scope: dict) -> list[tuple[Path, tuple[str, ...]]]:
    """用户侧界面：兜底全域（pages + shared/components + features/plugin）减去治理侧窄豁免。

    返回 (文件, 该文件的行级豁免 match 串)：行级豁免的文件**留在扫描面里**，只有声明行本身被放行。
    """
    sources: list[tuple[Path, tuple[str, ...]]] = []
    for path in resolve_scope(scope["userSide"], scope):
        matches = _line_exempt_matches(_rel(path), scope["userSide"]["exemptions"])
        sources.append((path, matches))
    return sources


def collect_governance_i18n_sources(scope: dict) -> list[tuple[Path, tuple[str, ...]]]:
    """治理侧键（`plugin.scan.*`）的扫描面 = 整个 `web/src`（测试文件除外），豁免语义与用户侧共用。

    比用户侧 roots 更宽是刻意的：键可以经任何共享模块再导出（`export const LEAK = 'plugin.scan.…'`）
    后由用户侧页面 import 渲染——页面那行只有干净标识符，静态 grep 穿不过去，所以必须在**字面量
    产地**拦。豁免外的 src 里出现该前缀，要么是治理/提交者视图（走窄豁免登记），要么就是泄漏。
    """
    exemptions = scope["userSide"]["exemptions"]
    suffixes = set(scope["suffixes"])
    test_suffixes = tuple(scope["testSuffixes"])
    src = ROOT / "web" / "src"
    sources: list[tuple[Path, tuple[str, ...]]] = []
    for path in sorted(src.rglob("*")):
        if not path.is_file() or path.suffix not in suffixes:
            continue
        if path.name.endswith(test_suffixes):
            continue
        relative_path = _rel(path)
        if _file_exempt(relative_path, exemptions):
            continue
        sources.append((path, _line_exempt_matches(relative_path, exemptions)))
    return sources


def collect_plugin_sources() -> list[Path]:
    """S20/S22 的历史扫描面：`features/plugin` 全量（含测试文件，S22 也要管测试里的分支）。"""
    if not PLUGIN_DIR.is_dir():
        return []
    return sorted(path for path in PLUGIN_DIR.rglob("*")
                  if path.is_file() and path.suffix in SCOPE_SUFFIXES)


def validate_scope(scope: dict) -> list[str]:
    """扫描面自身走样也算失败：root 写错会让规则静默失效，豁免指向不存在的文件会让规则越走越松。"""
    findings: list[str] = []
    for root_spec in scope["userSide"]["roots"]:
        root_path = root_spec if isinstance(root_spec, str) else root_spec["path"]
        if not (ROOT / root_path).is_dir():
            findings.append(f"S26 scope: root `{root_path}` does not exist (rules would silently cover nothing)")
    for entry in scope["userSide"]["exemptions"]:
        exempt = entry["path"].rstrip("/")
        if not (ROOT / exempt).exists():
            if entry.get("expectedFrom"):
                # 尚未落地的治理侧文件：今天不放宽任何东西，落地后自动转为普通豁免。
                print(f"web-lint-gate: S26 exemption pending (lands in {entry['expectedFrom']}): {exempt}")
            else:
                findings.append(f"S26 scope: exemption `{exempt}` does not exist (stale exemption widens the rule)")
        if not entry.get("reason"):
            findings.append(f"S26 scope: exemption `{exempt}` has no reason; every exemption must say why")
        # 行级豁免必须给出精确 match：没有 match 的 lineExempt 等于把整个文件洗白。
        if "lineExempt" in entry and not entry["lineExempt"].get("match"):
            findings.append(f"S26 scope: lineExempt on `{exempt}` has no exact match substring")
        # 整目录豁免会让规则失去兜底能力，这是 T07 首版"页面白名单"失败的同一种退化。
        if exempt.count("/") <= 2:
            findings.append(f"S26 scope: exemption `{exempt}` is too broad (whole top-level area)")
    for root_spec in scope["endorsement"]["roots"]:
        root_path = root_spec if isinstance(root_spec, str) else root_spec["path"]
        if not (ROOT / root_path).is_dir():
            findings.append(f"S26 scope: endorsement root `{root_path}` does not exist")
    return findings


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
                    findings.append(f"S22 {_rel(path)}:{line_number}: {stripped}")
    return findings


def scan_internal_wording() -> list[str]:
    findings: list[str] = []
    pages = ROOT / "web" / "src" / "pages"
    plugin_install_template = (
        ROOT / "server" / "dshhub-domain" / "src" / "main" / "java"
        / "com" / "iflytek" / "dshhub" / "domain" / "plugin" / "PluginInstallDocTemplate.java"
    )
    paths = collect_plugin_sources() + LOCALES
    paths.extend(sorted(path for path in pages.rglob("*") if path.suffix in SCOPE_SUFFIXES))
    paths.extend(path for path in (INSTALL_DOC_TEMPLATE, plugin_install_template) if path.is_file())
    for path in paths:
        for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
            if S20_BANNED.search(line):
                findings.append(f"S20 {_rel(path)}:{line_number}: {line.strip()}")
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


def _iter_code_lines(path: Path) -> list[tuple[int, str]]:
    """返回 (行号, 行内容)，跳过 `//` 与块注释续行（注释里提到禁令不算违规）。"""
    lines: list[tuple[int, str]] = []
    for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        stripped = line.strip()
        if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
            continue
        lines.append((line_number, line))
    return lines


def _exempt_line(line: str, matches: tuple[str, ...]) -> bool:
    """行级豁免判定：声明行本身被放行，其余行照查。"""
    return any(match in line for match in matches)


def scan_user_side_disclosure_components(scope: dict) -> list[str]:
    """S26 ②：用户侧任一界面不得引用四类披露组件。"""
    findings: list[str] = []
    for path, line_matches in collect_user_side_sources(scope):
        for line_number, line in _iter_code_lines(path):
            if _exempt_line(line, line_matches):
                continue
            for module in S26_DISCLOSURE_MODULES:
                if module in line:
                    findings.append(
                        f"S26 {_rel(path)}:{line_number}: user-side surface must not "
                        f"reference disclosure module `{module}` (v2.20 ② 全撤)")
    return findings


def scan_user_side_governance_i18n(scope: dict) -> list[str]:
    """S26 ②：`web/src` 任何非豁免文件都不得渲染 `plugin.scan.*`（治理侧专用键）。

    契约文件不再是文件级豁免：只有 `PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX` 的声明行本身
    被 scope JSON 的 lineExempt 放行，往里塞任何其它 `plugin.scan.` 字面量都会在这里红。
    """
    findings: list[str] = []
    for path, line_matches in collect_governance_i18n_sources(scope):
        for line_number, line in _iter_code_lines(path):
            if _exempt_line(line, line_matches):
                continue
            if S26_GOVERNANCE_I18N_PREFIX in line:
                findings.append(
                    f"S26 {_rel(path)}:{line_number}: user-side surface must not render "
                    f"`{S26_GOVERNANCE_I18N_PREFIX}*` (governance-only keys)")
            if S26_GOVERNANCE_I18N_CONSTANT in line:
                findings.append(
                    f"S26 {_rel(path)}:{line_number}: user-side surface must not consume "
                    f"`{S26_GOVERNANCE_I18N_CONSTANT}`")
    return findings


def scan_user_side_view_count(scope: dict) -> list[str]:
    """PRD §11 验收 4：用户侧任何界面不得出现浏览数（市场卡片与「我的插件」都只给复制次数）。"""
    findings: list[str] = []
    for path, line_matches in collect_user_side_sources(scope):
        for line_number, line in _iter_code_lines(path):
            if _exempt_line(line, line_matches):
                continue
            if "viewCount" in line:
                findings.append(
                    f"S26 {_rel(path)}:{line_number}: user-side surface must not mention "
                    f"`viewCount` (PRD §11 验收 4)")
    return findings


def _plugin_locale_strings() -> list[tuple[str, str, str]]:
    """四语言 `plugin.*` 子树的字符串叶子：(locale, key, value)。"""
    strings: list[tuple[str, str, str]] = []
    for locale_path in LOCALES:
        bundle = json.loads(locale_path.read_text(encoding="utf-8"))
        plugin = bundle.get("plugin")
        if not isinstance(plugin, dict):
            continue
        strings.extend(_walk_plugin_strings(locale_path.stem, "plugin", plugin))
    return strings


def _walk_plugin_strings(locale: str, prefix: str, node: object) -> list[tuple[str, str, str]]:
    if isinstance(node, str):
        return [(locale, prefix, node)]
    if not isinstance(node, dict):
        return []
    collected: list[tuple[str, str, str]] = []
    for key, child in node.items():
        # `plugin.scan.*` 是治理侧专用键（四种裁决表述本来就长这样），
        # 用户侧"不渲染"由 scan_user_side_governance_i18n 单独把关。
        if f"{prefix}.{key}.".startswith(S26_GOVERNANCE_I18N_PREFIX):
            continue
        collected.extend(_walk_plugin_strings(locale, f"{prefix}.{key}", child))
    return collected


def scan_endorsement_wording(scope: dict) -> list[str]:
    """PRD §11 验收 23：插件界面不得出现"安全 / 已认证 / 无风险"这类背书措辞。"""
    findings: list[str] = []
    for path in resolve_scope(scope["endorsement"], scope):
        line_matches = _line_exempt_matches(_rel(path), scope["userSide"]["exemptions"])
        for line_number, line in _iter_code_lines(path):
            if _exempt_line(line, line_matches):
                continue
            match = S26_ENDORSEMENT.search(line)
            if match:
                findings.append(
                    f"S26 {_rel(path)}:{line_number}: banned security-endorsement wording "
                    f"`{match.group(0)}` (PRD §11 验收 23)")
    for locale, key, value in _plugin_locale_strings():
        match = S26_ENDORSEMENT.search(value)
        if match:
            findings.append(
                f"S26 web/src/i18n/locales/{locale}.json: {key}: banned security-endorsement wording "
                f"`{match.group(0)}` (PRD §11 验收 23)")
    if INSTALL_DOC_TEMPLATE.exists():
        for line_number, line in _iter_code_lines(INSTALL_DOC_TEMPLATE):
            match = S26_ENDORSEMENT.search(line)
            if match:
                findings.append(
                    f"S26 {_rel(INSTALL_DOC_TEMPLATE)}:{line_number}: banned "
                    f"security-endorsement wording `{match.group(0)}` (PRD §11 验收 23)")
    return findings


def print_scope() -> int:
    """`--list-scope`：把本脚本解析出的清单原样吐出来，供人工/CI 与 vitest 侧对照。"""
    scope = load_scope()
    payload = {
        "schemaVersion": scope["schemaVersion"],
        "userSide": [_rel(path) for path in resolve_scope(scope["userSide"], scope)],
        "endorsement": [_rel(path) for path in resolve_scope(scope["endorsement"], scope)],
    }
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return 0


def main() -> int:
    scope = load_scope()
    findings = (
        validate_scope(scope)
        + scan_message_branching()
        + scan_internal_wording()
        + scan_legacy_marker_after_t04()
        + scan_user_side_disclosure_components(scope)
        + scan_user_side_governance_i18n(scope)
        + scan_user_side_view_count(scope)
        + scan_endorsement_wording(scope)
    )
    if findings:
        print("web-lint-gate: FAILED")
        for finding in findings:
            print(f"  {finding}")
        return 1
    print(f"web-lint-gate: passed (S26 user-side scope = "
          f"{len(resolve_scope(scope['userSide'], scope))} files)")
    return 0


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        # Windows 控制台默认 cp936：中文 finding 与路径混排时显式收敛到 utf-8。
        sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(print_scope() if "--list-scope" in sys.argv[1:] else main())
