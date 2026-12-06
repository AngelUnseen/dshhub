-- Runtime cutover for the plugin market: plugin_version is the only lifecycle record.
-- Legacy plugin_submission rows are intentionally not preserved (no backward compatibility),
-- so this migration detaches and deletes every report that has no version owner instead of
-- migrating it. Order matters: pointers break first, then FKs, then the table disappears.

-- 1. Waivers are keyed by package@version + fingerprint; the submission reference is gone.
--    Dropping the column also removes its FK and its index.
ALTER TABLE plugin_scan_waiver DROP COLUMN IF EXISTS first_submission_id;

-- 2. Legacy reports are submission-owned only. Every pointer must be broken before the rows
--    can go: plugin_version.scan_report_id, plugin_submission.scan_report_id and
--    review_task.plugin_visibility_scan_report_id all reference plugin_scan_report.
UPDATE plugin_version v
SET scan_report_id = NULL
WHERE v.scan_report_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM plugin_scan_report r
      WHERE r.id = v.scan_report_id AND r.plugin_version_id IS NULL
  );

UPDATE plugin_submission s
SET scan_report_id = NULL
WHERE s.scan_report_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM plugin_scan_report r
      WHERE r.id = s.scan_report_id AND r.plugin_version_id IS NULL
  );

UPDATE review_task t
SET plugin_visibility_scan_report_id = NULL
WHERE t.plugin_visibility_scan_report_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM plugin_scan_report r
      WHERE r.id = t.plugin_visibility_scan_report_id AND r.plugin_version_id IS NULL
  );

-- 3. Constraints that mention the submission owner must go before the column does.
ALTER TABLE plugin_scan_report
    DROP CONSTRAINT IF EXISTS ck_plugin_scan_report_owner,
    DROP CONSTRAINT IF EXISTS fk_plugin_scan_report_submission,
    DROP CONSTRAINT IF EXISTS fk_plugin_scan_report_version,
    DROP CONSTRAINT IF EXISTS uq_plugin_scan_report_attempt;

DROP INDEX IF EXISTS uq_plugin_scan_report_version_attempt;
DROP INDEX IF EXISTS idx_plugin_scan_report_submission;
DROP INDEX IF EXISTS idx_plugin_scan_report_version;

DELETE FROM plugin_scan_report WHERE plugin_version_id IS NULL;

-- 4. Reports are version-owned from here on: no nullable owner, no second owner.
ALTER TABLE plugin_scan_report DROP COLUMN plugin_submission_id;
ALTER TABLE plugin_scan_report ALTER COLUMN plugin_version_id SET NOT NULL;

ALTER TABLE plugin_scan_report
    ADD CONSTRAINT fk_plugin_scan_report_version
        FOREIGN KEY (plugin_version_id) REFERENCES plugin_version(id) ON DELETE CASCADE,
    ADD CONSTRAINT uq_plugin_scan_report_version_attempt UNIQUE (plugin_version_id, attempt_no);

CREATE INDEX idx_plugin_scan_report_version ON plugin_scan_report (plugin_version_id, created_at DESC);

-- 5. The transitional submission runtime is removed entirely.
DROP TABLE plugin_submission;

-- 6. Version defaults, indexes and comments follow the version-owned state machine.
ALTER TABLE plugin_version ALTER COLUMN status SET DEFAULT 'DRAFT';

DROP INDEX IF EXISTS idx_plugin_version_publish_queue;

COMMENT ON TABLE plugin_scan_report IS '一次扫描一行，不覆盖历史。归属以版本为单位（plugin_version_id NOT NULL）：红线、失败与成功都有版本行可挂';
COMMENT ON COLUMN plugin_scan_report.attempt_no IS '该版本内第几次扫描尝试（从 1 起）；与 plugin_version_id 组成唯一键，重扫不覆盖旧行';
COMMENT ON COLUMN plugin_scan_report.plugin_version_id IS '扫描归属的版本；红线与失败同样挂在版本上，版本停在 UPLOADED 等待放行或删除';
COMMENT ON COLUMN plugin_version.status IS 'DRAFT=已受理待扫描；SCANNING=扫描中；SCAN_FAILED=扫描执行失败可重试；UPLOADED=扫描完成但不可分发（红线未放行、免审待代发、撤回审核）；PENDING_REVIEW=等待人工审核；PUBLISHING=内部代发中；PUBLISH_FAILED=代发停机待手动重试；PUBLISHED=已上架（可安装）；REJECTED=审核拒绝终态；YANKED=人工撤下';
COMMENT ON COLUMN plugin_version.publish_attempt IS '内部代发尝试次数；PUBLISHING 自环重试的上限依据，耗尽后停在 PUBLISH_FAILED 等人工重试，不重走扫描与审核';
COMMENT ON COLUMN plugin_version.next_attempt_at IS '下一次内部代发尝试时间；仅 PUBLISHING 允许有值，NULL 表示不在队列中';
