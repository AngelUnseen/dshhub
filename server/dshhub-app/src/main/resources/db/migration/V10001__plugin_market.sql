-- 文件：V10001__plugin_market.sql（单文件；PostgreSQL DDL 事务性，整体成功或整体回滚）
-- 来源：design/backend/07-data-model-ddl.md §6.1–§6.2。顺序不可调换。
-- 说明：本文件是插件市场表的**唯一**建表来源。列顺序与 Plugin 实体字段顺序一一对应，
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
    icon_key            VARCHAR(512),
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

-- ============ 2. plugin_version ============
CREATE TABLE plugin_version (
    id                  BIGSERIAL      PRIMARY KEY,
    plugin_id           BIGINT         NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    version             VARCHAR(64)    NOT NULL,
    source_type         VARCHAR(8)     NOT NULL,
    npm_registry        VARCHAR(500),
    git_url             VARCHAR(1000),
    git_commit          CHAR(40),
    git_branch          VARCHAR(200),
    git_resolved_at     TIMESTAMPTZ,
    engines_dsh         VARCHAR(200),
    tarball_key         VARCHAR(512),
    tarball_size_bytes  BIGINT,
    sha512              VARCHAR(128),
    readme_snapshot     TEXT,
    metadata_snapshot   JSONB          NOT NULL DEFAULT '{}'::jsonb,
    published_at        TIMESTAMPTZ,
    status              VARCHAR(16)    NOT NULL DEFAULT 'SCAN_PASSED',
    submission_source   VARCHAR(8)     NOT NULL,
    scan_verdict        VARCHAR(16),
    scan_report_id      BIGINT,
    scan_waived         BOOLEAN        NOT NULL DEFAULT FALSE,
    publish_attempt     INT            NOT NULL DEFAULT 0,
    publish_error       VARCHAR(1000),
    next_attempt_at     TIMESTAMPTZ,
    created_by          VARCHAR(128)   NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by          VARCHAR(128),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_plugin_version UNIQUE (plugin_id, version),
    CONSTRAINT ck_plugin_version_status CHECK (status IN (
        'SCAN_PASSED', 'PENDING_REVIEW', 'APPROVED', 'PUBLISHING', 'PUBLISHED', 'REJECTED', 'YANKED')),
    CONSTRAINT ck_plugin_version_publish_attempt CHECK (publish_attempt >= 0),
    -- 待代发态的一致性：只有 APPROVED / SCAN_PASSED 允许带 publish_error 与 next_attempt_at（重试线索），
    -- 已上架或已撤下的版本不允许残留"待重试"字段，避免运维误判还有活儿在排队。
    -- 反过来也要兜住：进了 APPROVED 就必须有 next_attempt_at（否则队列谓词扫不到它，版本会静默卡死）。
    CONSTRAINT ck_plugin_version_publish_retry_coherence CHECK (
        (next_attempt_at IS NULL OR status IN ('SCAN_PASSED', 'APPROVED'))
        AND (status <> 'APPROVED' OR next_attempt_at IS NOT NULL)),
    CONSTRAINT ck_plugin_version_source CHECK (source_type IN ('npm', 'git')),
    CONSTRAINT ck_plugin_version_submission_source CHECK (submission_source IN ('npm', 'git', 'zip', 'folder')),
    CONSTRAINT ck_plugin_version_verdict CHECK (scan_verdict IS NULL
        OR scan_verdict IN ('clear', 'review', 'red')),
    CONSTRAINT ck_plugin_version_source_coherence CHECK (
        (source_type = 'npm' AND npm_registry IS NOT NULL AND git_url IS NULL AND git_commit IS NULL)
        OR (source_type = 'git' AND git_url IS NOT NULL AND git_commit IS NOT NULL AND npm_registry IS NULL)),
    CONSTRAINT ck_plugin_version_commit_hex CHECK (git_commit IS NULL OR git_commit ~ '^[0-9a-f]{40}$'),
    -- git 来源版本指纹三件套：commit + branch + resolved_at（溯源用，不参与唯一性判定）。
    -- 一插件一仓库、包在根目录，没有用户可控 path，故不设 path 列与 path 安全约束。
    CONSTRAINT ck_plugin_version_git_fingerprint CHECK (
        (source_type = 'git' AND git_commit IS NOT NULL AND git_branch IS NOT NULL
         AND git_resolved_at IS NOT NULL)
        OR (source_type = 'npm' AND git_commit IS NULL AND git_branch IS NULL
            AND git_resolved_at IS NULL)),
    CONSTRAINT ck_plugin_version_waived CHECK (scan_waived = FALSE OR scan_verdict = 'red')
);

