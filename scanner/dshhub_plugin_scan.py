"""Plugin trust-check scan job used by the DSHHub scanner container.

The module owns the whole plugin scan pipeline behind ``POST /scan-plugin-upload``:

1. a **dedicated** concurrency semaphore so plugin scans can never starve skill scans;
2. a bounded 30 s queue wait that answers ``503 busy`` with ``Retry-After: 30``;
3. a per-request ``0700`` temp directory that is always removed;
4. a *safe* gzip-tarball unpack (``package/`` root, regular files only, no symlink,
   no traversal, size and file-count ceilings) that **never executes package code**;
5. a single ``dsh-trust-check --dir … --spec … --json`` subprocess inside a 120 s
   budget, with ``stderr`` redacted into the container log;
6. strict JSON parsing of ``stdout`` plus recursive credential redaction of the
   report and rewriting of ``dir`` to a container-relative directory name.

Only the Python standard library is imported here on purpose: the scan job stays
unit-testable without FastAPI, Node or the ``dsh-trust-check`` package installed.
"""

import asyncio
import dataclasses
import functools
import io
import ipaddress
import json
import logging
import os
import re
import shlex
import shutil
import subprocess
import tarfile
import tempfile
import urllib.parse
import uuid
from pathlib import Path
from typing import Callable, Dict, List, Optional

_LOG = logging.getLogger(__name__)

#: Stable scanner-side error codes (see design §9.1). The backend maps them to
#: ``VALIDATION_FAILED`` (non retryable) or ``retryLater`` (retryable).
ERROR_UNPACK_FAILED = "unpack_failed"
ERROR_INVALID_PACKAGE = "invalid_package"
ERROR_TOO_LARGE = "too_large"
ERROR_BUSY = "busy"
ERROR_SCAN_TIMEOUT = "scan_timeout"
ERROR_SCAN_CRASHED = "scan_crashed"

_HTTP_STATUS_BY_CODE = {
    ERROR_UNPACK_FAILED: 400,
    ERROR_INVALID_PACKAGE: 422,
    ERROR_TOO_LARGE: 413,
    ERROR_BUSY: 503,
    ERROR_SCAN_TIMEOUT: 504,
    ERROR_SCAN_CRASHED: 500,
}

#: Advertised client backoff for a saturated plugin scan gate (seconds).
RETRY_AFTER_SECONDS = 30

#: A normalised npm tarball stores every entry below this single root segment.
PACKAGE_ROOT = "package"

#: ``plugins[0]`` must expose these five fields for the gate to judge a report.
MANDATORY_PLUGIN_FIELDS = ("name", "version", "spec", "capabilities", "redLines")

_DEFAULT_SCAN_DIR = "/tmp/dshhub-plugin-scans"
_DEFAULT_TOOL = "dsh-trust-check"
_HERMETIC_ENVIRONMENT_KEYS = ("PATH", "LANG", "LC_ALL", "TZ")

#: design §9.6: evidence snippets are truncated to this many characters.
MAX_EVIDENCE_SNIPPET_CHARS = 200

#: design §9.6: default ports used when a destination omits an explicit port.
_DEFAULT_PORTS_BY_SCHEME = {"http": 80, "https": 443}

#: A destination host must look like a DNS name / IPv4 literal; everything else is dropped.
_HOSTNAME_PATTERN = re.compile(r"^[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?$")

#: Fields a destination entry may carry its address in when the tool emits objects.
_DESTINATION_ADDRESS_KEYS = ("value", "url", "host", "literal", "address", "target", "raw")


class PluginScanError(Exception):
    """A stable, contract-visible plugin scan failure."""

    def __init__(self, code: str, detail: str) -> None:
        """Store the stable code and a redaction-safe human explanation."""
        super().__init__(f"{code}: {detail}")
        self.code = code
        self.detail = detail

    @property
    def status_code(self) -> int:
        """HTTP status advertised in the scanner contract for this code."""
        return _HTTP_STATUS_BY_CODE[self.code]

    @property
    def headers(self) -> Dict[str, str]:
        """Extra response headers; only ``busy`` carries a retry hint."""
        if self.code == ERROR_BUSY:
            return {"Retry-After": str(RETRY_AFTER_SECONDS)}
        return {}

    def as_payload(self) -> Dict[str, str]:
        """Render the ``{"error", "detail"}`` body from design §9.1."""
        return {"error": self.code, "detail": self.detail}


