-- 插件硬删除的对象存储清理补偿表，与 skill_storage_delete_compensation（V33）同构。
--
-- 语义：业务事务提交后删除对象存储；删除失败必须留痕，否则对象永久成为孤儿。
-- 技能侧以本表 + 定时任务重试兜底，插件侧此前只有 error 日志与失败指标，无法重试。
--
-- plugin_id 与 skill_id 同口径：不加外键、可空。
-- 记录发生在事务提交之后，此时 plugin 行已被物理删除，加外键会导致补偿记录本身写不进去。

CREATE TABLE plugin_storage_delete_compensation (
    id BIGSERIAL PRIMARY KEY,
    plugin_id BIGINT,
    namespace VARCHAR(128) NOT NULL,
    slug VARCHAR(128) NOT NULL,
    storage_keys_json TEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    last_attempt_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE plugin_storage_delete_compensation IS
    '插件硬删除后对象存储清理失败的重试补偿队列；与 skill_storage_delete_compensation 同构';

CREATE INDEX idx_plugin_storage_delete_comp_status_created
    ON plugin_storage_delete_compensation (status, created_at);