COMMENT ON COLUMN plugin_version.scan_verdict IS '最近一次「成功」扫描的裁决；扫描失败不覆盖该列（失败写入 plugin_scan_report.status=FAILED）';
COMMENT ON COLUMN plugin_version.scan_waived IS '冗余派生列：该版本当前的裁决指纹是否命中有效放行（真源是 plugin_scan_waiver，按 package_name+version+fingerprint 判定）；仅 red 可能为真';
COMMENT ON COLUMN plugin_version.git_url IS '版本级仓库地址：git 来源版本的规范化 clone 地址。插件表不再存仓库地址——仓库属于某个版本（同一插件换源或换地址时历史版本仍可追溯）';
COMMENT ON COLUMN plugin_version.status IS 'SCAN_PASSED=扫描通过（待审或免审待代发）；PENDING_REVIEW=等待审核（制品只在暂存区）；APPROVED=审核通过待代发（免审空间不出现）；PUBLISHING=代发中可重试；PUBLISHED=已发布（可安装）；REJECTED=审核拒绝终态（制品从未推送）；YANKED=人工撤下';
COMMENT ON COLUMN plugin_version.publish_attempt IS '代发尝试次数；PUBLISHING 自环重试的上限依据，耗尽后停在 APPROVED（需审核空间）或退回 SCAN_PASSED（免审空间），两者都可重试且不重走扫描与审核';
COMMENT ON COLUMN plugin_version.publish_error IS '最后一次代发失败的脱敏原因（稳定错误码，不含 URL userinfo / token）；代发成功或重试成功后清空';
COMMENT ON COLUMN plugin_version.next_attempt_at IS '下一次代发尝试时间；退避重试与手动重试共用，NULL 表示不在队列中';
COMMENT ON COLUMN plugin_version.submission_source IS '内部记录提交来源（zip/folder 会代发为 npm），不写进索引';
COMMENT ON COLUMN plugin_version.published_at IS '上架时间（绝对时刻 TIMESTAMPTZ，与技能侧 skill_version.published_at 同型）；只有 PUBLISHED 版本有值，索引输出时折算为 Unix 秒（versions[].publishTimestamp）';

CREATE INDEX idx_plugin_version_published ON plugin_version (plugin_id, published_at DESC)
    WHERE status = 'PUBLISHED';
CREATE INDEX idx_plugin_version_status ON plugin_version (status, updated_at DESC);
CREATE INDEX idx_plugin_version_report ON plugin_version (scan_report_id);
-- 代发待办：只扫"待审已通过/免审待发"且到期的行，不随历史行变大（审核结论已定的才进队列）
CREATE INDEX idx_plugin_version_publish_queue ON plugin_version (next_attempt_at, id)
    WHERE status IN ('APPROVED', 'SCAN_PASSED') AND next_attempt_at IS NOT NULL;

-- ============ 3. plugin_scan_report ============
-- 归属以「提交」为准：红线终止时不建版本，报告必须仍有挂载点，否则放行与追溯都无对象可绑。
-- plugin_submission_id 的内联 FK 不写在这里（表还没建），在本文件第 4 段建完 plugin_submission 后用 ALTER 追加。
CREATE TABLE plugin_scan_report (
    id                  BIGSERIAL      PRIMARY KEY,
    plugin_submission_id BIGINT        NOT NULL,
    plugin_version_id   BIGINT,
    attempt_no          INT            NOT NULL,
    status              VARCHAR(16)    NOT NULL,
    verdict             VARCHAR(16),
    capabilities        JSONB          NOT NULL DEFAULT '[]'::jsonb,
    red_line_codes      JSONB          NOT NULL DEFAULT '[]'::jsonb,
    summary             JSONB          NOT NULL DEFAULT '{}'::jsonb,
    report              JSONB,
    report_truncated    BOOLEAN        NOT NULL DEFAULT FALSE,
    tool_version        VARCHAR(64)    NOT NULL,
    schema_version      INT            NOT NULL,
    fingerprint         VARCHAR(128),
    tarball_sha512      VARCHAR(128),
    duration_ms         INT,
    error_message       VARCHAR(2000),
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_scan_report_status CHECK (status IN ('SUCCESS', 'FAILED')),
    CONSTRAINT ck_plugin_scan_report_verdict CHECK (verdict IS NULL
        OR verdict IN ('clear', 'review', 'red')),
    CONSTRAINT ck_plugin_scan_report_attempt CHECK (attempt_no >= 1),
    -- 成功必有裁决；但「成功必有版本」不成立：红线是 SUCCESS+RED 且没有版本。
    CONSTRAINT ck_plugin_scan_report_success_has_verdict CHECK (
        (status = 'SUCCESS' AND verdict IS NOT NULL) OR (status = 'FAILED')),
    CONSTRAINT ck_plugin_scan_report_schema CHECK (schema_version > 0),
    CONSTRAINT uq_plugin_scan_report_attempt UNIQUE (plugin_submission_id, attempt_no)
);