def _env_int(name: str, default: int, minimum: int = 1) -> int:
    """Read a positive integer override without ever failing the container start."""
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        return max(minimum, int(raw.strip()))
    except ValueError:
        _LOG.warning("Ignoring non-integer value for %s: %r", name, raw)
        return default


def _env_float(name: str, default: float, minimum: float = 0.001) -> float:
    """Read a positive float override without ever failing the container start."""
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        return max(minimum, float(raw.strip()))
    except ValueError:
        _LOG.warning("Ignoring non-numeric value for %s: %r", name, raw)
        return default


@dataclasses.dataclass(frozen=True)
class PluginScanConfig:
    """Immutable knobs for one scanner process; every value comes from the env."""

    max_concurrency: int = 1
    queue_timeout_seconds: float = 30.0
    scan_budget_seconds: float = 120.0
    hard_timeout_seconds: float = 130.0
    max_compressed_bytes: int = 110_100_480
    max_uncompressed_bytes: int = 52_428_800
    max_files: int = 2000
    scan_root: Path = Path(_DEFAULT_SCAN_DIR)
    tool_command: str = _DEFAULT_TOOL

    @classmethod
    def from_environment(cls) -> "PluginScanConfig":
        """Build the configuration from ``DSHHUB_SCANNER_*`` environment variables.

        Concurrency defaults to the skill-scan limit so a single-container dev
        deployment keeps one scan at a time, but the semaphore itself is always a
        separate object (that is what keeps the two scan families independent).
        """
        skill_concurrency = _env_int("DSHHUB_SCANNER_MAX_CONCURRENT_SCANS", 1)
        tool_command = (os.getenv("DSHHUB_SCANNER_PLUGIN_TOOL") or _DEFAULT_TOOL).strip()
        scan_root = (os.getenv("DSHHUB_SCANNER_PLUGIN_SCAN_DIR") or _DEFAULT_SCAN_DIR).strip()
        return cls(
            max_concurrency=_env_int(
                "DSHHUB_SCANNER_MAX_CONCURRENT_PLUGIN_SCANS", skill_concurrency
            ),
            queue_timeout_seconds=_env_float(
                "DSHHUB_SCANNER_PLUGIN_QUEUE_TIMEOUT_SECONDS", 30.0
            ),
            scan_budget_seconds=_env_float(
                "DSHHUB_SCANNER_PLUGIN_SCAN_BUDGET_SECONDS", 120.0
            ),
            hard_timeout_seconds=_env_float(
                "DSHHUB_SCANNER_PLUGIN_HARD_TIMEOUT_SECONDS", 130.0
            ),
            max_compressed_bytes=_env_int(
                "DSHHUB_SCANNER_PLUGIN_MAX_COMPRESSED_BYTES", 110_100_480
            ),
            max_uncompressed_bytes=_env_int(
                "DSHHUB_SCANNER_PLUGIN_MAX_UNCOMPRESSED_BYTES", 52_428_800
            ),
            max_files=_env_int("DSHHUB_SCANNER_PLUGIN_MAX_FILES", 2000),
            scan_root=Path(scan_root or _DEFAULT_SCAN_DIR),
            tool_command=tool_command or _DEFAULT_TOOL,
        )

    def tool_argv(self) -> List[str]:
        """Split the configured CLI into an argument vector.

        The value is normally a bare binary path (``/usr/local/bin/dsh-trust-check``),
        but allowing an interpreter prefix keeps wrapper scripts and the test-suite
        portable. It is always executed with ``shell=False``.
        """
        if Path(self.tool_command).is_file():
            return [self.tool_command]
        parts = shlex.split(self.tool_command)
        return parts or [_DEFAULT_TOOL]


