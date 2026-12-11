-- 插件包逐文件存储：与 skill_file 同列同形，一个版本的每个成员文件一行。
--
-- 对象键：plugins/{versionId}/{path}、plugin-packages/{versionId}/package.tgz。
-- 键里没有 pluginId，这是刻意的：版本行可能先于插件行存在（预检即建 DRAFT 版本），
-- 归属在发布时才确定；发布只改 plugin_id、不搬字节，因此键不能携带归属信息。
--
-- 本迁移只做增量。staged_tarball_key 与 plugin_preview 表在读写两侧完成切换后
-- 由后续迁移删除，保证每一步都可部署、可回滚。

ALTER TABLE plugin_version
    ADD COLUMN IF NOT EXISTS file_count INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS total_size BIGINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN plugin_version.file_count IS '成员文件数；与 skill_version.file_count 同义';
COMMENT ON COLUMN plugin_version.total_size IS '成员文件未压缩总字节；与 skill_version.total_size 同义';

CREATE TABLE IF NOT EXISTS plugin_file (
    id           BIGSERIAL    PRIMARY KEY,
    version_id   BIGINT       NOT NULL REFERENCES plugin_version(id),
    file_path    VARCHAR(512) NOT NULL,
    file_size    BIGINT       NOT NULL,
    content_type VARCHAR(128),
    sha256       VARCHAR(64)  NOT NULL,
    storage_key  VARCHAR(512) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_plugin_file_path UNIQUE (version_id, file_path)
);

COMMENT ON TABLE plugin_file IS '版本成员文件清单；与 skill_file 同列同形，差异只在对象键前缀';
COMMENT ON COLUMN plugin_file.file_path IS '包内相对路径，已剥掉 tarball 的 package/ 根目录';
COMMENT ON COLUMN plugin_file.sha256 IS '单文件 SHA-256；整包指纹另存 plugin_version.sha512';
COMMENT ON COLUMN plugin_file.storage_key IS '对象键 plugins/{versionId}/{path}；删除按此行收集，不做前缀扫描';