COMMENT ON TABLE plugin_scan_report IS '一次扫描一行，不覆盖历史。归属以提交为单位（plugin_submission_id NOT NULL）：成功发布后才顺带挂上版本；红线/失败只有提交没有版本';
COMMENT ON COLUMN plugin_scan_report.attempt_no IS '该提交内第几次扫描尝试（从 1 起）；与 submission_id 组成唯一键，重扫不覆盖旧行';
COMMENT ON COLUMN plugin_scan_report.plugin_version_id IS '可空：只有真正建出版本（review/clear 且代发+落库成功）后才回填，红线与失败恒为 NULL';
COMMENT ON COLUMN plugin_scan_report.report IS '完整脱敏报告；超过 1 MiB 只存稳定字段 + summary，并置 report_truncated';
COMMENT ON COLUMN plugin_scan_report.tarball_sha512 IS '与被扫产物对应，证明"扫的就是发的"；与 plugin_version.sha512 不等即视为供应链异常';

CREATE INDEX idx_plugin_scan_report_submission ON plugin_scan_report (plugin_submission_id, attempt_no DESC);
CREATE INDEX idx_plugin_scan_report_version ON plugin_scan_report (plugin_version_id, created_at DESC)
    WHERE plugin_version_id IS NOT NULL;
CREATE INDEX idx_plugin_scan_report_verdict ON plugin_scan_report (verdict, created_at DESC)
    WHERE status = 'SUCCESS';
CREATE INDEX idx_plugin_scan_report_tool ON plugin_scan_report (tool_version, created_at DESC);
CREATE INDEX idx_plugin_scan_report_fingerprint ON plugin_scan_report (fingerprint)
    WHERE fingerprint IS NOT NULL;

ALTER TABLE plugin_version
    ADD CONSTRAINT fk_plugin_version_scan_report
    FOREIGN KEY (scan_report_id) REFERENCES plugin_scan_report(id);

-- ============ 4. plugin_submission ============
CREATE TABLE plugin_submission (
    id                  BIGSERIAL      PRIMARY KEY,
    namespace_id        BIGINT         NOT NULL REFERENCES namespace(id),
    submitted_by        VARCHAR(128)   NOT NULL,
    source              VARCHAR(8)     NOT NULL,
    status              VARCHAR(24)    NOT NULL,
    package_name        VARCHAR(214)   NOT NULL,
    version             VARCHAR(64)    NOT NULL,
    plugin_id           BIGINT         REFERENCES plugin(id),
    plugin_version_id   BIGINT         REFERENCES plugin_version(id),
    source_payload      JSONB          NOT NULL DEFAULT '{}'::jsonb,
    staged_tarball_key  VARCHAR(512),
    tarball_sha512      VARCHAR(128),
    scan_report_id      BIGINT         REFERENCES plugin_scan_report(id),
    verdict             VARCHAR(16),
    attempt_count       INT            NOT NULL DEFAULT 0,
    next_attempt_at     TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_until         TIMESTAMPTZ,
    lease_owner         VARCHAR(64),
    error_code          VARCHAR(64),
    error_detail        VARCHAR(2000),
    finished_at         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_submission_source CHECK (source IN ('npm', 'git', 'zip', 'folder')),
    CONSTRAINT ck_plugin_submission_status CHECK (status IN (
        'RECEIVED', 'MATERIALIZING', 'SCANNING', 'SCAN_RED',
        'PENDING_REVIEW', 'PUBLISHING', 'PUBLISHED', 'SCAN_FAILED',
        'REVIEW_REJECTED', 'PUBLISH_FAILED', 'VALIDATION_FAILED', 'CANCELED')),
    CONSTRAINT ck_plugin_submission_verdict CHECK (verdict IS NULL
        OR verdict IN ('clear', 'review', 'red')),
    CONSTRAINT ck_plugin_submission_attempts CHECK (attempt_count >= 0),
    CONSTRAINT ck_plugin_submission_payload CHECK (jsonb_typeof(source_payload) = 'object')
);

