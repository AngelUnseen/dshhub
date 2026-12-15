"""Unit tests for the plugin trust-check scan job (``POST /scan-plugin-upload``).

The job module is stdlib-only on purpose, so these tests run without FastAPI,
Node or the real ``dsh-trust-check`` package installed.
"""

import asyncio
import json
import os
import re
import shutil
import sys
import tarfile
import tempfile
import unittest
from io import BytesIO
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parents[1]))

import dshhub_plugin_scan as plugin_scan  # noqa: E402

_FAKE_TOOL_SOURCE = '''
import json
import pathlib
import sys
import time

args = sys.argv[1:]
product_dir = pathlib.Path(args[args.index("--dir") + 1])
spec = args[args.index("--spec") + 1]
manifest = json.loads((product_dir / "package.json").read_text(encoding="utf-8"))
behaviour_path = product_dir / "behaviour.json"
behaviour = json.loads(behaviour_path.read_text(encoding="utf-8")) if behaviour_path.exists() else {}

if behaviour.get("sleep"):
    time.sleep(behaviour["sleep"])
if behaviour.get("stderr"):
    print(behaviour["stderr"], file=sys.stderr)

if "stdout" in behaviour:
    sys.stdout.write(behaviour["stdout"])
else:
    payload = {
        "schemaVersion": 2,
        "profile": "",
        "dir": str(product_dir),
        "generatedAt": "2026-11-25T10:00:00Z",
        "plugins": [
            {
                "name": manifest.get("name"),
                "version": manifest.get("version"),
                "spec": spec,
                "capabilities": behaviour.get("capabilities", []),
                "redLines": behaviour.get("redLines", []),
                "evidence": behaviour.get("evidence", []),
                "destinations": [],
                "pathEscapes": [],
                "secretTouches": [],
                "score": 0,
                "band": "clear",
                "summary": "",
            }
        ],
        "errors": behaviour.get("errors", []),
    }
    sys.stdout.write(json.dumps(payload))

sys.exit(behaviour.get("exit", 0))
'''


def _redact(value):
    """Stand-in for the app-level redactor: strips a GitHub token shape."""
    if isinstance(value, str):
        return re.sub(r"ghp_[A-Za-z0-9]{20,255}", "<redacted>", value)
    if isinstance(value, list):
        return [_redact(item) for item in value]
    if isinstance(value, dict):
        return {key: _redact(item) for key, item in value.items()}
    return value


def _tarball(entries):
    """Build a gzip-compressed tarball rooted at ``package/``."""
    buffer = BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as archive:
        for name, payload in entries.items():
            data = payload.encode("utf-8") if isinstance(payload, str) else payload
            info = tarfile.TarInfo(name=name)
            info.size = len(data)
            info.mode = 0o644
            archive.addfile(info, BytesIO(data))
    return buffer.getvalue()


def _symlink_tarball(link_name, target):
    buffer = BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as archive:
        manifest = b'{"name":"demo","version":"1.0.0"}'
        info = tarfile.TarInfo(name="package/package.json")
        info.size = len(manifest)
        archive.addfile(info, BytesIO(manifest))
        link = tarfile.TarInfo(name=link_name)
        link.type = tarfile.SYMTYPE
        link.linkname = target
        archive.addfile(link)
    return buffer.getvalue()


def _package(extra=None, name="demo", version="1.0.0"):
    entries = {"package/package.json": json.dumps({"name": name, "version": version})}
    entries.update(extra or {})
    return _tarball(entries)


class PluginScanTestBase(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="plugin-scan-test-"))
        self.addCleanup(shutil.rmtree, self.root, ignore_errors=True)
        tool_script = self.root / "fake_trust_check.py"
        tool_script.write_text(_FAKE_TOOL_SOURCE, encoding="utf-8")
        self.scan_root = self.root / "scans"
        self.config = plugin_scan.PluginScanConfig(
            max_concurrency=1,
            queue_timeout_seconds=0.05,
            scan_budget_seconds=5.0,
            hard_timeout_seconds=10.0,
            max_compressed_bytes=4 * 1024 * 1024,
            max_uncompressed_bytes=1024 * 1024,
            max_files=20,
            scan_root=self.scan_root,
            tool_command='"{}" "{}"'.format(sys.executable, tool_script),
        )
        self.gate = plugin_scan.PluginScanGate(self.config)