def _package_relative_path(member_name: str) -> Optional[str]:
    """Validate one tarball member name and strip the ``package/`` root.

    Returns ``None`` for the ``package`` root entry itself. Raises
    :class:`PluginScanError` (``unpack_failed``) for absolute paths, Windows
    drive prefixes, ``..`` segments, control characters or a missing
    ``package/`` root.
    """
    if not member_name:
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive member has an empty name")
    if "\x00" in member_name:
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive member name contains a NUL byte")

    normalized = member_name.replace("\\", "/")
    if normalized.startswith("/"):
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive contains an absolute path")
    if len(normalized) > 1 and normalized[1] == ":":
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive contains a drive-qualified path")

    parts = [part for part in normalized.split("/") if part not in ("", ".")]
    if not parts:
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive member name resolves to no path")
    if any(part == ".." for part in parts):
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive contains a parent directory reference")
    if parts[0] != PACKAGE_ROOT:
        raise PluginScanError(
            ERROR_UNPACK_FAILED, "archive is not rooted at a single package/ directory"
        )

    relative = parts[1:]
    if not relative:
        return None
    return "/".join(relative)


def _is_within(base: Path, target: Path) -> bool:
    """Return whether ``target`` stays inside ``base`` after lexical resolution."""
    try:
        target.relative_to(base)
    except ValueError:
        return False
    return True


def extract_npm_tarball(
    archive_bytes: bytes, product_dir: Path, config: PluginScanConfig
) -> int:
    """Unpack a normalised npm tarball into ``product_dir`` and return the byte count.

    Package code is never executed: only ``tarfile`` metadata and file contents
    are read. Symlinks, hard links, device nodes and FIFOs are rejected outright.
    """
    total_bytes = 0
    file_count = 0
    try:
        with tarfile.open(fileobj=io.BytesIO(archive_bytes), mode="r:gz") as archive:
            for member in archive:
                if member.isdir():
                    continue
                if not member.isreg():
                    raise PluginScanError(
                        ERROR_UNPACK_FAILED,
                        "archive contains a symbolic link or non-regular entry",
                    )
                relative = _package_relative_path(member.name)
                if relative is None:
                    continue
                file_count += 1
                if file_count > config.max_files:
                    raise PluginScanError(
                        ERROR_TOO_LARGE,
                        f"archive contains more than {config.max_files} files",
                    )
                if member.size < 0 or member.size > config.max_uncompressed_bytes:
                    raise PluginScanError(
                        ERROR_TOO_LARGE,
                        "archive entry exceeds the uncompressed size limit",
                    )
                total_bytes += member.size
                if total_bytes > config.max_uncompressed_bytes:
                    raise PluginScanError(
                        ERROR_TOO_LARGE,
                        "archive exceeds the uncompressed size limit",
                    )
                target = product_dir.joinpath(*relative.split("/"))
                if not _is_within(product_dir, target):
                    raise PluginScanError(
                        ERROR_UNPACK_FAILED, "archive member escapes the extraction directory"
                    )
                target.parent.mkdir(parents=True, exist_ok=True)
                source = archive.extractfile(member)
                if source is None:
                    raise PluginScanError(
                        ERROR_UNPACK_FAILED, "archive member content could not be read"
                    )
                with source, target.open("wb") as handle:
                    shutil.copyfileobj(source, handle, length=64 * 1024)
    except PluginScanError:
        raise
    except (tarfile.TarError, OSError, EOFError) as exc:
        raise PluginScanError(
            ERROR_UNPACK_FAILED, "archive is not a readable gzip-compressed tarball"
        ) from exc

    if file_count == 0:
        raise PluginScanError(ERROR_UNPACK_FAILED, "archive contains no files under package/")
    return total_bytes


def read_package_manifest(product_dir: Path, name: str, version: str) -> dict:
    """Load ``package.json`` and re-verify the coordinate against the request."""
    manifest_path = product_dir / "package.json"
    if not manifest_path.is_file():
        raise PluginScanError(
            ERROR_INVALID_PACKAGE, "package.json is missing from the package root"
        )
    try:
        manifest = json.loads(manifest_path.read_bytes().decode("utf-8"))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise PluginScanError(
            ERROR_INVALID_PACKAGE, "package.json is not readable UTF-8 JSON"
        ) from exc
    if not isinstance(manifest, dict):
        raise PluginScanError(ERROR_INVALID_PACKAGE, "package.json must be a JSON object")

    declared_name = manifest.get("name")
    declared_version = manifest.get("version")
    if declared_name != name:
        raise PluginScanError(
            ERROR_INVALID_PACKAGE, "package.json name does not match the request"
        )
    if declared_version != version:
        raise PluginScanError(
            ERROR_INVALID_PACKAGE, "package.json version does not match the request"
        )
    return manifest


