-- 文件：V10001__plugin_market.sql（单文件；PostgreSQL DDL 事务性，整体成功或整体回滚）
-- 来源：design/backend/07-data-model-ddl.md §6.1–§6.2 + backend/11-plugin-file-model-and-npm-source-scope.md。
-- 说明：本文件是插件市场 schema 的**唯一**建表来源，描述的是需求的**最终形态**，不保留中间态。
--
-- 为什么只有一个文件：插件市场是一个需求，它的表在开发期反复改过形状（暂存包 → 版本自有制品、
-- 提交单 → 版本生命周期、插件侧扫描镜像 → 统一扫描运行时）。这些中间态从未在任何长期环境里
-- 存在过，写成 V10001..V10016 十六个迁移，等于把一个需求的改稿史固化成十六个版本：空库要先建
-- plugin_submission / plugin_scan_report / plugin_scan_waiver / plugin_preview 再用后续迁移删掉，
-- 读代码的人还得把十六个文件按序在脑子里跑一遍才知道最终长什么样。因此直接合并：
--   · plugin_submission / plugin_scan_report / plugin_scan_waiver 三个过渡表**从未落地**；
--   · plugin_preview 表与 plugin_version.staged_tarball_key 的预检暂存层**从未落地**，
--     预检是纯解析（不写对象、不写表），版本在受理那一刻就把制品写全；
--   · 扫描结论统一存放 security_audit（subject_type = 'PLUGIN_VERSION'），插件侧不再有镜像表。
-- 后续结构调整直接改这里，不再追加 ALTER 迁移。
-- ============ 1. plugin（核心实体） ============
-- DSH 插件目录实体。与 DSHHub 技能（skill/skill_version）零共享，禁止跨表复用状态机。
CREATE TABLE plugin (
    id                  BIGSERIAL      PRIMARY KEY,
    namespace_id        BIGINT         NOT NULL REFERENCES namespace(id),
    slug                VARCHAR(64)    NOT NULL,
    package_name        VARCHAR(214)   NOT NULL,
    display_name        VARCHAR(200),
    summary             TEXT,
    owner_id            VARCHAR(255)   NOT NULL,
    visibility          VARCHAR(16)    NOT NULL,
    status              VARCHAR(16)    NOT NULL DEFAULT 'ACTIVE',
    latest_version_id   BIGINT,
    active_avatar_id    VARCHAR(512),
    hidden              BOOLEAN        NOT NULL DEFAULT FALSE,
    hidden_at           TIMESTAMPTZ,
    hidden_by           VARCHAR(128),
    prompt_copy_count   BIGINT         NOT NULL DEFAULT 0,
    created_by          VARCHAR(128)   NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by          VARCHAR(128),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    search_vector       tsvector GENERATED ALWAYS AS (
        setweight(to_tsvector('simple', coalesce(package_name, '')), 'A') ||
        setweight(to_tsvector('simple', coalesce(display_name, '')), 'B') ||
        setweight(to_tsvector('simple', coalesce(summary, '')), 'C')
    ) STORED,
    CONSTRAINT ck_plugin_status CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    CONSTRAINT ck_plugin_visibility CHECK (visibility IN ('PUBLIC', 'NAMESPACE_ONLY', 'PRIVATE')),
    CONSTRAINT ck_plugin_prompt_copy_count CHECK (prompt_copy_count >= 0)
);