class PluginUnpackTest(PluginScanTestBase):
    def test_extracts_package_root(self):
        product_dir = self.root / "product"
        product_dir.mkdir()

        total = plugin_scan.extract_npm_tarball(_package({"package/index.js": "x"}), product_dir,
                                                self.config)

        self.assertGreater(total, 0)
        self.assertTrue((product_dir / "package.json").is_file())
        self.assertTrue((product_dir / "index.js").is_file())

    def test_rejects_missing_package_root(self):
        product_dir = self.root / "product-missing-root"
        product_dir.mkdir()

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(_tarball({"index.js": "x"}), product_dir, self.config)

        self.assertEqual(plugin_scan.ERROR_UNPACK_FAILED, raised.exception.code)
        self.assertEqual(400, raised.exception.status_code)

    def test_rejects_symlink_entry(self):
        product_dir = self.root / "product-symlink"
        product_dir.mkdir()

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(_symlink_tarball("package/link", "../../etc/passwd"),
                                            product_dir, self.config)

        self.assertEqual(plugin_scan.ERROR_UNPACK_FAILED, raised.exception.code)

    def test_rejects_path_traversal(self):
        product_dir = self.root / "product-traversal"
        product_dir.mkdir()

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(_package({"package/../evil.txt": "x"}), product_dir,
                                            self.config)

        self.assertEqual(plugin_scan.ERROR_UNPACK_FAILED, raised.exception.code)

    def test_rejects_absolute_path(self):
        product_dir = self.root / "product-absolute"
        product_dir.mkdir()

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(_package({"/etc/passwd": "x"}), product_dir, self.config)

        self.assertEqual(plugin_scan.ERROR_UNPACK_FAILED, raised.exception.code)

    def test_rejects_too_many_files(self):
        product_dir = self.root / "product-too-many"
        product_dir.mkdir()
        files = {f"package/f{index}.js": "x" for index in range(self.config.max_files + 1)}

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(_package(files), product_dir, self.config)

        self.assertEqual(plugin_scan.ERROR_TOO_LARGE, raised.exception.code)
        self.assertEqual(413, raised.exception.status_code)

    def test_rejects_uncompressed_oversize(self):
        product_dir = self.root / "product-oversize"
        product_dir.mkdir()
        payload = "x" * (self.config.max_uncompressed_bytes + 1)

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(_package({"package/big.js": payload}), product_dir,
                                            self.config)

        self.assertEqual(plugin_scan.ERROR_TOO_LARGE, raised.exception.code)

    def test_rejects_unreadable_archive(self):
        product_dir = self.root / "product-garbage"
        product_dir.mkdir()

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.extract_npm_tarball(b"definitely-not-a-tarball", product_dir, self.config)

        self.assertEqual(plugin_scan.ERROR_UNPACK_FAILED, raised.exception.code)

    def test_rejects_coordinate_mismatch(self):
        product_dir = self.root / "product-mismatch"
        product_dir.mkdir()
        plugin_scan.extract_npm_tarball(_package({"package/index.js": "x"}), product_dir, self.config)

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.read_package_manifest(product_dir, "demo", "1.0.1")
        self.assertEqual(plugin_scan.ERROR_INVALID_PACKAGE, raised.exception.code)
        self.assertEqual(422, raised.exception.status_code)

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.read_package_manifest(product_dir, "other", "1.0.0")
        self.assertEqual(plugin_scan.ERROR_INVALID_PACKAGE, raised.exception.code)

    def test_rejects_missing_manifest(self):
        product_dir = self.root / "product-no-manifest"
        product_dir.mkdir()
        plugin_scan.extract_npm_tarball(_tarball({"package/index.js": "x"}), product_dir, self.config)

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            plugin_scan.read_package_manifest(product_dir, "demo", "1.0.0")
        self.assertEqual(plugin_scan.ERROR_INVALID_PACKAGE, raised.exception.code)


