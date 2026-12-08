-- 插件发布两段式：preview 冻结预检结果，publish 只读该行建版本（决策定稿 §一 / §五）。
--
-- 预检行是「制品字节 + 包坐标」的冻结快照。publish 不再重新解包、不再重新克隆：
-- 版本行的 sha512 / size / packageName / version / git commit 全部取本表的值，
-- 因此「preview 冻结 = 版本行 = 扫描物化 = 代发」是同一个 sha512。
--
-- tarball_key 是裸对象 key `plugin/preview/{uuid}/package.tgz`，刻意不掺 versionId：
-- 预检发生在版本行存在之前，此时没有 versionId 可用。
--
-- 本表**没有 state 列**。「是否被引用」= EXISTS(plugin_version WHERE staged_tarball_key = tarball_key)：
-- 状态列会在版本被硬删除后失真，引用关系不会。引用即保留，不设消费语义。

CREATE TABLE plugin_preview (
    id            BIGSERIAL PRIMARY KEY,
    actor_id      VARCHAR(128) NOT NULL,
    namespace_id  BIGINT       NOT NULL,
    source_type   VARCHAR(8)   NOT NULL,
    sha512        VARCHAR(128) NOT NULL,
    size_bytes    BIGINT       NOT NULL,
    package_name  VARCHAR(214) NOT NULL,
    version       VARCHAR(64)  NOT NULL,
    tarball_key   VARCHAR(512) NOT NULL,
    git_branch    VARCHAR(255),
    git_commit    VARCHAR(64),
    metadata_json TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_plugin_preview_tarball_key UNIQUE (tarball_key),
    CONSTRAINT ck_plugin_preview_source_type CHECK (source_type IN ('zip', 'git')),
    CONSTRAINT ck_plugin_preview_size_bytes CHECK (size_bytes >= 0)
);

COMMENT ON TABLE plugin_preview IS
    '插件发布预检冻结行；引用即保留，清理任务只回收过期且无版本引用的行与对象';
COMMENT ON COLUMN plugin_preview.tarball_key IS
    '裸对象 key plugin/preview/{uuid}/package.tgz，同时是 plugin_version.staged_tarball_key 的取值';
COMMENT ON COLUMN plugin_preview.expires_at IS
    '预检失效时刻；zip 默认 1h、git 默认 2h，过期且无版本引用的行由清理任务回收';
COMMENT ON COLUMN plugin_preview.metadata_json IS
    '预检产出物（条目数、未压缩体积、warnings 等），publish 原样透传，不重新计算';

-- 清理任务按 expires_at 扫描。
CREATE INDEX idx_plugin_preview_expires_at ON plugin_preview (expires_at);

-- 归属校验：actor + namespace 是 fileId 五条校验里的「归属」那一条。
CREATE INDEX idx_plugin_preview_actor_namespace ON plugin_preview (actor_id, namespace_id);

-- 「是否被引用」的判定路径；partial 是因为绝大多数历史行没有暂存键。
CREATE INDEX idx_plugin_version_staged_tarball_key
    ON plugin_version (staged_tarball_key)
    WHERE staged_tarball_key IS NOT NULL;
