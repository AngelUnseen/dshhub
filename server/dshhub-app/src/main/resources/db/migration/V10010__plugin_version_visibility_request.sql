-- 与 skill_version.requested_visibility 同名同义：版本在提审时请求的目标可见范围。
-- 审核通过时由 PluginReviewDecisionService 写回 plugin.visibility；受理时写入当次提交的可见范围，
-- 使「版本请求范围」与「容器当前范围」两个事实可以分别追溯（技能侧同构）。
-- 长度取 20 与 skill_version.requested_visibility（V32）逐字一致，不因当前最长值 NAMESPACE_ONLY(14) 收窄。
ALTER TABLE plugin_version
    ADD COLUMN requested_visibility VARCHAR(20);

COMMENT ON COLUMN plugin_version.requested_visibility IS
    '提审时请求的目标可见范围；null 表示该版本未指定请求范围（历史行继承 plugin.visibility）';

-- 与技能侧 SkillPublishService 的 autoPublish 同义：受理时判定提交人持有 SUPER_ADMIN，
-- 扫描完成后免审直发。刻意持久化而不是每轮重算：扫描与受理不在同一请求里，
-- 事后补角色查询会把「提交时身份」换成「发布时身份」。
ALTER TABLE plugin_version
    ADD COLUMN auto_publish BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN plugin_version.auto_publish IS
    '受理时命中 SUPER_ADMIN 直发；扫描通过后跳过人工审核';