COMMENT ON TABLE plugin IS 'DSH 插件目录实体（npm 包形态，声明 dsh.bundle）；与 skill 表无任何共享语义';
COMMENT ON COLUMN plugin.package_name IS 'npm 包名；全量唯一（归档行继续占位，包名不再有释放语义）';
COMMENT ON COLUMN plugin.display_name IS '插件展示名（单语，不再区分 zh/en）；为空时前端回落 package_name';
COMMENT ON COLUMN plugin.summary IS '一句话简介（单语）；为空时卡片不占位';
COMMENT ON COLUMN plugin.owner_id IS '独立归属人（可转移）；created_by 保留创建人。「我的插件」一律按本列过滤；页面展示的作者名由本列回查 user_account.display_name';
COMMENT ON COLUMN plugin.prompt_copy_count IS '「复制提示词次数」冗余计数；刻意不叫安装量（站内无法确认 DSH 内是否安装成功）。详情页、市场卡片与「我的插件」列表三处同源同字段同文案（PRD §10 v2.20 S06）：GET /api/v1/plugins 的 items[] 与 GET /api/v1/dashboard/plugins 的 items[] 投影都必须带该值，v1 唯一对外计数。浏览数（view）只落 plugin_stat_*、不进任何界面、不进列表投影';
COMMENT ON COLUMN plugin.visibility IS '可见范围三档（`PRD §6.3` v2.16）：PUBLIC 公开 / NAMESPACE_ONLY 仅命名空间 / PRIVATE 私有。与"空间是否公开"是两个正交维度，共同决定可见性与状态文案（`PRD §8.4` 四行判定表）。**刻意不设 DEFAULT**：产品口径是"提交时必选、无留空"，库层默认值会让漏传静默落成 PUBLIC（等于"没选就公开"），默认值本身仍是待拍板项（§14.2 Q10）';
COMMENT ON COLUMN plugin.status IS '容器治理状态：ACTIVE 在用 / ARCHIVED 归档；上架进度由 latest_version_id 派生，不落库。归档不再单独记时间与操作人——那两件事分别由 updated_at / updated_by 承载';
COMMENT ON COLUMN plugin.hidden IS '隐藏（下架与治理隐藏同档）；true 时退出市场、索引与安装文档，status 保持 ACTIVE';
COMMENT ON COLUMN plugin.hidden_at IS '最近一次设为隐藏的时间；解除隐藏时清空';
COMMENT ON COLUMN plugin.hidden_by IS '最近一次设为隐藏的操作人；解除隐藏时清空';

-- 唯一性：全量唯一（归档行继续占位），不再有部分唯一索引与"释放包名"
CREATE UNIQUE INDEX uq_plugin_package_name ON plugin (package_name);
CREATE UNIQUE INDEX uq_plugin_namespace_slug ON plugin (namespace_id, slug);

CREATE INDEX idx_plugin_published ON plugin (updated_at DESC) WHERE latest_version_id IS NOT NULL;
CREATE INDEX idx_plugin_namespace_status ON plugin (namespace_id, status);
CREATE INDEX idx_plugin_search_vector ON plugin USING GIN (search_vector);
CREATE INDEX idx_plugin_hidden ON plugin (hidden) WHERE hidden = TRUE;
CREATE INDEX idx_plugin_owner_visible ON plugin (owner_id, updated_at DESC, id DESC)
    WHERE hidden = FALSE AND status <> 'ARCHIVED';

-- ============ 1b. plugin_label（插件 ↔ 标签，多对多；复用技能侧词表） ============
-- 词表是既有的 label_definition / label_translation，**不新建插件专用词表**（PRD §8.3 v2.21）。
-- 结构与 skill_label 同构：一个插件可挂多个标签，一个标签下可有多个插件。
CREATE TABLE plugin_label (
    id                  BIGSERIAL      PRIMARY KEY,
    plugin_id           BIGINT         NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    label_id            BIGINT         NOT NULL REFERENCES label_definition(id) ON DELETE CASCADE,
    created_by          VARCHAR(128)   REFERENCES user_account(id),
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_plugin_label UNIQUE (plugin_id, label_id)
);

COMMENT ON TABLE plugin_label IS '插件与标签的多对多关联。标签词表与技能共用 label_definition，插件侧不建副本、不硬编码 slug（PRD §8.3 v2.21）。提交表单不含标签，挂摘发生在详情页标签面板';
COMMENT ON COLUMN plugin_label.created_by IS '执行挂载的人；摘除即删行，历史留审计表而非本表';

CREATE INDEX idx_plugin_label_plugin_id ON plugin_label (plugin_id);
CREATE INDEX idx_plugin_label_label_id ON plugin_label (label_id);

