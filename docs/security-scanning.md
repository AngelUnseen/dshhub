# Skill Scanner Backend Runtime Guide

> **Document status:** This is a historical backend implementation note, updated with the
> current Scanner 2.1.0 runtime and rollout constraints. It does not expand the supported
> analyzer or deployment contract.

## Overview

DSHHub now supports a backend-only security scanning chain around `skill-scanner`.
The Scanner image pins `cisco-ai-skill-scanner==2.1.0` and uses a glibc-based Linux runtime.
Published images support `linux/amd64` and `linux/arm64`.
The publish flow changes are:

1. publish request enters `SkillPublishService`
2. if scanner is enabled, the version moves to `SCANNING`
3. the backend enqueues a `ScanTask`
4. `ScanTaskConsumer` calls `skill-scanner`
5. the scan result is stored in `security_audit`
6. the version moves to `PENDING_REVIEW`, or to `SCAN_FAILED` after final retry exhaustion
7. review still happens through the existing review workflow

Frontend is intentionally out of scope here. The frontend should fetch audit details through the dedicated backend API instead of expecting scanner data inside existing review detail payloads.

### Plugin versions share this runtime

Plugin versions are scanned by the same machinery, with two differences and no third:

- the artifact is the tarball frozen at acceptance (no bundle build step), and the staged file is
  compared against `plugin_version.sha512` before it is handed to the scanner;
- the scanner speaks the Trust Scan protocol through `PluginScannerAdapter`, which projects its
  report to the same `SecurityVerdict` domain (`red line → BLOCKED`, capabilities → `SUSPICIOUS`,
  otherwise `SAFE`).

Everything else is identical: acceptance writes a `security_audit` row per round
(`subject_type = 'PLUGIN_VERSION'`) and a `scan_task_outbox` row in the same transaction, the
shared `ScanTaskConsumer` performs the scan, and the verdict lives only in `security_audit`.
`plugin_scan_report` / `plugin_scan_waiver` and the `scan_*` columns on `plugin_version` never
made it into the schema — the plugin market's single migration (`V10001__plugin_market.sql`)
creates none of them; readers go through the audit table.

The verdict is advisory for plugins too: a red-line result is recorded and visible through the
audit API, but it does not block review, publication or indexing — the same behaviour the skill
chain has. Approving a version in `SCANNING` is still rejected
(`review.approve.scan_in_progress`), and `SCAN_FAILED` remains reviewable.

## Runtime Modes

Two runtime modes are supported:

- `local`
  Use `POST /scan` and pass a filesystem path. DSHHub and `skill-scanner` must mount the same
  directory at the same path. The Scanner must also allow that root; for the standard path, set
  `SKILL_SCANNER_ALLOWED_ROOTS=/tmp/dshhub-scans`.
- `upload`
  Use `POST /scan-upload` and upload the package archive. This is the mode used by the official
  Compose and Kubernetes deployments.

Recommended usage:

- local development with shared filesystem: `local`
- official Compose, Kubernetes, or any split-service deployment: `upload`

## Backend Configuration

Application properties:

```yaml
dshhub:
  security:
    scanner:
      enabled: false
      base-url: http://localhost:8000
      health-path: /health
      skill-scan-path: /scan-upload
      mode: local
      connect-timeout-ms: 5000
      read-timeout-ms: 900000
      retry-max-attempts: 3
    stream:
      key: dshhub:scan:requests
      group: dshhub-scanners
      reclaim-min-idle: PT16M
      max-unavailable-age: PT1H
```

Important environment variables:

- `DSHHUB_SECURITY_SCANNER_ENABLED`
- `DSHHUB_SECURITY_SCANNER_URL`
- `DSHHUB_SECURITY_SCANNER_MODE`
- `DSHHUB_SECURITY_SCANNER_READ_TIMEOUT`
- `DSHHUB_SCAN_STREAM_KEY`
- `DSHHUB_SCAN_STREAM_GROUP`
- `DSHHUB_SCAN_STREAM_RECLAIM_MIN_IDLE`
- `DSHHUB_SECURITY_STREAM_MAX_UNAVAILABLE_AGE`

Scanner-side optional environment variables:

- `SKILL_SCANNER_LLM_API_KEY`
- `SKILL_SCANNER_LLM_BASE_URL`
- `SKILL_SCANNER_LLM_MODEL`
- `DSHHUB_SCANNER_MAX_CONCURRENT_SCANS` (default `1`)
- `DSHHUB_SCANNER_HARD_TIMEOUT_SECONDS` (default `930`)
- `DSHHUB_SCANNER_MAX_UPLOAD_SIZE_BYTES` (default `110100480`, or 105 MiB)

For `DSHHUB_SCANNER_MAX_UPLOAD_SIZE_BYTES`, prefer an integer byte value such as
`110100480` (105 MiB). The scanner also accepts scientific notation when the value
is an exact finite integer, for example `1.1010048e+08`; this accommodates Helm
serialization. Fractional values, non-finite values and invalid text are rejected
at scanner startup rather than silently rounded. Zero and negative integer values
are clamped to `1` byte, not interpreted as unlimited. Positive scientific-notation
values must also fit the platform's supported integer range. This scanner-side limit does
not override separate proxy or server upload limits.

