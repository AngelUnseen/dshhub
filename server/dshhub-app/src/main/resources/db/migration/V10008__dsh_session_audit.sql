-- ============================================================================
-- 会话审计：DDL 设计稿 v2.1（2026-12-28 修订：删除 origin / parent_session_id 及相关索引，表收缩为 14 列；不自动删除 dsh_session 行，session_received_at 不再用于保留清理）
-- 若需查历史版本口径：v1.5 为 dsh_version → dsh_application_version；列表只列主会话并支持按会话开始时间筛选；保留 FAILED 行。
--
-- 本文件即 Flyway 迁移 V10008__dsh_session_audit.sql，源设计稿见
-- openspec/changes/dsh-session-audit/design/dsh-audit-v1.0-ddl.sql。
--   - 仓库已有 V10000–V10007（插件市场分段）与最高数字 V126，新增走 V10008 避免乱序。
--   - 不修改既有迁移文件；不手改生成脚本。
--
-- 存储原则
--   1. 数据库只存「列表展示、归档定位、token 汇总」所必需的核心字段：
--      归属（user_id）、header 身份、列表展示字段、会话总 token、当前归档指针、提取状态。
--   2. 会话原文 ZIP 只存对象存储（每用户每会话保留最新一份）；不存帧、不存附件清单、
--      不存对话/轨迹投影。
--   3. 其余统计（DSH sessionStats、token 四桶、工具调用数、事件总数、
--      附件缺失、header 细项与 cwd）不落库；查看对话 / 轨迹 / 原始事件 / 附件时
--      服务端拉 ZIP 按需解析并投影。
--
-- v1.5 相对 v1.4 的变化（当时列数仍 16：一列改名 + 查询口径）
--   - dsh_version → dsh_application_version（展示名「DSH 应用版本」；仍取上报头 X-DSH-Client-Version）
--     列表展示会话开始时间（first_turn_start_at），并支持按会话开始时间过滤
--   - 保留 FAILED 行：header 校验通过即入库，正文提取失败仅置 parse_status = 'FAILED'，
--     保留 header 字段与归档包（可下载、可 reparse）；会话开始时间等 header 字段照常展示
--
-- v1.4 相对 v1.3 的变化（仅命名）
--   - 页面 / 功能展示名由「DSH 审计」改为「会话审计」
--   - archive_object_key → session_object_key；archive_received_at → session_received_at
--     （语义不变：当前归档对象键与最近一次归档接收时间）
--   - 表名 dsh_session、接口路径 /api/v1/admin/dsh-sessions、前端路由 /dashboard/dsh-audit、
--     对象键前缀 dsh-audit/ 与迁移文件名均保持不变
--
-- v1.3 相对 v1.2 的列变化（31 → 16 列；v2.1 再删 2 列 → 14 列）
--   - organization_id 与 idx_dsh_session_org_received
--       用户可同时属于多个组织（organization_membership 为多对多），上报请求没有组织上下文，
--       无法确定唯一归属；不预埋组织列，将来按 membership 关系过滤或明确口径后再加。
--   - turn_count / step_count / llm_ms / tool_ms / tool_call_count / failed_tool_call_count
--       列表不再展示规模与工具调用，也不再有统计卡；这些读 ZIP 时由 #4/#5 投影计算。
--   - cwd
--       列表不展示工作区、搜索不按路径匹配；工作区路径需要时从 ZIP header 读取。
--   - uncached_input_tokens / cache_read_tokens / cache_write_tokens / output_tokens / reasoning_tokens
--       五列合并为 total_tokens 一列（会话总 token 消耗）。
--   - archive_sha256 / archive_size_bytes
--       对象键本身含 sha256（dsh-audit/{userId}/{sessionId}/{sha256}.zip），幂等比较对象键即可；
--       归档大小不再展示，需要时对对象存储做元数据查询。
--   保留：
--     · title / dsh_application_version / first_turn_start_at / last_turn_end_at
--     · total_tokens（会话级 token 汇总，按 user_id SUM 即用户 token 消耗）
--     · session_object_key + session_received_at（列表「最近采集」展示/排序）
--
-- 字段口径（对齐 DSH 0.2.2-rc.5 源码与真实样本，详见 dsh-audit-v1.0-design.md §1）
--   header 首行：
--     { type:'session', version:4, id, createdAt, cwd, delegationDepth?, agentPreset?, isSeeded }
--   DSH 没有 durationMs 字段；会话总耗时由 last_turn_end_at - first_turn_start_at 计算（实际对话窗口，
--   first_turn_start_at = 最早 turn/start.time，last_turn_end_at = 最晚 turn/end.time，缺失 turn/end 时回退该轮最后事件时间）。
--   DSH tokenUsage（四桶）：uncachedInputTokens / outputTokens / cacheReadTokens / cacheWriteTokens；
--     totalTokens = 四桶之和（reasoningTokens 是 outputTokens 子集，不重复相加）。
--     入库只存该会话四桶之和 total_tokens；四桶明细与缓存命中率读 ZIP 时投影，不落库。
--   dsh_application_version：采集端上报头 X-DSH-Client-Version（非会话日志字段），展示「DSH 应用版本」。
--   session_object_key / session_received_at：审计自有字段；session_received_at 是最近一次
--     归档成功接收时间（与行更新时间 updated_at 不等价：reparse/状态变化只改 updated_at）。
-- ============================================================================