def _redact_stderr(stderr: str, redact: Optional[Callable[[object], object]]) -> str:
    """Apply the shared credential redaction to subprocess stderr before logging."""
    if not stderr:
        return ""
    if redact is None:
        return "<redacted: no redactor configured>"
    try:
        return str(redact(stderr))
    except Exception:  # pragma: no cover - defensive, redaction must never leak
        return "<redacted: redaction failed>"


def _tool_environment(product_dir: Path) -> Dict[str, str]:
    """Build a hermetic environment so the CLI cannot pick up host plugin state."""
    environment = {"PATH": os.environ.get("PATH", "/usr/local/bin:/usr/bin:/bin")}
    for key in _HERMETIC_ENVIRONMENT_KEYS:
        if key in os.environ:
            environment[key] = os.environ[key]
    environment.setdefault("LANG", "C.UTF-8")
    environment["HOME"] = str(product_dir)
    environment["NO_COLOR"] = "1"
    environment["npm_config_update_notifier"] = "false"
    return environment


def run_trust_check(
    product_dir: Path,
    spec: str,
    config: PluginScanConfig,
    redact: Optional[Callable[[object], object]] = None,
) -> str:
    """Spawn ``dsh-trust-check --dir … --spec … --json`` and return raw stdout.

    ``--exit-code`` is deliberately **not** passed: the gate parses JSON, and with
    ``--exit-code`` a perfectly good ``red``/``review`` report would leave through
    the error branch.
    """
    command = [
        *config.tool_argv(),
        "--dir",
        str(product_dir),
        "--spec",
        spec,
        "--json",
    ]
    try:
        completed = subprocess.run(
            command,
            capture_output=True,
            timeout=config.scan_budget_seconds,
            check=False,
            cwd=str(product_dir),
            env=_tool_environment(product_dir),
            text=True,
            encoding="utf-8",
            errors="replace",
        )
    except FileNotFoundError as exc:
        raise PluginScanError(
            ERROR_SCAN_CRASHED, "the plugin trust-check CLI is not available in the scanner image"
        ) from exc
    except PermissionError as exc:
        raise PluginScanError(
            ERROR_SCAN_CRASHED, "the plugin trust-check CLI is not executable"
        ) from exc
    except subprocess.TimeoutExpired as exc:
        raise PluginScanError(
            ERROR_SCAN_TIMEOUT,
            f"plugin scan exceeded the {int(config.scan_budget_seconds)}s budget",
        ) from exc
    except OSError as exc:
        raise PluginScanError(
            ERROR_SCAN_CRASHED, "the plugin trust-check CLI could not be started"
        ) from exc

    if completed.stderr:
        _LOG.warning(
            "dsh-trust-check stderr (spec=%s): %s",
            spec,
            _redact_stderr(completed.stderr, redact),
        )
    return completed.stdout or ""


def parse_report(stdout: str) -> dict:
    """Strictly parse the CLI report; anything else is a retryable crash."""
    if not stdout or not stdout.strip():
        raise PluginScanError(
            ERROR_SCAN_CRASHED, "dsh-trust-check produced no JSON report"
        )
    try:
        report = json.loads(stdout)
    except json.JSONDecodeError as exc:
        raise PluginScanError(
            ERROR_SCAN_CRASHED, "dsh-trust-check output is not strict JSON"
        ) from exc
    if not isinstance(report, dict):
        raise PluginScanError(
            ERROR_SCAN_CRASHED, "dsh-trust-check report must be a JSON object"
        )
    return report


def _redact_text(text: str, redact: Optional[Callable[[object], object]]) -> str:
    """Apply the shared redaction to one string, never leaking on failure."""
    if redact is None:
        # No redactor configured: refuse to emit the raw text rather than guess.
        return "<redacted: no redactor configured>"
    try:
        return str(redact(text))
    except Exception:  # pragma: no cover - defensive, redaction must never leak
        return "<redacted: redaction failed>"


def _format_host(host: str) -> str:
    """Render a parsed host, restoring the brackets an IPv6 literal needs."""
    return f"[{host}]" if ":" in host else host