-- ============ 2. plugin_version（版本 = 唯一生命周期记录） ============
-- 提交单那张影子表已不存在：受理、扫描、审核、代发、上架全程只有这一行版本记录。
-- 一条版本行在受理瞬间就把自己的制品写全（整包 + 逐文件），因此键可以直接由 versionId 派生，
-- 不存在"暂存包先写、转正再搬"的两段式。
CREATE TABLE plugin_version (
    id                      BIGSERIAL      PRIMARY KEY,
    plugin_id               BIGINT         NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    version                 VARCHAR(64)    NOT NULL,
    -- 来源：npm 上游坐标 或 git 仓库坐标，二选一；submission_source 记"用户从哪条入口提交"
    source_type             VARCHAR(8)     NOT NULL,
    npm_registry            VARCHAR(500),
    git_url                 VARCHAR(1000),
    git_commit              VARCHAR(40),
    git_resolved_at         TIMESTAMPTZ,
    engines_dsh             VARCHAR(200),
    submission_source       VARCHAR(8)     NOT NULL,
    source_payload          JSONB          NOT NULL DEFAULT '{}'::jsonb,
    -- 制品：整包（代发用）+ 逐文件清单的汇总（明细在 plugin_file）
    tarball_key             VARCHAR(512),
    tarball_size_bytes      BIGINT,
    sha512                  VARCHAR(128),
    file_count              INT            NOT NULL DEFAULT 0,
    total_size              BIGINT         NOT NULL DEFAULT 0,
    -- 展示：清单解析产物 与 包内 README 快照
    readme_snapshot         TEXT,
    parsed_metadata_json    JSONB,
    changelog               TEXT,
    -- 生命周期与可见范围
    status                  VARCHAR(16)    NOT NULL DEFAULT 'DRAFT',
    requested_visibility    VARCHAR(20),
    auto_publish            BOOLEAN        NOT NULL DEFAULT FALSE,
    avatar_object_key       VARCHAR(512),
    published_at            TIMESTAMPTZ,
    publish_attempt         INT            NOT NULL DEFAULT 0,
    publish_error           VARCHAR(1000),
    next_attempt_at         TIMESTAMPTZ,
    created_by              VARCHAR(128)   NOT NULL,
    created_at              TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by              VARCHAR(128),
    updated_at              TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_plugin_version UNIQUE (plugin_id, version),
    CONSTRAINT ck_plugin_version_status CHECK (status IN (
        'DRAFT', 'SCANNING', 'SCAN_FAILED', 'UPLOADED', 'PENDING_REVIEW',
        'PUBLISHING', 'PUBLISH_FAILED', 'PUBLISHED', 'REJECTED', 'YANKED')),
    CONSTRAINT ck_plugin_version_publish_attempt CHECK (publish_attempt >= 0),
    -- 代发重试线索只属于"代发中"：其它状态残留 next_attempt_at 会让运维误判还有活儿在排队。
    CONSTRAINT ck_plugin_version_publish_retry_coherence CHECK (
        next_attempt_at IS NULL OR status = 'PUBLISHING'),
    CONSTRAINT ck_plugin_version_source CHECK (source_type IN ('npm', 'git')),
    CONSTRAINT ck_plugin_version_submission_source CHECK (submission_source IN ('npm', 'git', 'zip', 'folder')),
    CONSTRAINT ck_plugin_version_source_coherence CHECK (
        (source_type = 'npm' AND npm_registry IS NOT NULL AND git_url IS NULL AND git_commit IS NULL)
        OR (source_type = 'git' AND git_url IS NOT NULL AND git_commit IS NOT NULL AND npm_registry IS NULL)),
    CONSTRAINT ck_plugin_version_commit_hex CHECK (git_commit IS NULL OR git_commit ~ '^[0-9a-f]{40}$'),
    -- git 来源版本指纹：commit + resolved_at（溯源用，不参与唯一性判定）。
    -- 分支不落库：git 来源一律取默认分支 HEAD，用户不能指定 ref，事后也没有"按分支重取"的语义。
    -- 一插件一仓库、包在根目录，没有用户可控 path，故不设 path 列与 path 安全约束。
    CONSTRAINT ck_plugin_version_git_fingerprint CHECK (
        (source_type = 'git' AND git_commit IS NOT NULL AND git_resolved_at IS NOT NULL)
        OR (source_type = 'npm' AND git_commit IS NULL AND git_resolved_at IS NULL)),
    CONSTRAINT ck_plugin_version_source_payload CHECK (jsonb_typeof(source_payload) = 'object')
);

