-- 版本说明：与 skill_version.changelog 同型（TEXT、可空、无默认值）。
--
-- 写入口径照技能侧：正常发布链路不采集它——SkillPublishService 建完版本行不给 changelog 赋值，
-- 发布 multipart 里的 changelog 字段自始未被消费。真正有值的只有「原样再发布」：
-- 技能侧 PromotionService 复制源版本，插件侧对应的是重新发布。因此这一列当前只对
-- 重新发布的版本可能有值，其余一律为 NULL，读取方必须按可空处理。

ALTER TABLE plugin_version ADD COLUMN changelog TEXT;

COMMENT ON COLUMN plugin_version.changelog IS
    '版本说明；与 skill_version.changelog 同型（TEXT、可空、无默认值）；发布链路不采集，仅重新发布继承源版本';