def _destination_host_port(raw: object) -> Optional[str]:
    """Reduce one literal destination to ``host`` or ``host:port`` (design §9.6).

    ``destinations[]`` must never carry userinfo, path, query or fragment: the
    governance page only needs "which host did this package talk to". Anything
    that cannot be parsed into a host is **dropped** instead of falling back to
    the original text, because the original text is exactly what may leak a
    credential.
    """
    if isinstance(raw, dict):
        address = next(
            (raw[key] for key in _DESTINATION_ADDRESS_KEYS if isinstance(raw.get(key), str)),
            None,
        )
        return _destination_host_port(address) if address is not None else None
    if not isinstance(raw, str):
        return None

    text = raw.strip()
    if not text:
        return None
    # ``urlsplit`` needs a scheme or an authority marker to populate ``netloc``.
    has_scheme = "://" in text
    candidate = text if has_scheme else "//" + text
    try:
        parsed = urllib.parse.urlsplit(candidate)
        host = parsed.hostname
        try:
            port = parsed.port
        except ValueError:
            # An out-of-range or non-numeric port is not a usable destination.
            return None
    except ValueError:
        return None

    if not host:
        return None
    if ":" in host:
        try:
            ipaddress.IPv6Address(host)
        except ValueError:
            return None
        rendered = _format_host(host)
    elif _HOSTNAME_PATTERN.match(host):
        rendered = host
    else:
        # Whitespace or punctuation means this was not a destination literal at all.
        return None

    if port is not None:
        return f"{rendered}:{port}"
    default_port = _DEFAULT_PORTS_BY_SCHEME.get(parsed.scheme.lower())
    if default_port is not None:
        return f"{rendered}:{default_port}"
    # Unknown or absent scheme: keep the host only, never invent a port.
    return rendered


def _sanitize_destinations(entries: object,
                          redact: Optional[Callable[[object], object]]) -> object:
    """Replace every destination with its ``host[:port]`` form, dropping the rest."""
    if not isinstance(entries, list):
        return entries
    sanitized: List[str] = []
    for entry in entries:
        host_port = _destination_host_port(entry)
        if host_port is None:
            continue
        sanitized.append(_redact_text(host_port, redact))
    return sanitized


def _sanitize_evidence(entries: object,
                       redact: Optional[Callable[[object], object]]) -> object:
    """Redact then truncate ``evidence[].snippet``.

    Order matters: truncating first can split a token so that the ``_STATUS_*``
    patterns no longer match it, which silently turns a redaction into a leak.
    """
    if not isinstance(entries, list):
        return entries
    sanitized = []
    for entry in entries:
        if not isinstance(entry, dict):
            sanitized.append(entry)
            continue
        item = dict(entry)
        snippet = item.get("snippet")
        if isinstance(snippet, str):
            item["snippet"] = _redact_text(snippet, redact)[:MAX_EVIDENCE_SNIPPET_CHARS]
        sanitized.append(item)
    return sanitized


def _sanitize_plugins(plugins: object,
                      redact: Optional[Callable[[object], object]]) -> object:
    """Apply the two §9.6 field rules to every plugin entry."""
    if not isinstance(plugins, list):
        return plugins
    sanitized = []
    for plugin in plugins:
        if not isinstance(plugin, dict):
            sanitized.append(plugin)
            continue
        item = dict(plugin)
        # Only rewrite fields the tool actually emitted: adding a null field would
        # change the report shape the backend parses.
        if "destinations" in item:
            item["destinations"] = _sanitize_destinations(item["destinations"], redact)
        if "evidence" in item:
            item["evidence"] = _sanitize_evidence(item["evidence"], redact)
        sanitized.append(item)
    return sanitized


def sanitize_report(
    report: dict,
    directory_name: str,
    redact: Optional[Callable[[object], object]] = None,
) -> dict:
    """Redact the report, apply the §9.6 field rules and hide the host temp path."""
    sanitized = dict(report)
    if redact is not None:
        redacted = redact(sanitized)
        if isinstance(redacted, dict):
            sanitized = redacted
    if "plugins" in sanitized:
        sanitized["plugins"] = _sanitize_plugins(sanitized["plugins"], redact)
    if isinstance(sanitized.get("errors"), list):
        sanitized["errors"] = [
            _redact_text(error, redact) if isinstance(error, str) else error
            for error in sanitized["errors"]
        ]
    # Written last so redaction can never leak the absolute host directory.
    sanitized["dir"] = directory_name
    return sanitized