COMMENT ON COLUMN plugin_version.git_url IS '版本级仓库地址：git 来源版本的规范化 clone 地址。插件表不再存仓库地址——仓库属于某个版本（同一插件换源或换地址时历史版本仍可追溯）';
COMMENT ON COLUMN plugin_version.tarball_key IS '版本自有的整包对象键 plugin-packages/{versionId}/package.tgz；受理时写入，扫描与代发读它';
COMMENT ON COLUMN plugin_version.parsed_metadata_json IS 'package.json 解析后的规范化元数据快照；键序固定，与 skill_version.parsed_metadata_json 同构；物化前为 NULL';
COMMENT ON COLUMN plugin_version.published_at IS '上架时间（绝对时刻 TIMESTAMPTZ，与技能侧 skill_version.published_at 同型）；只有 PUBLISHED 版本有值，索引输出时折算为 Unix 秒（versions[].publishTimestamp）';
COMMENT ON COLUMN plugin_version.status IS 'DRAFT=已受理待扫描；SCANNING=扫描中；SCAN_FAILED=扫描执行失败可重试；UPLOADED=扫描完成但不可分发（红线未放行、免审待代发、撤回审核）；PENDING_REVIEW=等待人工审核；PUBLISHING=内部代发中；PUBLISH_FAILED=代发停机待手动重试；PUBLISHED=已上架（可安装）；REJECTED=审核拒绝终态；YANKED=人工撤下';
COMMENT ON COLUMN plugin_version.submission_source IS '内部记录提交来源（zip/folder 会代发为 npm），不写进索引';
COMMENT ON COLUMN plugin_version.publish_attempt IS '内部代发尝试次数；PUBLISHING 自环重试的上限依据，耗尽后停在 PUBLISH_FAILED 等人工重试，不重走扫描与审核';
COMMENT ON COLUMN plugin_version.publish_error IS '最后一次代发失败的脱敏原因（稳定错误码，不含 URL userinfo / token）；代发成功或重试成功后清空';
COMMENT ON COLUMN plugin_version.next_attempt_at IS '下一次内部代发尝试时间；仅 PUBLISHING 允许有值，NULL 表示不在队列中';
COMMENT ON COLUMN plugin_version.changelog IS '版本说明；与 skill_version.changelog 同型（TEXT、可空、无默认值）；发布链路不采集，仅重新发布继承源版本';
COMMENT ON COLUMN plugin_version.requested_visibility IS '提审时请求的目标可见范围；null 表示该版本未指定请求范围（历史行继承 plugin.visibility）';
COMMENT ON COLUMN plugin_version.auto_publish IS '受理时命中 SUPER_ADMIN 直发；扫描通过后跳过人工审核';
COMMENT ON COLUMN plugin_version.avatar_object_key IS '本次发布引用的插件头像私有对象键；上架时复制进图标存储并写入 plugin.active_avatar_id';
COMMENT ON COLUMN plugin_version.file_count IS '成员文件数；与 skill_version.file_count 同义';
COMMENT ON COLUMN plugin_version.total_size IS '成员文件未压缩总字节；与 skill_version.total_size 同义';

CREATE INDEX idx_plugin_version_published ON plugin_version (plugin_id, published_at DESC)
    WHERE status = 'PUBLISHED';
CREATE INDEX idx_plugin_version_status ON plugin_version (status, updated_at DESC);

