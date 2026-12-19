-- 插件版本表按 skill_version 的字段口径收敛：删掉从未写入的列、只留一个事实来源、
-- 补上技能侧已有的撤回留痕。全部语句幂等，允许在已被局部手工改过的库上重跑。

-- 1) README 正文：与技能侧一样按 plugin_file.storage_key 读冻结对象，版本行不再存快照。
--    本列自 V10001 起从未被受理链路写入（写入口只有已下线的旧提交链路），删掉不留半截事实。
ALTER TABLE plugin_version DROP COLUMN IF EXISTS readme_snapshot;

-- 2) 头像：版本行只记暂存票据 id，对象键由 plugin-avatars/uploads/{id}.png 推导，
--    与 skill_avatar_upload.candidate_id 同一角色（票据行才是耐久记录）。
ALTER TABLE plugin_version ADD COLUMN IF NOT EXISTS avatar_upload_id VARCHAR(36);
COMMENT ON COLUMN plugin_version.avatar_upload_id IS
    '受理时消费的 plugin_avatar_upload.id；对象键由票据推导，上架时复制进图标存储并写入 plugin.active_avatar_id';
-- 存量行按旧对象键里的 uuid 回填，认不出来的留空（头像丢一个版本，不影响包与审计）。
UPDATE plugin_version
   SET avatar_upload_id = substring(avatar_object_key FROM
       '([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.png$')
 WHERE avatar_upload_id IS NULL
   AND avatar_object_key IS NOT NULL;
ALTER TABLE plugin_version DROP COLUMN IF EXISTS avatar_object_key;

-- 3) 代发尝试计数、退避时间与停机原因只归 plugin_publication_task（版本行不再镜像一份）。
--    依赖 next_attempt_at 的 coherence 只会挡住合法状态，一并删除。
ALTER TABLE plugin_version DROP CONSTRAINT IF EXISTS ck_plugin_version_publish_retry_coherence;
ALTER TABLE plugin_version DROP COLUMN IF EXISTS publish_attempt;
ALTER TABLE plugin_version DROP COLUMN IF EXISTS publish_error;
ALTER TABLE plugin_version DROP COLUMN IF EXISTS next_attempt_at;

-- 4) 撤回留痕：与 skill_version 的 yanked_at / yanked_by / yank_reason 同名同型。
ALTER TABLE plugin_version ADD COLUMN IF NOT EXISTS yanked_at TIMESTAMPTZ;
ALTER TABLE plugin_version ADD COLUMN IF NOT EXISTS yanked_by VARCHAR(128);
ALTER TABLE plugin_version ADD COLUMN IF NOT EXISTS yank_reason TEXT;
COMMENT ON COLUMN plugin_version.yanked_at IS '撤回时间；只有 status = YANKED 时有值，撤回不可恢复';
COMMENT ON COLUMN plugin_version.yanked_by IS '撤回操作人用户 id；与 skill_version.yanked_by 同义';
COMMENT ON COLUMN plugin_version.yank_reason IS '撤回原因原文；与 audit_log 的 YANK_PLUGIN_VERSION 同源';
