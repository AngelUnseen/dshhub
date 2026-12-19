-- 服务端构建插件包：新增两个版本状态、失败原因列，以及构建耐久队列。
-- 与 V10002 同样采取幂等 ALTER 而不是改 V10001：已执行过 V10001 的库要能原地升级，
-- 改已应用的迁移会让 Flyway 校验和不匹配、应用起不来。

-- 1) 版本状态：BUILDING（构建中）/ BUILD_FAILED（构建失败可重试）。
--    两个状态都是"未对外存在"，判定与索引无关，因此只放宽取值约束、不动其它检查。
ALTER TABLE plugin_version DROP CONSTRAINT IF EXISTS ck_plugin_version_status;
ALTER TABLE plugin_version ADD CONSTRAINT ck_plugin_version_status CHECK (status IN (
    'DRAFT', 'BUILDING', 'BUILD_FAILED', 'SCANNING', 'SCAN_FAILED', 'UPLOADED', 'PENDING_REVIEW',
    'PUBLISHING', 'PUBLISH_FAILED', 'PUBLISHED', 'REJECTED', 'YANKED'));
COMMENT ON COLUMN plugin_version.status IS
    'DRAFT=已受理待扫描；BUILDING=服务端构建中；BUILD_FAILED=构建失败可重试/可重传；SCANNING=扫描中；SCAN_FAILED=扫描执行失败可重试；UPLOADED=扫描完成但不可分发（红线未放行、免审待代发、撤回审核）；PENDING_REVIEW=等待人工审核；PUBLISHING=内部代发中；PUBLISH_FAILED=代发停机待手动重试；PUBLISHED=已上架（可安装）；REJECTED=审核拒绝终态；YANKED=人工撤下';

-- 2) 构建失败原因：只存脱敏后的作者可读短句（无容器路径、无 token），
--    与 plugin_publication_task.last_error_code 同角色——版本行表达生命周期位置，原因给人和运维看。
ALTER TABLE plugin_version ADD COLUMN IF NOT EXISTS build_error VARCHAR(1000);
COMMENT ON COLUMN plugin_version.build_error IS
    '最后一次构建失败的脱敏原因；构建成功或重试开始时清空';

-- 3) 构建耐久队列：与 plugin_publication_task 同形（认领 + 租约 + 退避），
--    不用 Redis Stream——构建是分钟级外部调用，Stream 的 pending 重投会在长任务期间反复 reclaim。
CREATE TABLE IF NOT EXISTS plugin_build_task (
    id                      BIGSERIAL    PRIMARY KEY,
    plugin_version_id       BIGINT       NOT NULL UNIQUE REFERENCES plugin_version(id) ON DELETE CASCADE,
    status                  VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempt_count           INT          NOT NULL DEFAULT 0,
    lease_owner             VARCHAR(128),
    lease_until             TIMESTAMPTZ,
    next_attempt_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error              VARCHAR(1000),
    auto_publication_grant  UUID,
    may_submit              BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    entity_version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_plugin_build_task_status CHECK (status IN ('PENDING', 'CLAIMED', 'DONE', 'FAILED')),
    CONSTRAINT ck_plugin_build_task_attempt CHECK (attempt_count >= 0)
);

COMMENT ON TABLE plugin_build_task IS
    '服务端构建耐久队列；一行一版本，认领即写 lease_until，attempt_count 是唯一的重试事实';
COMMENT ON COLUMN plugin_build_task.auto_publication_grant IS
    '提交时快照的自动发布资格；构建成功后开审核用，避免几分钟后再查一次组织策略得到不同结论';
COMMENT ON COLUMN plugin_build_task.may_submit IS
    '提交时快照的提审权限；构建成功后据此决定是待审还是私有可分发';
COMMENT ON COLUMN plugin_build_task.last_error IS
    '最后一次构建失败的脱敏原因；与 plugin_version.build_error 同源，重试成功时两处一起清空';

CREATE INDEX IF NOT EXISTS ix_plugin_build_task_dispatch
    ON plugin_build_task (status, next_attempt_at);
