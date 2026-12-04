-- V10002: 插件独立归属人 + 与 status 正交的隐藏治理标志
-- 对齐技能侧 skill.owner_id / skill.hidden 的治理模型：
--   * owner_id 可转移，created_by 永远是创建人；
--   * hidden 是独立标记，true 时 status 保持原值（可 LISTED）；
--   * 存量 status='HIDDEN' 仍然通过 HIDDEN 筛选兼容，但不回写 hidden 列。

ALTER TABLE plugin ADD COLUMN owner_id VARCHAR(255);
UPDATE plugin SET owner_id = created_by WHERE owner_id IS NULL;
ALTER TABLE plugin ALTER COLUMN owner_id SET NOT NULL;

ALTER TABLE plugin ADD COLUMN hidden BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE plugin ADD COLUMN hidden_at TIMESTAMPTZ;
ALTER TABLE plugin ADD COLUMN hidden_by VARCHAR(255);

COMMENT ON COLUMN plugin.owner_id IS '独立归属人（可转移）；created_by 保留创建人。「我的插件」一律按本列过滤';
COMMENT ON COLUMN plugin.hidden IS '与 status 正交的隐藏标志；true 时 status 保持原值，市场/搜索/安装/索引一律排除';
COMMENT ON COLUMN plugin.hidden_at IS '最近一次设为隐藏的时间；解除隐藏时清空';
COMMENT ON COLUMN plugin.hidden_by IS '最近一次设为隐藏的操作人；解除隐藏时清空';

CREATE INDEX idx_plugin_hidden ON plugin(hidden) WHERE hidden = TRUE;
CREATE INDEX idx_plugin_owner_visible ON plugin(owner_id, updated_at DESC, id DESC)
    WHERE hidden = FALSE AND status NOT IN ('HIDDEN', 'REMOVED');
