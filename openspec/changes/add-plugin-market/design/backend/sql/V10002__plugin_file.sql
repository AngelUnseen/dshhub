-- V10002 · plugin_file 文件模型 + 收敛 npm 来源的 schema 收尾
--
-- 本脚本只做两件"必须"的事：
--   1) 新建 plugin_file，让插件制品具备"逐文件"粒度（对齐 skill_file + bundle.zip 的双存模型）；
--   2) 修正 plugin_version.git_commit 的类型不一致（DDL 是 CHAR(40)/bpchar，实体按 varchar 校验，
--      导致 hibernate schema-validation 在启动时失败）。这是既有缺陷，顺带在此收口。
--
-- 刻意不改的：
--   · ck_plugin_version_source / ck_plugin_version_submission_source / ck_plugin_submission_source
--     一律保留 'npm' 取值。本期只关掉"新提交入口"，存量 npm 来源的行必须仍然合法可读。
--     把 'npm' 从 CHECK 里摘掉会让存量数据变成违规行，Flyway 校验与读路径都会炸。
--   · plugin_version.tarball_key / plugin_submission.staged_tarball_key 继续保留并作为权威分发字节，
--     plugin_file 不是替代品，而是"可重建索引 + 去重载体"（技能侧同样保留 bundle.zip）。

-- ---------------------------------------------------------------------------
-- 1) plugin_file
-- ---------------------------------------------------------------------------
CREATE TABLE plugin_file (
    id           BIGSERIAL    PRIMARY KEY,
    version_id   BIGINT       NOT NULL REFERENCES plugin_version(id) ON DELETE CASCADE,
    file_path    VARCHAR(512) NOT NULL,
    file_size    BIGINT       NOT NULL,
    content_type VARCHAR(128),
    sha256       VARCHAR(64)  NOT NULL,
    storage_key  VARCHAR(512) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_plugin_file_path UNIQUE (version_id, file_path),
    -- NUL 无法存进 PG 的 varchar（写入即报 invalid byte sequence），故不在 CHECK 里重复判；
    -- 这里只挡"能存进去但语义非法"的形态：空串、穿越、绝对路径、Windows 反斜杠。
    CONSTRAINT ck_plugin_file_path CHECK (
        file_path <> ''
        AND file_path !~ '(^|/)\.\.(/|$)'
        AND file_path !~ '^/'
        AND position(chr(92) in file_path) = 0),
    CONSTRAINT ck_plugin_file_size CHECK (file_size >= 0),
    CONSTRAINT ck_plugin_file_sha256 CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_plugin_file_key CHECK (storage_key <> '')
);

COMMENT ON TABLE plugin_file IS
    '插件版本的逐文件索引。与 tarball 双存：tarball 是权威分发字节，本表用于重建/去重/浏览；一个版本的 file 集合经 NpmTarballNormalizer 重打包后必须能复现 plugin_version.sha512';
COMMENT ON COLUMN plugin_file.file_path IS
    '包内相对 POSIX 路径（不含 package/ 前缀），与 skill_file.file_path 同口径；写库前已由读取层拒绝 ..、绝对路径、反斜杠、NUL';
COMMENT ON COLUMN plugin_file.storage_key IS
    '内容寻址 key：plugin/files/{sha256 前 2 位}/{sha256}。同内容跨版本共用一个对象，删除时靠引用计数判定';
COMMENT ON COLUMN plugin_file.sha256 IS
    '文件内容摘要，是内容寻址的第一等输入；重建 tarball 前用它校验对象未被篡改';

-- 版本内按路径定位（重建、浏览）
CREATE INDEX idx_plugin_file_version ON plugin_file (version_id, file_path);
-- 引用计数：删版本/删插件时按 storage_key 反查还有没有别的版本在用
CREATE INDEX idx_plugin_file_storage ON plugin_file (storage_key);

-- ---------------------------------------------------------------------------
-- 2) 修正 git_commit 类型（CHAR(40) -> VARCHAR(40)）
-- ---------------------------------------------------------------------------
-- CHAR(n) 在 PG 里是 bpchar，Hibernate 对 String 的期望是 varchar；
-- 两者不匹配会让 validate 阶段直接抛 SchemaManagementException。
-- 插件市场是本次 change 新建的表，存量行数有限，重写代价可接受。
ALTER TABLE plugin_version
    ALTER COLUMN git_commit TYPE VARCHAR(40) USING nullif(btrim(git_commit), '')::varchar(40);

-- ---------------------------------------------------------------------------
-- 3) 语义注释：'npm' 只剩 legacy 含义
-- ---------------------------------------------------------------------------
COMMENT ON COLUMN plugin_submission.source IS
    '提交渠道：git / zip / folder（本期起不再接受 npm 新提交）；存量 npm 行保持可读，仅用于历史追溯';
COMMENT ON COLUMN plugin_version.submission_source IS
    '版本来自哪种提交渠道；npm 同样只表示存量';
COMMENT ON COLUMN plugin_version.source_type IS
    '制品分发通道：git = 按仓库地址+提交号分发；npm = 经内部 npm registry 分发（zip/folder 代发产物，与提交渠道无关）';
COMMENT ON COLUMN plugin_version.tarball_key IS
    '权威分发字节。plugin_file 可重建出同一份字节，但私服 publish 与审核浏览仍以本列为准';
