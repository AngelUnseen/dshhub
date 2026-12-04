-- 版本状态词汇与技能侧 SkillVersionStatus 对齐：
--   LISTED          -> PUBLISHED
--   REVIEW_PENDING  -> PENDING_REVIEW
--
-- 动机不是"看起来一致"：两个枚举会在同一个 service 里同时出现（PluginSubmitStateService、
-- PluginMyPluginAppService 都同时比较 "提交单状态" 与 "版本状态"），而技能侧拼 PENDING_REVIEW、
-- 插件侧拼 REVIEW_PENDING，词序相反且 grep 无法区分。PUBLISHED 同理：技能侧 PUBLISHED，
-- 插件侧 LISTED，同一个语义两个词。
--
-- 只改取值，不加不删状态：SCAN_PASSED / APPROVED / PUBLISHING 是插件独有的真实链路（扫描在提交
-- worker 内完成、上传型来源要代发到内部源），技能侧没有；技能侧的 DRAFT / SCANNING / SCAN_FAILED /
-- UPLOADED 在插件侧也没有——版本行是扫描通过后才创建的，扫描进度记在 plugin_submission 上。
-- 这些差异是链路差异，不是命名差异，不要为了对齐补上（会造出不可达的死状态）。
--
-- 顺序敏感：旧 CHECK 与部分索引的谓词里写着旧取值，必须先摘掉，再改数据，最后按新取值重建。

-- 1. 摘掉依赖旧取值的 CHECK 约束
ALTER TABLE plugin_version    DROP CONSTRAINT ck_plugin_version_status;
ALTER TABLE plugin_submission DROP CONSTRAINT ck_plugin_submission_status;

-- 2. 摘掉谓词里写着旧取值的部分索引（含唯一索引）
DROP INDEX idx_plugin_version_listed;
DROP INDEX uq_plugin_submission_active;
DROP INDEX idx_plugin_submission_review;

-- 3. 存量归并（幂等：重复执行时 WHERE 不命中）
UPDATE plugin_version    SET status = 'PUBLISHED'      WHERE status = 'LISTED';
UPDATE plugin_version    SET status = 'PENDING_REVIEW' WHERE status = 'REVIEW_PENDING';
UPDATE plugin_submission SET status = 'PUBLISHED'      WHERE status = 'LISTED';
UPDATE plugin_submission SET status = 'PENDING_REVIEW' WHERE status = 'REVIEW_PENDING';

-- 4. 按新取值重建 CHECK 约束（值集合不变，只换名）
ALTER TABLE plugin_version ADD CONSTRAINT ck_plugin_version_status CHECK (status IN (
    'SCAN_PASSED', 'PENDING_REVIEW', 'APPROVED', 'PUBLISHING', 'PUBLISHED', 'REJECTED', 'YANKED'));

ALTER TABLE plugin_submission ADD CONSTRAINT ck_plugin_submission_status CHECK (status IN (
    'RECEIVED', 'MATERIALIZING', 'SCANNING', 'SCAN_RED',
    'PENDING_REVIEW', 'PUBLISHING', 'PUBLISHED', 'SCAN_FAILED',
    'REVIEW_REJECTED', 'PUBLISH_FAILED', 'VALIDATION_FAILED', 'CANCELED'));

-- 5. 按新取值重建部分索引
CREATE INDEX idx_plugin_version_published ON plugin_version (plugin_id, publish_timestamp DESC)
    WHERE status = 'PUBLISHED';

-- 同一 name@version 同时只允许一条在途提交；PENDING_REVIEW / PUBLISHING 属于在途，语义同前。
CREATE UNIQUE INDEX uq_plugin_submission_active ON plugin_submission (package_name, version)
    WHERE status IN ('RECEIVED', 'MATERIALIZING', 'SCANNING', 'PENDING_REVIEW', 'PUBLISHING');

CREATE INDEX idx_plugin_submission_review ON plugin_submission (status, updated_at DESC)
    WHERE status IN ('PENDING_REVIEW', 'SCAN_RED');

-- 6. 容器侧的「已发布」索引跟着换词：谓词没变（latest_version_id 非空），只改名字
ALTER INDEX idx_plugin_listed RENAME TO idx_plugin_published;

-- 7. 注释同步（否则运维看到的是已经不存在的取值名）
COMMENT ON COLUMN plugin_version.status IS
    'SCAN_PASSED=扫描通过（待审或免审待代发）；PENDING_REVIEW=等待审核（制品只在暂存区）；APPROVED=审核通过待代发（免审空间不出现）；PUBLISHING=代发中可重试；PUBLISHED=已发布（可安装）；REJECTED=审核拒绝终态（制品从未推送）；YANKED=人工撤下';
COMMENT ON COLUMN plugin_submission.status IS
    '提交作业状态：RECEIVED/MATERIALIZING/SCANNING/SCAN_RED 为扫描前段（此时版本行尚未创建）；PENDING_REVIEW=等待审核；PUBLISHING=代发中；PUBLISHED=已发布；SCAN_FAILED/REVIEW_REJECTED/PUBLISH_FAILED/VALIDATION_FAILED/CANCELED 为终态';
