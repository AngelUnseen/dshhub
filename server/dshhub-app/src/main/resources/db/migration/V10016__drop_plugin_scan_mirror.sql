-- Retires the plugin-side scan mirror.
--
-- After V10015 the audit row is the only conclusion: plugin_scan_report and
-- plugin_scan_waiver duplicated it, and the scan_* columns on plugin_version were a derived
-- cache of it. Readers now go through security_audit, so the mirror is dropped together with
-- its constraints and indexes.
--
-- The artifact-integrity assertion ("scanned the published tarball") moves from index assembly
-- to scan consumption: the staged tarball is compared against plugin_version.sha512 before it
-- is handed to the scanner.
--
-- Order matters: every foreign key that points at plugin_scan_report is dropped first
-- (review_task.plugin_visibility_scan_report_id and plugin_version.scan_report_id), because a
-- referencing column blocks dropping the target table.

ALTER TABLE review_task DROP COLUMN IF EXISTS plugin_visibility_scan_report_id;

ALTER TABLE plugin_version
    DROP CONSTRAINT IF EXISTS fk_plugin_version_scan_report,
    DROP CONSTRAINT IF EXISTS ck_plugin_version_verdict,
    DROP CONSTRAINT IF EXISTS ck_plugin_version_waived;

DROP INDEX IF EXISTS idx_plugin_version_report;
DROP INDEX IF EXISTS idx_plugin_version_scan_dispatch;

ALTER TABLE plugin_version
    DROP COLUMN IF EXISTS scan_verdict,
    DROP COLUMN IF EXISTS scan_report_id,
    DROP COLUMN IF EXISTS scan_waived,
    DROP COLUMN IF EXISTS scan_attempt,
    DROP COLUMN IF EXISTS scan_lease_owner,
    DROP COLUMN IF EXISTS scan_lease_until,
    DROP COLUMN IF EXISTS scan_next_attempt_at;

DROP TABLE IF EXISTS plugin_scan_waiver;
DROP TABLE IF EXISTS plugin_scan_report;