async def _run_tool_in_thread(
    product_dir: Path,
    spec: str,
    config: PluginScanConfig,
    redact: Optional[Callable[[object], object]],
) -> str:
    """Run the blocking CLI call on a worker thread so the event loop stays free."""
    loop = asyncio.get_running_loop()
    return await loop.run_in_executor(
        None, functools.partial(run_trust_check, product_dir, spec, config, redact)
    )


async def _scan_in_temp_directory(
    package_bytes: bytes,
    name: str,
    version: str,
    spec: str,
    config: PluginScanConfig,
    redact: Optional[Callable[[object], object]],
) -> dict:
    """Materialise, scan and sanitise one package inside a throwaway 0700 directory."""
    scan_root = config.scan_root
    scan_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    product_root = Path(tempfile.mkdtemp(prefix="plugin-scan-", dir=str(scan_root)))
    os.chmod(product_root, 0o700)
    product_dir = product_root / PACKAGE_ROOT
    product_dir.mkdir(mode=0o700)
    try:
        extract_npm_tarball(package_bytes, product_dir, config)
        read_package_manifest(product_dir, name, version)
        stdout = await _run_tool_in_thread(product_dir, spec, config, redact)
        return sanitize_report(parse_report(stdout), product_root.name, redact)
    finally:
        shutil.rmtree(product_root, ignore_errors=True)


class PluginScanGate:
    """Independent plugin-scan concurrency gate plus queue and budget accounting."""

    def __init__(self, config: PluginScanConfig) -> None:
        """Create the dedicated semaphore; never shared with the skill scan paths."""
        self._config = config
        self._semaphore = asyncio.Semaphore(config.max_concurrency)
        self._active = 0
        self._peak = 0

    @property
    def config(self) -> PluginScanConfig:
        """Configuration backing this gate."""
        return self._config

    @property
    def active(self) -> int:
        """Number of plugin scans currently holding the semaphore."""
        return self._active

    @property
    def peak(self) -> int:
        """Highest observed plugin-scan concurrency, for assertions and metrics."""
        return self._peak

    async def run(
        self,
        package_bytes: bytes,
        name: str,
        version: str,
        spec: str,
        redact: Optional[Callable[[object], object]] = None,
    ) -> dict:
        """Acquire a slot within the queue budget and produce a sanitised report."""
        self._validate_request(package_bytes, name, version, spec)

        try:
            await asyncio.wait_for(
                self._semaphore.acquire(), timeout=self._config.queue_timeout_seconds
            )
        except asyncio.TimeoutError as exc:
            raise PluginScanError(
                ERROR_BUSY,
                "all plugin scan slots are busy; retry later",
            ) from exc

        self._active += 1
        self._peak = max(self._peak, self._active)
        try:
            report = await asyncio.wait_for(
                _scan_in_temp_directory(
                    package_bytes, name, version, spec, self._config, redact
                ),
                timeout=self._config.hard_timeout_seconds,
            )
            # 本次扫描调用的标识由扫描器侧生成（与技能扫描器返回 scan_id 对齐），
            # 后端只负责读取并落库，不在本地伪造。
            report["scanId"] = f"plugin-scan-{uuid.uuid4().hex}"
            return report
        except asyncio.TimeoutError as exc:
            raise PluginScanError(
                ERROR_SCAN_TIMEOUT,
                "plugin scan exceeded the scanner hard timeout",
            ) from exc
        finally:
            self._active -= 1
            self._semaphore.release()

    def _validate_request(
        self, package_bytes: bytes, name: str, version: str, spec: str
    ) -> None:
        """Reject malformed requests before a concurrency slot is consumed."""
        if not package_bytes:
            raise PluginScanError(ERROR_UNPACK_FAILED, "package payload is empty")
        if len(package_bytes) > self._config.max_compressed_bytes:
            raise PluginScanError(
                ERROR_TOO_LARGE, "uploaded package exceeds the compressed size limit"
            )
        for field_name, value in (("name", name), ("version", version), ("spec", spec)):
            if not value or not value.strip():
                raise PluginScanError(
                    ERROR_INVALID_PACKAGE, f"{field_name} is required"
                )
            if any(ord(character) < 0x20 for character in value):
                raise PluginScanError(
                    ERROR_INVALID_PACKAGE, f"{field_name} contains control characters"
                )