If the LLM variables are absent, the scanner should still run with non-LLM analyzers.
The default timeout ordering is server read timeout (900 seconds), scanner hard timeout
(930 seconds), then pending-message reclaim (960 seconds). A hard timeout exits the scanner process
with status `124`; Compose or Kubernetes restarts it and the Redis pending task is retried.

## Kubernetes Notes

Current repository manifests assume **separate** `dshhub-server` and `dshhub-scanner` deployments.
Because these deployments do not share a writable package directory, Kubernetes should use:

```text
DSHHUB_SECURITY_SCANNER_MODE=upload
DSHHUB_SECURITY_SCANNER_URL=http://dshhub-scanner:8000
```

Relevant manifests:

- `deploy/k8s/scanner-deployment.yaml`
- `deploy/k8s/services.yaml`
- `deploy/k8s/backend-deployment.yaml`
- `deploy/k8s/configmap.yaml`

The scanner service is internal-only by default and is consumed by the backend through cluster DNS.

## Rolling Upgrade to Scanner 2.1.0

The Server and Scanner HTTP contracts must be upgraded in this order:

1. deploy the compatibility Server release while the old Scanner is still running
2. drain and remove every old Server instance, including in-flight scan requests
3. upgrade the Scanner to 2.1.0
4. verify `/health` and an upload-mode scan before restoring normal traffic

Do not run an old Server against Scanner 2.1.0. During a mixed-version rollout in either scan mode,
keep AI Defense disabled (`DSHHUB_SCANNER_USE_AI_DEFENSE=false`, the default). If AI Defense must
remain enabled before the old Scanner is retired, configure its credential directly in the old
Scanner environment using the variable supported by that Scanner version. Never place an AI Defense
key in URL query parameters or request bodies.

## Verification

Verify the scanner service itself:

```bash
sh scripts/verify-scanner.sh http://localhost:8000
sh scripts/verify-scanner.sh http://localhost:8000 /path/to/skill.zip
```

Recommended backend checks after enabling the feature:

1. publish a test package
2. confirm the version status becomes `SCANNING`
3. confirm a `security_audit` row is created
4. confirm the version eventually moves to `PENDING_REVIEW` or `SCAN_FAILED`
5. call `GET /api/v1/skills/{skillId}/versions/{versionId}/security-audit`

## Audit Query API

Backend audit data is available from:

```text
GET /api/v1/skills/{skillId}/versions/{versionId}/security-audit
POST /api/v1/skills/{skillId}/versions/{versionId}/security-audit/retry

GET /api/v1/plugins/{namespace}/{slug}/versions/{version}/security-audit
POST /api/v1/plugins/{namespace}/{slug}/versions/{version}/security-audit/retry
```

The plugin surface returns the same payload shape and the same deny rule: a caller who cannot read
the version gets `404`, never a distinguishable `403`. `retry` accepts only `SCAN_FAILED` (an active
`SCANNING` round is answered idempotently) and reuses the stored artifact.

Response fields include:

- `scanId`
- `scannerType`
- `verdict`
- `isSafe`
- `maxSeverity`
- `findingsCount`
- `findings`
- `scanDurationSeconds`
- `scannedAt`
- `createdAt`

`isSafe: true` means the scan found no high-risk issue. It does not mean that the scan produced no
findings: lower-severity findings may still be present and `findingsCount` may be non-zero. The UI
therefore renders this state as **No high-risk findings**, not as an unconditional safety guarantee.

## Failure Semantics

Two families are kept apart, because only one of them can be repaired by waiting:

- **deterministic rejection** — the report carries errors the tool raised about the artifact itself
  (`report.errors` non-empty), or the scanner answered 400/413/422. The scanned bytes are frozen, so a
  rescan cannot change the verdict: the task fails on the spot, the version moves to `SCAN_FAILED`, and
  the sanitised reason (`Plugin scan failed: ...`, container paths replaced with `<package>`) is
  retained in the security audit. These attempts are not retried and do not consume the recovery window.
- **scanner unavailability** — connection failures, HTTP 429/5xx, and reports whose *structure* is
  unreadable (unsupported schema, missing `errors` field, empty `plugins`, missing hard fields without
  any tool error). These stay pending for automatic recovery.

The remaining rules:

- scan task retries are handled by `AbstractStreamConsumer`
- scanner connection failures, HTTP 429, and HTTP 5xx remain pending for automatic recovery
- unavailable tasks older than `max-unavailable-age` are marked `SCAN_FAILED`, acknowledged, and removed from the Redis Stream
- the timeout is evaluated during pending reclaim; terminal handling can occur roughly one `reclaim-min-idle` plus one `reclaim-interval` after the configured age
- terminal failures retain a failure reason in the security audit response for operators and authorized users
- other final failures mark the version as `SCAN_FAILED` after retry exhaustion
- even after scan failure, a review task is still created so the package does not get stuck forever

This keeps the existing human review path intact while making scanner failures visible.
