-- One scan runtime for skill versions and plugin versions.
--
-- security_audit becomes the only conclusion table: a row belongs to (version_id, subject_type).
-- Version identifiers are only unique inside their own table, so every lookup that does not
-- already carry a scanner type must also carry the subject type.
--
-- Historical migrations (V35/V38/V44/V45/V48) are left untouched: Flyway checksums are frozen.

ALTER TABLE security_audit RENAME COLUMN skill_version_id TO version_id;

ALTER TABLE security_audit
    ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION',
    ADD COLUMN fingerprint VARCHAR(128);

ALTER TABLE security_audit
    ADD CONSTRAINT ck_security_audit_subject_type
        CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'));

CREATE INDEX idx_security_audit_subject_latest
    ON security_audit (subject_type, version_id, scanner_type, created_at DESC)
    WHERE deleted_at IS NULL;

COMMENT ON COLUMN security_audit.subject_type IS
    'Which version table version_id points at: SKILL_VERSION or PLUGIN_VERSION.';
COMMENT ON COLUMN security_audit.fingerprint IS
    'Scanner-produced report fingerprint, used to bind a red-line verdict to its evidence.';

ALTER TABLE scan_task_outbox RENAME COLUMN skill_path TO package_path;

ALTER TABLE scan_task_outbox
    ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION';

ALTER TABLE scan_task_outbox
    ADD CONSTRAINT ck_scan_task_outbox_subject_type
        CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'));

COMMENT ON COLUMN scan_task_outbox.package_path IS
    'Filesystem path handed to the scanner in local mode; null in upload mode.';
COMMENT ON COLUMN scan_task_outbox.subject_type IS
    'Which version table version_id points at: SKILL_VERSION or PLUGIN_VERSION.';
