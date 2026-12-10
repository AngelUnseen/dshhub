-- 插件头像：与技能侧 skill_avatar_upload 同形（私有暂存、归属人独占、24 小时过期、按引用消费）。
-- 差异只有一处：技能侧绑定到头像候选（candidate_id），插件侧头像随一次发布生效，
-- 因此绑定到版本（plugin_version_id），上架时由版本上的 avatar_object_key 落到公开图标存储。
ALTER TABLE plugin_version ADD COLUMN avatar_object_key VARCHAR(512);

CREATE TABLE plugin_avatar_upload (
    id VARCHAR(36) PRIMARY KEY,
    uploaded_by VARCHAR(128) NOT NULL,
    object_key VARCHAR(512),
    content_sha256 VARCHAR(64) NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    plugin_version_id BIGINT REFERENCES plugin_version(id) ON DELETE SET NULL
);

CREATE INDEX idx_plugin_avatar_upload_expiry ON plugin_avatar_upload(expires_at)
    WHERE plugin_version_id IS NULL AND object_key IS NOT NULL;

COMMENT ON TABLE plugin_avatar_upload IS '插件头像私有暂存：上传成功不等于生效，受理时绑定到版本，版本上架时落到 dsh/icons';
COMMENT ON COLUMN plugin_avatar_upload.object_key IS '私有暂存对象键 plugin-avatars/uploads/{uuid}.png；清理后置空';
COMMENT ON COLUMN plugin_avatar_upload.plugin_version_id IS '受理时消费该上传的版本；为空即未被引用的暂存图，过期后清理';
COMMENT ON COLUMN plugin_version.avatar_object_key IS '本次发布引用的插件头像私有对象键；上架时复制进图标存储并写入 plugin.active_avatar_id';
