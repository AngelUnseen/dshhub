## Purpose

Define one security-scan runtime shared by skill versions and plugin versions: one audit table, one delivery queue, one consumer, one set of names. Scan findings inform reviewers but do not gate review or publication.

## ADDED Requirements

### Requirement: Single scan subject contract
The system SHALL address scan subjects through one contract: a version identifier plus a subject type (`SKILL_VERSION` or `PLUGIN_VERSION`). Scan tasks, audit records and outbox rows MUST carry the subject type and MUST NOT use skill-specific field names.

#### Scenario: Identical contract for both subjects
- **WHEN** a scan is triggered for a skill version and for a plugin version
- **THEN** both produce one `security_audit` row and one `scan_task_outbox` row with the same fields, differing only in `subject_type`.

### Requirement: Scan gate does not block review
Scanning SHALL NOT gate human review. A version whose latest scan failed (`SCAN_FAILED`) or whose verdict is `BLOCKED` MUST remain approvable; only a version currently `SCANNING` MUST be rejected at approval.

#### Scenario: Approval after scan failure
- **WHEN** a reviewer approves a version whose status is `SCAN_FAILED`
- **THEN** the approval succeeds and the version moves to its approved state.

#### Scenario: Approval of a blocked verdict
- **WHEN** a reviewer approves a version whose latest audit verdict is `BLOCKED`
- **THEN** the approval succeeds and no waiver or red-line acknowledgement is required.

#### Scenario: Approval during scanning
- **WHEN** a reviewer approves a version whose status is `SCANNING`
- **THEN** the request is rejected with the scan-in-progress error and no state changes.

### Requirement: Review task created at acceptance
The system SHALL create the review task in the acceptance transaction for every version that is not auto-published and not `PRIVATE`, before the scan is triggered.

#### Scenario: Task exists before scan completes
- **WHEN** a public plugin version is accepted
- **THEN** a pending review task exists while the version is still `SCANNING`.

### Requirement: Audit verdict mapping
Plugin scans SHALL be recorded with the shared verdict vocabulary. Clear maps to `SAFE`, review to `SUSPICIOUS`, red to `BLOCKED`. A failed attempt MUST keep the fail-closed default (`SUSPICIOUS`, `is_safe = false`, empty findings) and record a failure reason.

#### Scenario: Red line recorded as blocked
- **WHEN** the scanner returns red-line codes
- **THEN** the audit row has verdict `BLOCKED`, `is_safe = false`, and the codes are present in findings.

#### Scenario: Scanner unavailable
- **WHEN** a scan attempt ends without a result
- **THEN** the audit row keeps verdict `SUSPICIOUS` with a non-null failure reason and no scanned timestamp.

### Requirement: Review queue exposes both subjects
The review queue SHALL resolve the current scan verdict for skill versions and plugin versions alike, using the same filter vocabulary.

#### Scenario: Plugin row carries verdict
- **WHEN** a reviewer lists pending plugin versions
- **THEN** each row shows the latest audit verdict for that version, or an empty value when no audit exists.

### Requirement: Team auto publication parity
Team auto publication SHALL apply to plugin versions with the same eligibility capture and SAFE-only completion path used for skill versions.

#### Scenario: Safe scan triggers automatic publication
- **WHEN** an eligible team plugin version completes a scan with verdict `SAFE`
- **THEN** the review task is approved automatically and the version either enters the internal publication queue or becomes `PUBLISHED` depending on its source.
