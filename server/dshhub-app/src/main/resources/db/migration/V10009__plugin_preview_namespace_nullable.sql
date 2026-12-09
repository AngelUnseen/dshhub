-- 预检与空间解耦：preview 只冻结「制品 + 坐标」，不再绑定 namespace。
--
-- 理由：所有空间的预检产物完全一致（同一份 tarball、同一份 sha512、同一套 warnings），
-- 空间只在受理时才决定归属与权限。绑定空间会让前端被迫「先选空间才能解析」，
-- 与技能侧「选包即解析」的节奏不一致。
--
-- 权限没有放宽：publish 仍然先 requireWritableNamespace，再校验 fileId 归属（actor）。
-- 变化只是「跨空间复用同一个 fileId」从拒绝变成允许——这正是需求要的。

ALTER TABLE plugin_preview ALTER COLUMN namespace_id DROP NOT NULL;

COMMENT ON COLUMN plugin_preview.namespace_id IS
    '预检时可选记录的空间；为空表示与空间无关，归属在 publish 时判定';

-- 归属校验退化为单列：按 actor 找自己最近一次预检（撤销、排障）。
CREATE INDEX IF NOT EXISTS idx_plugin_preview_actor_created_at
    ON plugin_preview (actor_id, created_at DESC);