CREATE TABLE dsh_session (
    id                      BIGSERIAL    PRIMARY KEY,
    user_id                 VARCHAR(128) NOT NULL REFERENCES user_account(id),

    -- 会话身份（来自 header；session_id 须与上报头 X-DSH-Session-Id 一致）
    session_id              VARCHAR(160) NOT NULL,

    -- 列表展示与时间（工作区 cwd 不落库，详情需要时读 ZIP header）
    title                   VARCHAR(1024),             -- 最后一条 session/title；展示名按 title → session_id 回退
    dsh_application_version VARCHAR(64),               -- 采集端上报头 X-DSH-Client-Version（DSH 应用版本）
    first_turn_start_at     TIMESTAMPTZ,               -- 最早 turn/start.time；与 last_turn_end_at 之差即会话总耗时
    last_turn_end_at        TIMESTAMPTZ,               -- 最晚 turn/end.time（缺失时回退该轮最后事件时间）

    -- 会话总 token 消耗（DSH 四桶之和）；按 user_id SUM 即用户 token 消耗
    total_tokens            BIGINT       NOT NULL DEFAULT 0,

    -- 当前归档指针（对象存储里的完整 ZIP；历史版本不保留记录，只保留最新一份）
    -- 对象键格式 dsh-audit/{userId}/{sessionId}/{sha256}.zip，sha256 编码在键内
    session_object_key      VARCHAR(512),
    session_received_at     TIMESTAMPTZ,               -- 最近一次归档接收时间（列表展示 / 排序；不自动清理，行与当前归档长期保留）

    -- 核心字段提取状态（不是全量帧解析状态）
    parse_status            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    parse_error             VARCHAR(512),

    created_at              TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT uk_dsh_session_user_session UNIQUE (user_id, session_id),
    CONSTRAINT chk_dsh_session_parse_status CHECK (parse_status IN ('PENDING', 'PARSED', 'FAILED')),
    CONSTRAINT chk_dsh_session_total_tokens CHECK (total_tokens >= 0),
    CONSTRAINT chk_dsh_session_object_pair CHECK (
        (session_object_key IS NULL AND session_received_at IS NULL)
        OR (session_object_key IS NOT NULL AND session_received_at IS NOT NULL)
    )
);

COMMENT ON TABLE  dsh_session IS '会话审计：只存列表展示、token 汇总与当前归档指针对应的核心字段；对话/轨迹/事件等正文按需从对象存储解析';
COMMENT ON COLUMN dsh_session.session_id IS 'DSH 会话 id（header.id / 目录名），同一用户内唯一';
COMMENT ON COLUMN dsh_session.title IS '最后一条 session/title.title；displayTitle 另按 title → session_id 回退';
COMMENT ON COLUMN dsh_session.dsh_application_version IS '采集端上报的 DSH 应用版本（X-DSH-Client-Version），不是会话日志字段；列表与详情展示';
COMMENT ON COLUMN dsh_session.first_turn_start_at IS '最早 turn/start.time（会话开始时间）；列表展示、倒序排序并支持按会话开始时间筛选；与 last_turn_end_at 之差为会话总耗时（展示时计算，不单独存列）；无轮次会话为空';
COMMENT ON COLUMN dsh_session.last_turn_end_at IS '最晚 turn/end.time；轮次缺少 turn/end 时回退该轮最后一条事件时间；提取失败或无轮次会话可为空';
COMMENT ON COLUMN dsh_session.total_tokens IS '会话总 token 消耗 = DSH 四桶之和（uncachedInput + cacheRead + cacheWrite + output；reasoning 为 output 子集不重复计）；按 user_id SUM 即用户 token 消耗';
COMMENT ON COLUMN dsh_session.session_object_key IS '对象存储键：dsh-audit/{userId}/{sessionId}/{sha256}.zip；同会话只保留最新一份，幂等比较该键';
COMMENT ON COLUMN dsh_session.session_received_at IS '最近一次归档接收时间（列表「最近采集」展示/排序）；仅在收到新归档时更新，reparse/状态变化只改 updated_at；不设定时清理，dsh_session 行不自动删除';
COMMENT ON COLUMN dsh_session.parse_status IS '核心字段提取状态（不是详情读时解析状态）：PENDING 提取中 | PARSED 已提取 | FAILED 提取失败（保留行与归档包，可下载 / reparse）';

-- 列表排序：ORDER BY first_turn_start_at DESC NULLS LAST, id DESC；按会话开始时间筛选时追加 first_turn_start_at 范围条件
CREATE INDEX idx_dsh_session_first_turn
    ON dsh_session (first_turn_start_at DESC NULLS LAST, id DESC);

-- 按用户过滤 + 排序；按用户 SUM(total_tokens) 也走 user_id 前缀
CREATE INDEX idx_dsh_session_user_first_turn
    ON dsh_session (user_id, first_turn_start_at DESC NULLS LAST, id DESC);

-- 待提取 / 失败巡检
CREATE INDEX idx_dsh_session_not_parsed
    ON dsh_session (parse_status)
    WHERE parse_status <> 'PARSED';