-- ============ 3. plugin_file（版本成员文件清单） ============
-- 与 skill_file 同列同形，差异只在对象键前缀。审批浏览、重发重建、删除补偿全部按本表行走，
-- 不做前缀扫描：显示的字节就是登记的字节，粒度精确到文件。
CREATE TABLE plugin_file (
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

-- ============ 4. plugin_avatar_upload（头像私有暂存） ============
-- 与技能侧 skill_avatar_upload 同形（私有暂存、归属人独占、24 小时过期、按引用消费）。
-- 差异只有一处：技能侧绑定到头像候选（candidate_id），插件侧头像随一次发布生效，
-- 因此绑定到版本（plugin_version_id），上架时由版本上的 avatar_object_key 落到公开图标存储。
CREATE TABLE plugin_avatar_upload (
    id                VARCHAR(36) PRIMARY KEY,
    uploaded_by       VARCHAR(128) NOT NULL,
    object_key        VARCHAR(512),
    content_sha256    VARCHAR(64)  NOT NULL,
    expires_at        TIMESTAMP    NOT NULL,
    plugin_version_id BIGINT       REFERENCES plugin_version(id) ON DELETE SET NULL
);

CREATE INDEX idx_plugin_avatar_upload_expiry ON plugin_avatar_upload (expires_at)
    WHERE plugin_version_id IS NULL AND object_key IS NOT NULL;

COMMENT ON TABLE plugin_avatar_upload IS '插件头像私有暂存：上传成功不等于生效，受理时绑定到版本，版本上架时落到 dsh/icons';
COMMENT ON COLUMN plugin_avatar_upload.object_key IS '私有暂存对象键 plugin-avatars/uploads/{uuid}.png；清理后置空';
COMMENT ON COLUMN plugin_avatar_upload.plugin_version_id IS '受理时消费该上传的版本；为空即未被引用的暂存图，过期后清理';

-- ============ 5. plugin_publication_task（代发耐久队列） ============
-- 审核通过（或免审受理）与入队必须同一事务提交，否则会出现"状态已通过、队列里没活儿"的静默卡死。
CREATE TABLE plugin_publication_task (
    id                BIGSERIAL    PRIMARY KEY,
    plugin_version_id BIGINT       NOT NULL UNIQUE REFERENCES plugin_version(id) ON DELETE CASCADE,
    status            VARCHAR(16)  NOT NULL DEFAULT 'READY',
    attempt_count     INT          NOT NULL DEFAULT 0,
    next_attempt_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_owner       VARCHAR(64),
    lease_until       TIMESTAMPTZ,
    last_error_code   VARCHAR(64),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_publication_task_status CHECK (status IN ('READY', 'CLAIMED', 'DONE', 'FAILED')),
    CONSTRAINT ck_plugin_publication_task_attempt CHECK (attempt_count >= 0)
);

CREATE INDEX idx_plugin_publication_task_dispatch ON plugin_publication_task (next_attempt_at, id)
    WHERE status IN ('READY', 'CLAIMED');

-- ============ 6. plugin_version_stats（复制提示词计数，按版本） ============
-- 与 skill_version_stats 逐列同构：一行一版本、主键就是版本 id、UPSERT 原地 +1。
--
-- 为什么不是「事件表 + 日汇总表」：技能侧统计只有一个计数器（skill.download_count 是总数，
-- skill_version_stats.download_count 是版本明细），两侧口径必须一致才可横向比较。事件溯源
-- 那套（去重事件流 + 按天物化）在没有第二个消费者之前只是多两张表、多一条写入链：
-- 它唯一的额外能力是「按时间重算」，而本产品没有任何界面读时间序列。
-- 因此这里刻意**不做**去重、不记日期：与技能侧同为「发生即 +1」。
-- 跨版本合计仍落在 plugin.prompt_copy_count（对应 skill.download_count），本表只提供版本维度。
CREATE TABLE plugin_version_stats (
    plugin_version_id   BIGINT       PRIMARY KEY REFERENCES plugin_version(id) ON DELETE CASCADE,
    plugin_id           BIGINT       NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    prompt_copy_count   BIGINT       NOT NULL DEFAULT 0,
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_version_stats_prompt_copy_count CHECK (prompt_copy_count >= 0)
);

COMMENT ON TABLE plugin_version_stats IS
    '复制提示词次数（按版本）；与 skill_version_stats 逐列同构，唯一差异是计数器名称';
COMMENT ON COLUMN plugin_version_stats.prompt_copy_count IS
    '该版本被复制提示词的次数；与 plugin.prompt_copy_count（跨版本合计）同名同义，写入时同事务双写';
COMMENT ON COLUMN plugin_version_stats.updated_at IS
    '最近一次计数变化时间；技能侧同名同义，不表达"最后浏览时间"这类时间语义';

CREATE INDEX idx_plugin_version_stats_plugin_id ON plugin_version_stats (plugin_id);

-- ============ 7. plugin_index_state ============
CREATE TABLE plugin_index_state (
    id                  SMALLINT       PRIMARY KEY DEFAULT 1,
    dirty               BOOLEAN        NOT NULL DEFAULT TRUE,
    gen                 BIGINT         NOT NULL DEFAULT 0,
    built_gen           BIGINT         NOT NULL DEFAULT 0,
    dirty_marked_at     TIMESTAMPTZ,
    lease_until         TIMESTAMPTZ,
    lease_owner         VARCHAR(64),
    current_key         VARCHAR(512),
    current_etag        VARCHAR(128),
    current_size_bytes  BIGINT,
    last_built_at       TIMESTAMPTZ,
    last_error          VARCHAR(2000),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_index_state_single_row CHECK (id = 1),
    CONSTRAINT ck_plugin_index_state_gen CHECK (gen >= built_gen AND built_gen >= 0)
);

COMMENT ON TABLE plugin_index_state IS '单行脏标记 + 世代号。多副本安全：claim 用 UPDATE ... WHERE dirty AND lease 过期 RETURNING，不引入分布式锁';
COMMENT ON COLUMN plugin_index_state.gen IS '每次认领 +1；构建完成时若 gen > 认领值，说明期间又标脏，立即再跑一轮（天然合并抖动）';

INSERT INTO plugin_index_state (id, dirty) VALUES (1, TRUE);

-- ============ 8. plugin_report（举报：独立表，不复用 skill_report；只记录，不做处置流转） ============
-- 为什么不复用 skill_report：该表 skill_id NOT NULL，且 SkillReportService.submit 会断言 skill 存在并触发 skill 领域事件，
-- 挂插件需要改表 + 改服务 + 改既有后台查询三处，而举报是一张窄表就能承载的（§3.5）。
-- 为什么不建处置状态机：本期只承诺"入口"（PRD §1.2/§5.1），处置流程与责任方不在范围内。
-- 表里刻意没有状态列、也没有处理人/处理时间/处理备注列：没有状态列，就不可能出现"半套处置流程"。
CREATE TABLE plugin_report (
    id              BIGSERIAL     PRIMARY KEY,
    plugin_id       BIGINT        NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    plugin_version  VARCHAR(64),
    reporter_id     VARCHAR(255)  NOT NULL,
    reason_code     VARCHAR(32)   NOT NULL,
    details         VARCHAR(2000),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_report_reason CHECK (reason_code IN (
        'misleading', 'malicious', 'license', 'spam', 'other'))
);

COMMENT ON TABLE plugin_report IS '插件举报记录（只读可见，不做处置流转）；与 skill_report 零共享，只复用"理由码 → 文案"';
COMMENT ON COLUMN plugin_report.plugin_version IS '可空：举报可以只针对插件整体（如简介误导），不必绑定版本';

CREATE INDEX idx_plugin_report_created ON plugin_report (created_at DESC);
CREATE INDEX idx_plugin_report_plugin ON plugin_report (plugin_id, created_at DESC);

-- ============ 9. plugin_storage_delete_compensation（硬删除的对象存储补偿） ============
-- 与 skill_storage_delete_compensation（V33）同构。
--
-- 语义：业务事务提交后删除对象存储；删除失败必须留痕，否则对象永久成为孤儿。
-- plugin_id 与 skill_id 同口径：不加外键、可空——记录发生在事务提交之后，此时 plugin 行已被物理删除，
-- 加外键会导致补偿记录本身写不进去。
CREATE TABLE plugin_storage_delete_compensation (
    id                 BIGSERIAL     PRIMARY KEY,
    plugin_id          BIGINT,
    namespace          VARCHAR(128)  NOT NULL,
    slug               VARCHAR(128)  NOT NULL,
    storage_keys_json  TEXT          NOT NULL,
    status             VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    attempt_count      INTEGER       NOT NULL DEFAULT 0,
    last_error         TEXT,
    last_attempt_at    TIMESTAMPTZ,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE plugin_storage_delete_compensation IS
    '插件硬删除后对象存储清理失败的重试补偿队列；与 skill_storage_delete_compensation 同构';

CREATE INDEX idx_plugin_storage_delete_comp_status_created
    ON plugin_storage_delete_compensation (status, created_at);

-- ============ 10. review_task（既有表：插件审核/可见范围扩展） ============
-- subject_type 是 VARCHAR(32) 且无 CHECK 约束（见 V1/V50），新增枚举值不需要改表结构。
COMMENT ON COLUMN review_task.subject_type IS
    '审核主题类型：SKILL_VERSION / SKILL_METADATA / SUITE_VERSION / PLUGIN_VERSION（插件市场 v1.0 新增）';

CREATE UNIQUE INDEX uq_review_task_plugin_version_pending
    ON review_task (subject_type, subject_version_id)
    WHERE subject_type = 'PLUGIN_VERSION' AND status = 'PENDING';

-- Plugin scope requests use typed payload columns, never Skill visibility fields.
ALTER TABLE review_task
    ADD COLUMN plugin_previous_visibility VARCHAR(16),
    ADD COLUMN plugin_requested_visibility VARCHAR(16);

CREATE UNIQUE INDEX uq_plugin_visibility_pending ON review_task (subject_id)
    WHERE subject_type = 'PLUGIN_VERSION' AND status = 'PENDING' AND plugin_requested_visibility IS NOT NULL;

-- ============ 11. 扫描运行时统一（技能与插件共用一个扫描链路） ============
-- security_audit 成为唯一结论表：一行归属 (version_id, subject_type)。
-- 版本标识只在各自表内唯一，因此所有不带扫描器类型的查询也必须带上 subject_type。
-- 插件侧的 plugin_scan_report / plugin_scan_waiver 不再存在，plugin_version 上也没有 scan_* 派生列：
-- 想要当前结论就查 security_audit，不再有一份"会失真的缓存"。
ALTER TABLE security_audit RENAME COLUMN skill_version_id TO version_id;

ALTER TABLE security_audit
    ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION',
    ADD COLUMN fingerprint VARCHAR(128);

ALTER TABLE security_audit
    ADD CONSTRAINT ck_security_audit_subject_type
        CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'));

CREATE INDEX idx_security_audit_subject_latest
    ON security_audit (subject_type, version_id, scanner_type, created_at DESC)
    WHERE deleted_at IS NULL;

COMMENT ON COLUMN security_audit.subject_type IS
    'Which version table version_id points at: SKILL_VERSION or PLUGIN_VERSION.';
COMMENT ON COLUMN security_audit.fingerprint IS
    'Scanner-produced report fingerprint, used to bind a red-line verdict to its evidence.';

ALTER TABLE scan_task_outbox RENAME COLUMN skill_path TO package_path;

ALTER TABLE scan_task_outbox
    ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION';

ALTER TABLE scan_task_outbox
    ADD CONSTRAINT ck_scan_task_outbox_subject_type
        CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'));

COMMENT ON COLUMN scan_task_outbox.package_path IS
    'Filesystem path handed to the scanner in local mode; null in upload mode.';
COMMENT ON COLUMN scan_task_outbox.subject_type IS
    'Which version table version_id points at: SKILL_VERSION or PLUGIN_VERSION.';
