## Purpose

统一插件与技能的可见范围管理体验，在保持插件独立版本、扫描和发布协议的前提下，让所有者及空间治理者通过详情页调整范围，并通过审批保护扩大访问范围的操作。

## ADDED Requirements

### Requirement: Detail-only visibility management
The system SHALL expose visibility changes only from plugin details. Management eligibility SHALL use the current owner, namespace OWNER/ADMIN, or SUPER_ADMIN. The plugin and namespace MUST be active, the plugin MUST not be hidden, and a published version MUST exist.

#### Scenario: Ownership transfer
- **WHEN** ownership changes from the creator to another user
- **THEN** the new owner gains management eligibility and the creator retains no owner privileges unless independently authorized.

#### Scenario: List navigation
- **WHEN** a user opens their plugin list or a namespace plugin list
- **THEN** the list displays visibility and detail navigation without visibility edit controls, index diagnostics, or scan drift filters.

### Requirement: Reviewed visibility expansion
The system SHALL apply narrower visibility immediately and require approval for wider visibility. An application MUST bind the original visibility, target visibility, published version, and successful scan report. It MUST NOT create or republish a content version.

#### Scenario: Narrow visibility
- **WHEN** an authorized user narrows an eligible plugin's visibility
- **THEN** the system updates visibility, records an audit, and invalidates its index projection without emitting a new-version publication notification.

#### Scenario: Expand visibility
- **WHEN** an authorized user requests wider visibility
- **THEN** current visibility remains unchanged until an authorized reviewer approves the application using a valid bound scan report.

#### Scenario: Conflicting work
- **WHEN** a visibility application conflicts with content submission, scanning, or publication
- **THEN** the system rejects the conflicting operation under the plugin lock and does not leave partial changes.

#### Scenario: Stale approval
- **WHEN** the published version, original visibility, eligibility, or effective scan report changes before approval
- **THEN** approval is rejected and visibility remains unchanged.

#### Scenario: Rejected or withdrawn request
- **WHEN** an expansion is rejected or withdrawn
- **THEN** its application is closed with audit information and current visibility is preserved.

### Requirement: Minimal plugin summaries
Plugin summaries SHALL omit the management object. Lifecycle state SHALL remain available through existing top-level fields. Removing list diagnostics MUST NOT remove background index maintenance, scan drift detection, or audit records.

#### Scenario: Summary response
- **WHEN** any market, personal, or namespace plugin list is requested
- **THEN** each summary contains no management object and valid rows are not discarded because that object is absent.

### Requirement: Version-bound scan verdicts
The system SHALL derive the published plugin's verdict from the latest successful scan report for its current published version, rather than a verdict column on the plugin. Missing or failed reports MUST NOT be interpreted as clear. Plugin verdict and waiver semantics MUST remain independent from Skill verdicts.

#### Scenario: Unpublished version scan
- **WHEN** another version completes scanning before publication
- **THEN** the current published version's verdict remains based on its own reports.

#### Scenario: Publication rollback
- **WHEN** withdrawing a version moves the published pointer to an earlier version
- **THEN** subsequent verdict queries use the earlier version's effective report.

#### Scenario: Report disclosure
- **WHEN** a public scan summary is requested
- **THEN** its existing scanStatus-only contract remains unchanged; report verdicts require the authorized report interface.

#### Scenario: Missing successful report
- **WHEN** an expansion is requested for a published plugin without a successful scan report
- **THEN** the system rejects the request and preserves current visibility; this change does not introduce artifact recovery or asynchronous repair scans.