COMMENT ON TABLE plugin_submission IS '提交生命周期状态机。HTTP 请求内只做毫秒级同步校验，扫描/代发/落库/索引重建全部异步';
COMMENT ON COLUMN plugin_submission.status IS '提交作业状态：RECEIVED/MATERIALIZING/SCANNING/SCAN_RED 为扫描前段（此时版本行尚未创建）；PENDING_REVIEW=等待审核；PUBLISHING=代发中；PUBLISHED=已发布；SCAN_FAILED/REVIEW_REJECTED/PUBLISH_FAILED/VALIDATION_FAILED/CANCELED 为终态';
COMMENT ON COLUMN plugin_submission.source_payload IS '来源参数快照：npm{packageName, resolvedVersion, resolvedAt} / git{url} / zip{filedName} / folder{filedName}；不含任何凭据。npm 的 resolvedVersion 是服务端 resolveLatest(packageName) 在提交那一刻解析出的最新非预发布版本（registry latest dist-tag，跳 prerelease），不是用户原话——用户只填包名，请求里不允许出现 version。该版本提交即冻结：materialize 下载、scan、publish、upsertVersion、索引组装全程复用这一个 resolvedVersion，任何阶段都不重新解析 latest；上游后续发版不影响已上架版本，要上新版必须重新提交';
COMMENT ON COLUMN plugin_submission.lease_owner IS '认领者标识（host:pid:uuid），用于排障；与 scan_task_outbox 的 lease 模式同构';

-- 同一 name@version 同时只允许一条在途提交：同步校验与 worker 落库之间的竞态在这一层兜底。
-- SCAN_RED 不在集合内：红线是"待裁决"而非在途，作者改包后应能立即重提，不被旧提交挡住。
-- PENDING_REVIEW 与 PUBLISHING 在集合内：等待审核、代发中都属于在途（同版本再提也只会撞 npm 同版本冲突）。
-- APPROVED 刻意不进集合：审核已通过、只差代发，属于可重试的"卡住"而不是在途（见 §4.6 附表）；
--   把它挡在唯一索引外，作者可以在不改包的前提下继续等 worker，也可以放弃后重提一个新版本。
CREATE UNIQUE INDEX uq_plugin_submission_active ON plugin_submission (package_name, version)
    WHERE status IN ('RECEIVED', 'MATERIALIZING', 'SCANNING', 'PENDING_REVIEW', 'PUBLISHING');

CREATE INDEX idx_plugin_submission_dispatch ON plugin_submission (next_attempt_at, id)
    WHERE status = 'RECEIVED';
CREATE INDEX idx_plugin_submission_lease ON plugin_submission (lease_until)
    WHERE status IN ('MATERIALIZING', 'SCANNING', 'PUBLISHING');
CREATE INDEX idx_plugin_submission_submitter ON plugin_submission (submitted_by, created_at DESC);
CREATE INDEX idx_plugin_submission_namespace ON plugin_submission (namespace_id, created_at DESC);
CREATE INDEX idx_plugin_submission_review ON plugin_submission (status, updated_at DESC)
    WHERE status IN ('PENDING_REVIEW', 'SCAN_RED');

-- 报告归属的循环外键：两张表都已存在，此处补。
ALTER TABLE plugin_scan_report
    ADD CONSTRAINT fk_plugin_scan_report_submission
    FOREIGN KEY (plugin_submission_id) REFERENCES plugin_submission(id) ON DELETE CASCADE;