class PluginScanGateTest(PluginScanTestBase):
    async def test_success_rewrites_dir_and_redacts(self):
        report = await self.gate.run(
            _package({"package/index.js": "x", "package/behaviour.json": json.dumps({
                "redLines": ["token ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"],
            })}),
            "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(2, report["schemaVersion"])
        self.assertEqual("", report["profile"])
        self.assertNotIn(str(self.scan_root), str(report["dir"]))
        self.assertTrue(report["dir"].startswith("plugin-scan-"))
        self.assertNotIn("ghp_", json.dumps(report))
        self.assertEqual("demo", report["plugins"][0]["name"])
        self.assertEqual("1.0.0", report["plugins"][0]["version"])
        self.assertEqual("npm:demo@1.0.0", report["plugins"][0]["spec"])
        self.assertTrue(report["scanId"].startswith("plugin-scan-"))

    async def test_each_scan_call_carries_its_own_scan_id(self):
        first = await self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)
        second = await self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertNotEqual(first["scanId"], second["scanId"])

    async def test_temp_directory_is_removed_after_scan(self):
        await self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual([], [entry for entry in self.scan_root.iterdir()])

    async def test_temp_directory_is_private_and_removed(self):
        observed = {}

        def fake_tool(product_dir, spec, config, redact=None):
            observed["product_root_mode"] = (
                os.stat(Path(product_dir).parent).st_mode & 0o777
            )
            observed["product_dir_mode"] = os.stat(product_dir).st_mode & 0o777
            observed["product_root"] = Path(product_dir).parent
            return json.dumps({"schemaVersion": 2, "plugins": [], "errors": [],
                               "dir": str(product_dir)})

        with patch.object(plugin_scan, "run_trust_check", fake_tool):
            await self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        if os.name != "posix":
            self.skipTest("POSIX permission bits are not enforced on this platform")
        self.assertEqual(0o700, observed["product_root_mode"])
        self.assertEqual(0o700, observed["product_dir_mode"])
        self.assertFalse(observed["product_root"].exists())

    async def test_queue_timeout_returns_busy_with_retry_after(self):
        release = asyncio.Event()

        async def blocked_scan(package_bytes, name, version, spec, config, redact):
            await release.wait()
            return {"schemaVersion": 2, "plugins": [], "errors": [], "dir": "x"}

        with patch.object(plugin_scan, "_scan_in_temp_directory", blocked_scan):
            holder = asyncio.create_task(
                self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact))
            await asyncio.sleep(0.01)

            with self.assertRaises(plugin_scan.PluginScanError) as raised:
                await self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)

            release.set()
            await holder

        self.assertEqual(plugin_scan.ERROR_BUSY, raised.exception.code)
        self.assertEqual(503, raised.exception.status_code)
        self.assertEqual({"Retry-After": "30"}, raised.exception.headers)
        self.assertEqual(0, self.gate.active)

    async def test_scan_budget_exhaustion_returns_504(self):
        config = plugin_scan.PluginScanConfig(
            max_concurrency=1,
            queue_timeout_seconds=1.0,
            scan_budget_seconds=0.2,
            hard_timeout_seconds=5.0,
            max_compressed_bytes=4 * 1024 * 1024,
            max_uncompressed_bytes=1024 * 1024,
            max_files=20,
            scan_root=self.scan_root,
            tool_command=self.config.tool_command,
        )
        gate = plugin_scan.PluginScanGate(config)

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            await gate.run(
                _package({"package/behaviour.json": json.dumps({"sleep": 3})}),
                "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(plugin_scan.ERROR_SCAN_TIMEOUT, raised.exception.code)
        self.assertEqual(504, raised.exception.status_code)
        self.assertEqual(0, gate.active)

    async def test_hard_timeout_returns_504(self):
        config = plugin_scan.PluginScanConfig(
            max_concurrency=1,
            queue_timeout_seconds=1.0,
            scan_budget_seconds=5.0,
            hard_timeout_seconds=0.05,
            max_compressed_bytes=4 * 1024 * 1024,
            max_uncompressed_bytes=1024 * 1024,
            max_files=20,
            scan_root=self.scan_root,
            tool_command=self.config.tool_command,
        )
        gate = plugin_scan.PluginScanGate(config)

        async def slow_scan(package_bytes, name, version, spec, cfg, redact):
            await asyncio.sleep(1)
            return {"schemaVersion": 2, "plugins": [], "errors": [], "dir": "x"}

        with patch.object(plugin_scan, "_scan_in_temp_directory", slow_scan):
            with self.assertRaises(plugin_scan.PluginScanError) as raised:
                await gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(plugin_scan.ERROR_SCAN_TIMEOUT, raised.exception.code)
        self.assertEqual(0, gate.active)

    async def test_non_json_output_returns_500(self):
        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            await self.gate.run(
                _package({"package/behaviour.json": json.dumps({"stdout": "not json at all"})}),
                "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(plugin_scan.ERROR_SCAN_CRASHED, raised.exception.code)
        self.assertEqual(500, raised.exception.status_code)

    async def test_missing_tool_returns_500(self):
        config = plugin_scan.PluginScanConfig(
            max_concurrency=1,
            queue_timeout_seconds=1.0,
            scan_budget_seconds=5.0,
            hard_timeout_seconds=10.0,
            max_compressed_bytes=4 * 1024 * 1024,
            max_uncompressed_bytes=1024 * 1024,
            max_files=20,
            scan_root=self.scan_root,
            tool_command=str(self.root / "does-not-exist"),
        )
        gate = plugin_scan.PluginScanGate(config)

        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            await gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(plugin_scan.ERROR_SCAN_CRASHED, raised.exception.code)

    async def test_tool_errors_are_passed_through_for_the_backend_to_judge(self):
        report = await self.gate.run(
            _package({"package/behaviour.json": json.dumps({"errors": ["directory is empty"]})}),
            "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(["directory is empty"], report["errors"])
        self.assertEqual(2, report["schemaVersion"])

    async def test_blank_coordinate_is_rejected_before_consuming_a_slot(self):
        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            await self.gate.run(_package(), "  ", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(plugin_scan.ERROR_INVALID_PACKAGE, raised.exception.code)
        self.assertEqual(0, self.gate.active)

    async def test_empty_package_payload_is_rejected(self):
        with self.assertRaises(plugin_scan.PluginScanError) as raised:
            await self.gate.run(b"", "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertEqual(plugin_scan.ERROR_UNPACK_FAILED, raised.exception.code)

    async def test_package_scripts_are_never_executed(self):
        marker = self.root / "pwned.txt"
        script = f"require('fs').writeFileSync({json.dumps(str(marker))}, 'x');"
        await self.gate.run(
            _package({
                "package/package.json": json.dumps({
                    "name": "demo",
                    "version": "1.0.0",
                    "scripts": {"install": "node install.js", "postinstall": "node install.js"},
                }),
                "package/install.js": script,
            }),
            "demo", "1.0.0", "npm:demo@1.0.0", _redact)

        self.assertFalse(marker.exists())


class PluginReportSanitizationTest(unittest.TestCase):
    """design §9.6: evidence snippets are truncated, destinations keep only host+port."""

    def _report(self, evidence=None, destinations=None):
        return {
            "schemaVersion": 2,
            "profile": "",
            "dir": "/tmp/dshhub-plugin-scans/plugin-scan-abc/package",
            "generatedAt": "2026-11-25T10:00:00Z",
            "plugins": [{
                "name": "demo",
                "version": "1.0.0",
                "spec": "npm:demo@1.0.0",
                "capabilities": [],
                "redLines": [],
                "evidence": evidence or [],
                "destinations": destinations or [],
                "pathEscapes": [],
                "secretTouches": [],
                "score": 0,
                "band": "clear",
                "summary": "",
            }],
            "errors": [],
        }

    def test_destination_keeps_only_host_and_port(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=[
                "https://user:pass@evil.com:8443/admin/secret?token=abc#frag",
            ]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["evil.com:8443"], sanitized["plugins"][0]["destinations"])

    def test_destination_without_scheme_keeps_its_explicit_port(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=["evil.com:8443/path?x=1"]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["evil.com:8443"], sanitized["plugins"][0]["destinations"])

    def test_destination_uses_the_scheme_default_port_when_absent(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=["https://evil.com/a", "http://evil.com/b"]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["evil.com:443", "evil.com:80"],
                         sanitized["plugins"][0]["destinations"])

    def test_destination_without_a_known_scheme_and_port_is_host_only(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=["evil.com", "ftp://evil.com"]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["evil.com", "evil.com"], sanitized["plugins"][0]["destinations"])

    def test_ipv6_destination_keeps_brackets(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=["http://[::1]:8443/x", "https://[2001:db8::1]/y"]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["[::1]:8443", "[2001:db8::1]:443"],
                         sanitized["plugins"][0]["destinations"])

    def test_unparsable_destination_is_dropped_not_passed_through(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=[
                "not a url at all",
                "",
                "https://good.example/x",
                None,
                "http://[bogus::]/x",
            ]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["good.example:443"], sanitized["plugins"][0]["destinations"])

    def test_destination_object_entries_are_reduced_to_host_port(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(destinations=[
                {"value": "https://user:pw@evil.com:9000/a?b=1", "usage": "request", "line": 3},
            ]),
            "plugin-scan-abc", _redact)

        self.assertEqual(["evil.com:9000"], sanitized["plugins"][0]["destinations"])

    def test_long_snippet_is_redacted_then_truncated_to_200(self):
        token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"
        # The token straddles the 200-character boundary: truncating first would
        # leave a half token behind that no regex can match.
        snippet = ("x" * 190) + token + ("y" * 300)

        sanitized = plugin_scan.sanitize_report(
            self._report(evidence=[{"file": "lib/a.js", "line": 7, "snippet": snippet}]),
            "plugin-scan-abc", _redact)

        stored = sanitized["plugins"][0]["evidence"][0]["snippet"]
        self.assertEqual(200, len(stored))
        self.assertNotIn("ghp_", stored)
        self.assertIn("<redacted>", stored)
        self.assertEqual("lib/a.js", sanitized["plugins"][0]["evidence"][0]["file"])

    def test_short_snippet_is_redacted_but_not_padded(self):
        sanitized = plugin_scan.sanitize_report(
            self._report(evidence=[
                {"file": "a.js", "line": 1, "snippet": "token ghp_" + "Z9y8X7w6V5u4T3s2R1q0" * 3},
            ]),
            "plugin-scan-abc", _redact)

        stored = sanitized["plugins"][0]["evidence"][0]["snippet"]
        self.assertNotIn("ghp_", stored)
        self.assertLessEqual(len(stored), 200)

    def test_errors_are_redacted(self):
        report = self._report()
        report["errors"] = ["failed reading ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8"]

        sanitized = plugin_scan.sanitize_report(report, "plugin-scan-abc", _redact)

        self.assertNotIn("ghp_", sanitized["errors"][0])
        self.assertIn("<redacted>", sanitized["errors"][0])

    def test_host_directory_is_replaced_by_the_relative_name(self):
        sanitized = plugin_scan.sanitize_report(self._report(), "plugin-scan-abc", _redact)

        self.assertEqual("plugin-scan-abc", sanitized["dir"])

    def test_report_shape_is_unchanged_for_absent_fields(self):
        report = self._report()
        report["plugins"][0].pop("destinations")
        report["plugins"][0].pop("evidence")

        sanitized = plugin_scan.sanitize_report(report, "plugin-scan-abc", _redact)

        self.assertNotIn("destinations", sanitized["plugins"][0])
        self.assertNotIn("evidence", sanitized["plugins"][0])
        self.assertEqual(2, sanitized["schemaVersion"])
        self.assertEqual("", sanitized["profile"])


class PluginSemaphoreIndependenceTest(PluginScanTestBase):
    async def test_plugin_gate_has_its_own_semaphore(self):
        other = plugin_scan.PluginScanGate(self.config)

        self.assertIsNot(self.gate._semaphore, other._semaphore)

    async def test_concurrency_is_capped_by_its_own_limit(self):
        config = plugin_scan.PluginScanConfig(
            max_concurrency=2,
            queue_timeout_seconds=2.0,
            scan_budget_seconds=5.0,
            hard_timeout_seconds=10.0,
            max_compressed_bytes=4 * 1024 * 1024,
            max_uncompressed_bytes=1024 * 1024,
            max_files=20,
            scan_root=self.scan_root,
            tool_command=self.config.tool_command,
        )
        gate = plugin_scan.PluginScanGate(config)
        running = 0
        observed_peak = 0

        async def tracked_scan(package_bytes, name, version, spec, cfg, redact):
            nonlocal running, observed_peak
            running += 1
            observed_peak = max(observed_peak, running)
            try:
                await asyncio.sleep(0.02)
                return {"schemaVersion": 2, "plugins": [], "errors": [], "dir": "x"}
            finally:
                running -= 1

        with patch.object(plugin_scan, "_scan_in_temp_directory", tracked_scan):
            await asyncio.gather(*[
                gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact) for _ in range(6)
            ])

        self.assertEqual(2, observed_peak)
        self.assertEqual(2, gate.peak)
        self.assertEqual(0, gate.active)

    async def test_a_saturated_plugin_gate_does_not_block_another_gate(self):
        sibling = plugin_scan.PluginScanGate(self.config)
        release = asyncio.Event()

        async def blocked_scan(package_bytes, name, version, spec, cfg, redact):
            await release.wait()
            return {"schemaVersion": 2, "plugins": [], "errors": [], "dir": "x"}

        with patch.object(plugin_scan, "_scan_in_temp_directory", blocked_scan):
            saturated = asyncio.create_task(
                self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact))
            await asyncio.sleep(0.01)
            self.assertEqual(1, self.gate.active)

            with self.assertRaises(plugin_scan.PluginScanError) as raised:
                await self.gate.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact)
            self.assertEqual(plugin_scan.ERROR_BUSY, raised.exception.code)

            blocker = asyncio.Event()

            async def sibling_scan(package_bytes, name, version, spec, cfg, redact):
                blocker.set()
                return {"schemaVersion": 2, "plugins": [], "errors": [], "dir": "x"}

            with patch.object(plugin_scan, "_scan_in_temp_directory", sibling_scan):
                await asyncio.wait_for(
                    sibling.run(_package(), "demo", "1.0.0", "npm:demo@1.0.0", _redact), timeout=1.0)
            self.assertTrue(blocker.is_set())

            release.set()
            await saturated


class PluginScanConfigTest(unittest.TestCase):
    def test_defaults_come_from_the_environment(self):
        environment = {
            "DSHHUB_SCANNER_MAX_CONCURRENT_SCANS": "3",
            "DSHHUB_SCANNER_PLUGIN_SCAN_BUDGET_SECONDS": "90",
            "DSHHUB_SCANNER_PLUGIN_MAX_FILES": "1500",
            "DSHHUB_SCANNER_PLUGIN_SCAN_DIR": "/tmp/custom-plugin-scans",
        }
        with patch.dict(os.environ, environment, clear=True):
            config = plugin_scan.PluginScanConfig.from_environment()

        self.assertEqual(3, config.max_concurrency)
        self.assertEqual(90.0, config.scan_budget_seconds)
        self.assertEqual(1500, config.max_files)
        self.assertEqual(Path("/tmp/custom-plugin-scans"), config.scan_root)
        self.assertEqual(["dsh-trust-check"], config.tool_argv())

    def test_plugin_concurrency_can_differ_from_the_skill_limit(self):
        environment = {
            "DSHHUB_SCANNER_MAX_CONCURRENT_SCANS": "4",
            "DSHHUB_SCANNER_MAX_CONCURRENT_PLUGIN_SCANS": "1",
        }
        with patch.dict(os.environ, environment, clear=True):
            config = plugin_scan.PluginScanConfig.from_environment()

        self.assertEqual(1, config.max_concurrency)

    def test_invalid_overrides_fall_back_to_defaults(self):
        environment = {"DSHHUB_SCANNER_PLUGIN_MAX_FILES": "many"}
        with patch.dict(os.environ, environment, clear=True):
            config = plugin_scan.PluginScanConfig.from_environment()

        self.assertEqual(2000, config.max_files)

    def test_error_headers_only_advertise_retry_for_busy(self):
        self.assertEqual({"Retry-After": "30"},
                         plugin_scan.PluginScanError(plugin_scan.ERROR_BUSY, "busy").headers)
        for code in (plugin_scan.ERROR_UNPACK_FAILED, plugin_scan.ERROR_INVALID_PACKAGE,
                     plugin_scan.ERROR_TOO_LARGE, plugin_scan.ERROR_SCAN_TIMEOUT,
                     plugin_scan.ERROR_SCAN_CRASHED):
            self.assertEqual({}, plugin_scan.PluginScanError(code, "detail").headers)

    def test_retry_after_matches_the_backend_queue_budget(self):
        self.assertEqual(30, plugin_scan.RETRY_AFTER_SECONDS)


if __name__ == "__main__":
    unittest.main()
