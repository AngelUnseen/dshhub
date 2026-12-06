-- Additive foundation for the version-owned runtime. The old submission worker remains
-- active until the service and API cutover; a later migration removes legacy columns/table.
ALTER TABLE plugin_version
    ADD COLUMN source_payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN staged_tarball_key VARCHAR(512),
    ADD COLUMN scan_attempt INT NOT NULL DEFAULT 0,
    ADD COLUMN scan_lease_owner VARCHAR(64),
    ADD COLUMN scan_lease_until TIMESTAMPTZ,
    ADD COLUMN scan_next_attempt_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_plugin_version_source_payload CHECK (jsonb_typeof(source_payload) = 'object'),
    ADD CONSTRAINT ck_plugin_version_scan_attempt CHECK (scan_attempt >= 0);

CREATE INDEX idx_plugin_version_scan_dispatch ON plugin_version (scan_next_attempt_at, id)
    WHERE status IN ('DRAFT', 'SCAN_FAILED', 'SCANNING');

ALTER TABLE plugin_version DROP CONSTRAINT ck_plugin_version_status;
ALTER TABLE plugin_version ADD CONSTRAINT ck_plugin_version_status CHECK (status IN (
    'DRAFT', 'SCANNING', 'SCAN_FAILED', 'UPLOADED', 'PENDING_REVIEW',
    'PUBLISHING', 'PUBLISH_FAILED', 'PUBLISHED', 'REJECTED', 'YANKED'));

ALTER TABLE plugin_version DROP CONSTRAINT ck_plugin_version_publish_retry_coherence;
ALTER TABLE plugin_version ADD CONSTRAINT ck_plugin_version_publish_retry_coherence CHECK (
    (next_attempt_at IS NULL OR status = 'PUBLISHING'));

-- New reports can belong directly to a version. Legacy reports keep their submission FK.
ALTER TABLE plugin_scan_report ALTER COLUMN plugin_submission_id DROP NOT NULL;
ALTER TABLE plugin_scan_report ADD CONSTRAINT ck_plugin_scan_report_owner CHECK (
    plugin_submission_id IS NOT NULL OR plugin_version_id IS NOT NULL);
ALTER TABLE plugin_scan_report ADD CONSTRAINT fk_plugin_scan_report_version
    FOREIGN KEY (plugin_version_id) REFERENCES plugin_version(id);
CREATE UNIQUE INDEX uq_plugin_scan_report_version_attempt
    ON plugin_scan_report (plugin_version_id, attempt_no)
    WHERE plugin_version_id IS NOT NULL AND plugin_submission_id IS NULL;

-- Approval and task registration must commit together. Claiming uses this durable queue.
CREATE TABLE plugin_publication_task (
    id BIGSERIAL PRIMARY KEY,
    plugin_version_id BIGINT NOT NULL UNIQUE REFERENCES plugin_version(id) ON DELETE CASCADE,
    status VARCHAR(16) NOT NULL DEFAULT 'READY',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_owner VARCHAR(64),
    lease_until TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_publication_task_status CHECK (status IN ('READY', 'CLAIMED', 'DONE', 'FAILED')),
    CONSTRAINT ck_plugin_publication_task_attempt CHECK (attempt_count >= 0)
);
CREATE INDEX idx_plugin_publication_task_dispatch
    ON plugin_publication_task (next_attempt_at, id)
    WHERE status IN ('READY', 'CLAIMED');