-- ============ 5. plugin_scan_waiver ============
-- 放行对象是「包名@版本 + 报告指纹」而不是某一行报告：重扫得到相同指纹仍然有效，
-- 内容一变指纹即变，白名单自动失效。撤销放行不删行，写 revoked_*。
CREATE TABLE plugin_scan_waiver (
    id                  BIGSERIAL      PRIMARY KEY,
    package_name        VARCHAR(214)   NOT NULL,
    version             VARCHAR(64)    NOT NULL,
    fingerprint         VARCHAR(128)   NOT NULL,
    first_submission_id BIGINT         NOT NULL REFERENCES plugin_submission(id) ON DELETE CASCADE,
    red_line_codes      JSONB          NOT NULL DEFAULT '[]'::jsonb,
    waived_by           VARCHAR(128)   NOT NULL,
    waived_at           TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    waive_reason        VARCHAR(1000)  NOT NULL,
    revoked_by          VARCHAR(128),
    revoked_at          TIMESTAMPTZ,
    CONSTRAINT uq_plugin_scan_waiver UNIQUE (package_name, version, fingerprint),
    CONSTRAINT ck_plugin_scan_waiver_reason CHECK (length(btrim(waive_reason)) >= 4),
    CONSTRAINT ck_plugin_scan_waiver_revoked CHECK (
        (revoked_by IS NULL AND revoked_at IS NULL)
        OR (revoked_by IS NOT NULL AND revoked_at IS NOT NULL))
);

COMMENT ON TABLE plugin_scan_waiver IS '红线放行白名单（按指纹）。放行/撤销都写审计；内容变化导致指纹变化时旧放行自动不生效';
COMMENT ON COLUMN plugin_scan_waiver.red_line_codes IS '放行时命中的红线 code 快照，供治理侧审核与审计回溯（红线条数不等于主机数）；用户侧本期不展示（PRD v2.20 ②）';
COMMENT ON COLUMN plugin_scan_waiver.first_submission_id IS '首次触发放行的提交，便于从提交视角回溯';

CREATE INDEX idx_plugin_scan_waiver_submission ON plugin_scan_waiver (first_submission_id);

-- ============ 6. plugin_stat_event / plugin_stat_daily ============
CREATE TABLE plugin_stat_event (
    id                  BIGSERIAL      PRIMARY KEY,
    plugin_id           BIGINT         NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    plugin_version_id   BIGINT         REFERENCES plugin_version(id),
    event               VARCHAR(16)    NOT NULL,
    dedup_key           VARCHAR(128)   NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_plugin_stat_event_event CHECK (event IN ('view', 'copy_prompt')),
    CONSTRAINT uq_plugin_stat_event UNIQUE (plugin_id, event, dedup_key)
);

COMMENT ON TABLE plugin_stat_event IS '只保留 view / copy_prompt；download 与「仅收录」概念已删除（不提供站内 tarball 下载接口）';
COMMENT ON COLUMN plugin_stat_event.dedup_key IS 'HMAC(ip_hash + 事件 + UTC 日期) 的十六进制摘要，服务端密钥由配置提供；不含原始 IP';

CREATE INDEX idx_plugin_stat_event_agg ON plugin_stat_event (plugin_id, event, created_at);

CREATE TABLE plugin_stat_daily (
    plugin_id           BIGINT         NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    stat_date           DATE           NOT NULL,
    event               VARCHAR(16)    NOT NULL,
    event_count         BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT pk_plugin_stat_daily PRIMARY KEY (plugin_id, stat_date, event),
    CONSTRAINT ck_plugin_stat_daily_event CHECK (event IN ('view', 'copy_prompt')),
    CONSTRAINT ck_plugin_stat_daily_count CHECK (event_count >= 0)
);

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

-- ============ 9. review_task（既有表：部分唯一索引 + 列注释） ============
-- subject_type 是 VARCHAR(32) 且无 CHECK 约束（见 V1/V50），新增枚举值不需要改表结构。
COMMENT ON COLUMN review_task.subject_type IS
    '审核主题类型：SKILL_VERSION / SKILL_METADATA / SUITE_VERSION / PLUGIN_VERSION（插件市场 v1.0 新增）';

CREATE UNIQUE INDEX uq_review_task_plugin_version_pending
    ON review_task (subject_type, subject_version_id)
    WHERE subject_type = 'PLUGIN_VERSION' AND status = 'PENDING';

-- Plugin scope requests use typed payload columns, never Skill visibility fields.
ALTER TABLE review_task ADD COLUMN plugin_previous_visibility VARCHAR(16),
    ADD COLUMN plugin_requested_visibility VARCHAR(16),
    ADD COLUMN plugin_visibility_scan_report_id BIGINT REFERENCES plugin_scan_report(id);
CREATE UNIQUE INDEX uq_plugin_visibility_pending ON review_task(subject_id)
    WHERE subject_type = 'PLUGIN_VERSION' AND status = 'PENDING' AND plugin_requested_visibility IS NOT NULL;
