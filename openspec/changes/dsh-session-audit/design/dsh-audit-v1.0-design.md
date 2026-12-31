# 会话审计：原型、接口与数据模型设计 v1.9

- **日期**：2026-12-28（v2.3 修订：按前端实际消费收口读时投影字段——删除 #3 `warnings`、#5 `cumulativeUsage`，不提供 `cwd` / header 细项展示，#5 轨迹不产出 `subtool` 记录类型；#9 附件 `sha256` 与 #6 `schemaAvailable` 前端有消费，保留。v2.2 修订：§7 六项待决问题收口——FAILED 同 sha 不自愈仅手动 `reparse`；仅管理员审计使用、不允许用户自查、不考虑组织隔离；会话内搜索本期不做；读时缓存改为 Guava Cache LRU（最多 20 条 / 30 分钟）；会话 ZIP 存腾讯云 COS，通过实现 `ObjectStorageService` 的 COS 提供方写入；检查器按现行设计且首版不解析 `subtool`；总耗时按墙钟计算。v2.1 修订：删除「子会话」页签与子会话能力——去掉原 #9 子会话目录接口、`subagent/catalog` 投影、`origin / parent_session_id` 列、父子兜底与面包屑切换，详情页仅保留 对话 / 轨迹 / 附件 3 个页签，接口重编号为 12 个（#1–#12 连续编号，本稿各处引用均以此为准）。v1.9 修订：`dsh_session` 行与当前归档对象不设定时清理、不自动删除（去掉 `retention-days` 清理任务）；上报不设应用层归档大小上限，沿用 HTTP 入口上限（Web 入口 `/api/` 的 `client_max_body_size 520M`，K8s Ingress 另受 `proxy-body-size` 约束），解压总量 / 条目上限仅作 zip bomb 防护；补充对象存储写入流程（临时 ZIP → `ObjectStorageService.putObject` → 写库 → 删旧对象）；删除未决项「附件上限」。v1.8 修订：列表会话开始时间由单选下拉改为「快捷项（最近 1 小时 / 今日 / 最近 24 小时 / 最近 7 天）+ 自定义起止时间」选择器；列表新增 3 张统计卡（会话总数 / 用户数 / Token 消耗），随筛选条件动态变化，由 #2 列表接口随页返回 `stats`（不另设 `/stats` 接口）；操作列「查看」去掉箭头，表头行按设计系统重做（40px 高 / 12px 内边距 / 底部分隔线）。v1.7：列表用户下拉支持多选与搜索、`userId` 可多值；工具栏「刷新」改为「查询」并增加「重置」；去掉列表页页头说明与列表统计/说明文案；详情页将 `sessionId` 与所属用户并入元信息卡（单行 7 格），去掉头部副标题。v1.6：详情页去掉解释性说明文案；元信息卡去掉「归档对象」「关联」及口径注释；页签提示、对话脱敏提示条、子会话目录来源说明、附件说明、事件分页说明与检查器口径脚注一并移除。v1.5：列表加会话开始时间与按会话开始时间筛选、去掉子会话开关（只列主会话）、`dsh_version` → `dsh_application_version`、保留 FAILED 行）
- **状态**：Draft（仅设计，未落代码与迁移）
- **范围**：DSHHub 控制台新增独立「会话审计」页面；归档上报与只读查询接口；PostgreSQL DDL。
- **依据**：`dsh-package-tool/design/会话记录采集方案.md`、`verify/session-collection/REPORT.md`，以及 DSH `0.2.2-rc.5` 包源码（`dsh-session`、`dsh-session-stats`、`dsh-subagent`、`dsh-client-ui-subagent`、`dsh-client-ui-chat`、`dsh-client-ui-trajectory`、`dsh-client-ui-conversation`、`dsh-session-log-export`、`dsh-token-meter`）和本机真实样本核对结果。
- **交付物**：
  - 交互原型：[`dsh-audit-v1.0-prototype.html`](./dsh-audit-v1.0-prototype.html)
  - DDL：[`dsh-audit-v1.0-ddl.sql`](./dsh-audit-v1.0-ddl.sql)（落地命名为 `V10008__dsh_session_audit.sql`）

---

## 1. 先看 DSH 自己怎么处理

### 1.1 数据本体：一份追加日志 + 会话 header

`session.v4.jsonl` = 首行 header + 每行一个事件 `{ type, seq, time, data }`。DSH 不在磁盘上另存「对话表 / 轨迹表 / 统计表」——**对话、轨迹、统计、子智能体目录都是对同一份事件日志做折叠（fold）得到的内存投影**。实测最大样本 3,768 行中，真正与对话相关的只有约 1,300 行，其余是 `approval/*`、`job/*`、`todo/write`、`workspace/changes` 等生命周期事件。

| header 字段（`SessionHeader`，源码 `dsh-session/src/types.ts`） | 含义 / 注意 |
| --- | --- |
| `version: 4`、`id` | 格式版本；会话 ID（字符串） |
| `createdAt`（epoch ms）、`cwd` | 创建时间；工作区目录（**header 没有 workspace 名称**，展示名由 cwd basename 派生） |
| `isSeeded`、`delegationDepth?`、`agentPreset?` | 是否含 fork 继承前缀；委派深度（顶层无 / 子 = 父 + 1）；智能体预设 |

| 事件 | 关键字段（源码 + 样本核实） | 说明 |
| --- | --- | --- |
| `turn/start` / `turn/end` | `{turn}` / `{turn, reason}`；`reason.kind = completed \| aborted \| error` | 轮次边界 |
| `step/start` / `step/end` | `{turn, step}` | 步骤 = 一次模型调用 + 它请求的工具执行；**`step/end` 是步骤生命周期权威**，完成 / 失败 / 取消各落一条 |
| `user/message` | `UserMessage {role, content[], source, id}`；`source.kind === 'user'` 是真人输入，其他 kind 是注入上下文 | 触发消息 / 上下文 |
| `assistant/message` | `{turn, step, message:{role, content[], source:{provider, model}}, stream, usage?, interrupted?}` | `content[]` 为 `reasoning` / `text` / `tool-call`；`tool-call.arguments` 是原始 JSON 字符串 |
| `assistant/attempt` | `{turn, step, stream}` | 失败的模型尝试；`stream` 的首 token 时间用于 TTFT |
| `tool/call` | `{turn, step, callId, name, arguments}` | 工具声明；`arguments` 为 JSON 字符串 |
| `tool/result` | `{turn, step, message: ToolResultMessage, error?: {name, code, reason}, meta?}`；`message.source.callId`、`message.isError`、`message.content[]` | 按 `callId` 配对；失败取 `isError` 或 `error` |
| `session/title` | `{title, messageSeqs, source}` | **取最后一条**（DSH `foldTitle` 用 `findLast`） |
| `request/header`、`context`、`system/message`、`compaction/*` | 请求配置（provider / model / 系统提示词 / 工具定义）、注入上下文、压缩标记 | 轨迹中的系统 / 上下文 / 压缩记录 |

关键事实：

- **没有 `durationMs` 字段**。耗时全部由 `event.time`（epoch ms）与 `assistant/attempt.stream` 推导：模型耗时 = `step/start.time → assistant/message.time`；首 token 延迟 = 首个非空 delta（`time0 + dt[]`）；解码耗时 = 首 token → `assistant/message`；工具耗时 = `tool/result.time - tool/call.time`（按 `callId` 配对）。
- `usage` 挂在 `assistant/message.data.usage`：`{inputTokens, outputTokens, totalTokens?, cacheReadTokens?, cacheWriteTokens?, reasoningTokens?}`。`reasoningTokens` 是 `outputTokens` 的子集。
- **会话级 token 用量**用四桶：`uncachedInputTokens / outputTokens / cacheReadTokens / cacheWriteTokens`（`totalTokens` = 四桶之和）。当 `inputTokens` 为总 prompt 输入时：`uncachedInputTokens = inputTokens - cacheReadTokens - cacheWriteTokens`。
- 会话展示名 `displayTitle` 回退顺序：`title` → cwd 的 basename → `sessionId`（DSH 口径）。本设计库内不存 `cwd`，列表回退为 `title` → `sessionId`。
- 大量未知 / 新增事件类型是常态（DSH 用 `ignorable` 兼容），读侧必须「未知类型透传」，不因未知事件失败。

### 1.2 DSH 的四个投影（都在读取时折叠，不落库）

| DSH 投影 / 视图 | 折叠口径与结构 | 我们页面复用的部分 |
| --- | --- | --- |
| `sessionStats`（`dsh-session-stats`） | `turns` = 含至少一个 `step/end` 的不同轮次；`steps` = `step/end` 数；`llmMs` = 组装出消息的 step 的 `step/start → assistant/message`；`toolMs` = 配对工具耗时；`ttftMs / ttftSteps` = `assistant/attempt.stream` 首 token 延迟（只计有首 token 的 step）；`decodeMs / decodeTokens` = 首 token → 消息（只计上报 `outputTokens` 的 step） | 对话统计胶囊 / 会话统计面板、轨迹账本、详情「对话规模」读时展示；库内仅 `total_tokens` 入库，完整 stats 不落库 |
| 对话（`dsh-client-ui-chat`） | 轮次流 + 轮次导航；每轮：触发节点（`收到执行请求` / `子任务状态更新` / `目标` / 定时任务等，按 `source.kind`）→ 「已完成，用时 X」**过程折叠**（内部是按动作聚合的摘要：分析了请求、读取文件、搜索代码、执行命令、协调子智能体…）→ 助手回复（Markdown + 折叠思考 + 工具调用块）→ **轮尾用量胶囊**（点击展开「本轮用量」：模型路由、缓存命中、未缓存输入 / 缓存读 / 缓存写 / 输出 / 推理） | 详情「对话」页签（结构照 DSH，视觉用 DSHHub） |
| 轨迹（`dsh-client-ui-trajectory`） | 工具栏（实际时长 / 等宽、全部展开 / 收起、搜索轨迹）+ 概览时间线（Chrome-Network 风格，点选聚焦）+ 轮次账本表格：记录类型 `system / user / context / compacted / assistant / tool / subtool`，含轮次、步骤、请求序号、状态、输入 / 输出 / 思考 / 耗时 / 模型 / 工具；检查器按记录类型提供多页签（概述、输出 / 参数、结果、用量、计时、系统提示词、工具、选项、原始） | 详情「轨迹」页签 |

另有 `turnOutline` 投影（`turn/start` 的 seq + 首条真人提问预览 + 最终回复预览），对应对话页签的「轮次导航」。

### 1.3 本版修正（相对 v1.0）

1. **字段口径**：删除无来源的 `workspace_name`；v1.3 起库内只存会话总 token `total_tokens`（DSH 四桶之和），四桶、推理与缓存命中率读时投影。
2. **视图对齐**：对话页签按 DSH chat 的「统计胶囊 + 轮次（触发 / 过程折叠 / 助手消息 / 轮尾用量） + 轮次导航」重做；轨迹页签按 DSH trajectory 的「工具栏 + 概览时间线 + 轮次账本 + 多页签检查器」重做。保留审计增强：只读、附件、脱敏标注、下载归档。
3. **存储原则不变**：库内只存核心摘要 + 当前归档指针；原文在对象存储，读时解析。
4. **列收敛（v1.3）**：库内只留 **16 列**——归属、header 身份、列表展示（`title / dsh_application_version / session_received_at`）、时间（`first_turn_start_at / last_turn_end_at`，总耗时 = 两者之差）、会话总 token（`total_tokens`，四桶之和）、归档指针（`session_object_key / session_received_at`）、提取状态。去掉：`organization_id`（用户可多组织、上报无组织上下文）、`cwd`（列表不展示工作区、搜索不按路径）、规模与工具计数、`archive_sha256`（编码在对象键里）、`archive_size_bytes`、token 四桶（只留总量）；DSH stats、TTFT、解码耗时、事件总数、附件缺失读 ZIP 时投影。

---

## 2. 存储原则

| 放哪 | 存什么 | 不存什么 |
| --- | --- | --- |
| PostgreSQL `dsh_session`（单表，14 列） | 归属（`user_id`）、header 身份（`session_id`）、列表展示（`title` / `dsh_application_version` / `session_received_at`）、实际对话窗口（`first_turn_start_at` / `last_turn_end_at`）、会话总 token（`total_tokens`）、当前归档指针（`session_object_key` / `session_received_at`）、提取状态（`parse_status` / `parse_error` / `created_at` / `updated_at`） | 帧、payload、对话、轨迹、`cwd`、`sessionStats`、token 四桶、工具计数、附件清单、历史归档回执、组织归属 |
| 对象存储（腾讯云 COS） | `dsh-audit/{userId}/{sessionId}/{sha256}.zip`（每会话只留最新一份；附件就在 ZIP 内），经 `ObjectStorageService` 端口写入 COS 实现（`dshhub-storage` 新增 `CosStorageService` 实现该接口，基于 COS S3 兼容端点复用 `S3StorageService` 的暂存重放写入，不绕过抽象直连 COS SDK；开发/测试可切换 local） | 数据库记录 |
| 读时（不落盘） | 从 ZIP 解析出的对话 / 轨迹 / 记录详情 / 事件列表 / 事件详情 / 附件清单 / 附件字节 | — |

**为什么这样取舍**

- 典型会话 6.7 MB 明文 / 3,768 行（ZIP 约 0.88 MB）；单用户 39 个会话。摘要每会话约几百字节，帧落库会放大 3–4 个数量级。
- 格式仍在演进（v0→v4 迁移链、未知事件）；摘要字段是稳定子集，投影规则升级只需改代码，必要时 `reparse` 重算摘要，无需数据迁移。
- 读开销可控：拉 0.9 MB ZIP + 解析 3,768 行 + 折叠，预计几十到百毫秒级；按 `session_object_key` 用 Guava Cache 做 LRU 缓存（`maximumSize(20)`、`expireAfterWrite(30, MINUTES)`），并按节点限制解析并发。
- 代价：对象存储不可用时列表仍可看、正文页签返回 503 可重试；比把原文全量落库更符合隐私与成本边界。

---

## 3. 接口设计

统一约定：前缀 `/api/v1`；JSON 统一信封 `{ code, msg, data, timestamp, requestId }`；分页 `page`（从 0 起）+ `size`，返回 `{ items, total, page, size }`；时间为 ISO-8601 UTC（毫秒精度）；用户标识为字符串；二进制响应不套信封。新 DTO 走 OpenAPI 生成，前端只用生成类型。

权限：上报接口需登录会话 + CSRF（`X-XSRF-TOKEN`）；查询与下载要求 `AUDITOR` 或 `SUPER_ADMIN`，**不允许普通用户查看自己的会话**（用户在本地客户端可直接查看）；`reparse` 与轨迹记录里的敏感项仅 `SUPER_ADMIN` 可重算。**两类接口都不对 API Token 开放**（在 `RouteSecurityPolicyRegistry` 的 token 不可达声明中登记）。

### 3.1 接口清单（12 个）

| # | 方法 & 路径 | 输入 | 输出 | 职责 |
| --- | --- | --- | --- | --- |
| 1 | `POST /api/v1/dsh/sessions/archive` | 头：`Content-Type: application/zip`、`X-DSH-Session-Id`、`X-DSH-Content-Sha256`，可选 `X-DSH-Client-Version`；体：ZIP；Cookie + `X-XSRF-TOKEN` | `{ id, sessionId, sha256, duplicate, parseStatus, receivedAt }` | **归档上报**。按 HTTP 入口上限流式接收（不设应用层大小上限）→ 边收边算 SHA → 打开 ZIP 校验 `session.v4.jsonl` 首行 header→ 一次流式折叠核心字段（§3.3）→ ZIP 经 `ObjectStorageService` 写入对象存储 → 按 `(user_id, session_id)` upsert 单行。新对象键与当前 `session_object_key` 相同返回 `duplicate:true`，不重写 |
| 2 | `GET /api/v1/admin/dsh-sessions` | `q`（标题 / sessionId）、`userId`（可重复多值，对应列表用户多选，按 `user_id IN (...)` 过滤）、`parseStatus`、`sessionStartFrom`、`sessionStartTo`（按 `first_turn_start_at` 会话开始时间过滤，ISO-8601，闭区间，未传的一端不限；页面快捷项「最近 1 小时 / 今日 / 最近 24 小时 / 最近 7 天」与自定义起止时间都由前端换算成这两个参数）、`page`、`size` | `DshSessionListResponse`：`{ items: DshSessionSummary[], total, page, size, stats: DshSessionListStats }`（`DshSessionListStats = { sessionCount, userCount, totalTokens }`） | **列表**。只查 `dsh_session`；按 `first_turn_start_at DESC NULLS LAST, id DESC`；不访问对象存储；用户下拉支持多选与按姓名 / 用户 ID 搜索；**同一组 WHERE 条件聚合全部命中行（不只当前页）得到 `stats`**：`sessionCount = COUNT(*)`（与 `total` 同值）、`userCount = COUNT(DISTINCT user_id)`、`totalTokens = COALESCE(SUM(total_tokens), 0)`，供列表 3 张统计卡使用；页面渲染 7 列：会话（`displayTitle` + `sessionId`）、用户、DSH 应用版本、会话开始时间、最近采集、状态、操作 |
| 3 | `GET /api/v1/admin/dsh-sessions/{id}` | 路径 `id` | `DshSessionDetail`：`DshSessionSummary` + `firstTurnStartAt / lastTurnEndAt / durationMs / totalTokens / sessionObjectKey` + `archiveAvailable` | **详情头部 / 元信息卡**。只读库，不读 ZIP；每次打开写一条 `VIEW_DSH_SESSION` |
| 4 | `GET /api/v1/admin/dsh-sessions/{id}/conversation` | `fromTurn`、`turnLimit`（默认 20，上限 50） | `{ stats, usage, totalTurns, fromTurn, turnLimit, hasMore, turns: DshTurnView[] }` | **对话页签**。拉 ZIP → 按 DSH chat 口径折叠轮次 / 触发 / 过程摘要 / 助手消息 / 轮尾用量（`stats` 为完整 sessionStats；`usage` 为四桶 + 推理；均为读时投影，含 TTFT / 解码耗时）→ 脱敏 |
| 5 | `GET /api/v1/admin/dsh-sessions/{id}/trajectory` | `fromTurn`、`turnLimit`（默认 20，上限 50） | `{ stats, usage, totalTurns, fromTurn, turnLimit, hasMore, turns: [{ turn, startedAt, endedAt, durationMs, records: DshTrajectoryRecord[] }] }` | **轨迹页签**。拉 ZIP → 按 §3.4 生成轨迹账本（含请求序号、模型、用量、耗时、工具配对；`stats` 同 #4）→ 脱敏 |
| 6 | `GET /api/v1/admin/dsh-sessions/{id}/trajectory/records/{recordId}` | `recordId`（来自 #5） | `DshTrajectoryRecordDetail`：该记录的检查器数据（概述 / 输出 / 参数 / 结果 / 用量 / 计时 / 系统提示词 / 工具 / 选项 / 原始脱敏 JSON） | **轨迹记录检查器**。按记录取对应事件与请求级信息（系统提示词、工具定义）；`options` 未捕获时返回 `recorded:false` |
| 7 | `GET /api/v1/admin/dsh-sessions/{id}/events` | `page`、`size`（默认 50，上限 200）、`type`（可选，精确匹配事件类型） | `PageResponse<DshEventItem>`：`seq`、`type`、`time`、`lane`（USER\|MODEL\|TOOL\|SYSTEM）、`turn`、`step`、`summary` | **原始事件列表**。拉 ZIP → 按 `seq` 排序 + 类型筛选 + 分页；只返回脱敏摘要 |
| 8 | `GET /api/v1/admin/dsh-sessions/{id}/events/{seq}` | 路径 `seq` | `{ seq, type, time, lane, turn, step, redacted:true, payload }` | **单帧详情**（JSON 查看器）。未知类型原样透传（脱敏后） |
| 9 | `GET /api/v1/admin/dsh-sessions/{id}/attachments` | `page`、`size` | `{ items: [{ entryPath, kind, fileName, mediaType, sizeBytes, sha256 }], attachmentsMissing, total, page, size }` | **附件页签**。只读 ZIP 中央目录（不解压正文）：`media/` → MEDIA、`files/` → FILE、`attachments-missing.txt` → 缺失标记 |
| 10 | `GET /api/v1/admin/dsh-sessions/{id}/attachments/download?entryPath=…` | `entryPath`（来自 #9，白名单 + 路径校验） | 附件原始字节；`Content-Type` 白名单、`X-Content-Type-Options: nosniff`、`Content-Disposition: attachment` | **附件下载**。从 ZIP 流式抽出条目；写 `DOWNLOAD_DSH_SESSION_ATTACHMENT` |
| 11 | `GET /api/v1/admin/dsh-sessions/{id}/archive` | 无 | `application/zip` 流；`Content-Disposition: attachment; filename="dsh-session-<安全化 sessionId>.zip"` | **归档包下载**。代理对象存储；写 `DOWNLOAD_DSH_SESSION_ARCHIVE`；归档对象不存在返回 404 |
| 12 | `POST /api/v1/admin/dsh-sessions/{id}/reparse` | 无 | `{ id, parseStatus, totalTokens }` | **重算核心字段**（仅 `SUPER_ADMIN`）。重读 ZIP 重新折叠 #1 摘要列（`title / dsh_application_version / first_turn_start_at / last_turn_end_at / total_tokens`）；用于提取规则升级或 `FAILED` 重试；写 `REPARSE_DSH_SESSION` |

审计动作统一 `resourceType = DSH_SESSION`，`resourceId = dsh_session.id`，`detail_json` 记 `sessionId`、`userId`、`sha256`、`entryPath` 等。页签内读取（#4–#9）不逐次写日志，打开详情（#3）记一次；下载附件 / 归档与重算单独记。

### 3.2 关键返回结构（字段对齐 DSH）

**`DshSessionSummary`**（列表；只来自 `dsh_session`，不读 ZIP）

```
id, sessionId, title, displayTitle,
dshApplicationVersion, firstTurnStartAt, sessionReceivedAt, parseStatus, parseError
```

**`DshSessionListResponse` / `DshSessionListStats`**（#2 列表返回，沿用仓库 `AdminNamespaceListResponse` 的列表 + `stats` 约定）

```
{ items: DshSessionSummary[], total, page, size,
  stats: { sessionCount, userCount, totalTokens } }
```

`stats` 与 `total` 使用同一组过滤条件（查询条件），覆盖全部命中行而非当前页；`totalTokens` 为命中会话 `total_tokens` 之和（FAILED 行记 0）；无命中时三项均为 0。

**`DshSessionDetail`**：`DshSessionSummary` 全部字段 + `lastTurnEndAt, durationMs`（= `lastTurnEndAt - firstTurnStartAt`，会话总耗时）+ `totalTokens`（会话总 token）+ `sessionObjectKey` + `archiveAvailable: boolean`。库内不存 `cwd`、`sessionStats`、token 四桶、工具计数；对话规模 / 模型与工具耗时 / 工具调用、token 四桶与缓存命中由 #4 / #5 读取 ZIP 时投影返回，附件数由 #9 加载；不提供工作区（header.cwd）与 header 细项的展示接口。

**`DshTurnView`**（对话）

```
turn, startedAt, endedAt, durationMs, endReason: 'completed' | 'aborted' | 'error' | string,
trigger: { kind: 'user' | 'subagent' | 'goal' | 'schedule' | 'job' | 'webhook' | 'plugin' | 'other',
           label, sourceKind, seq, time, text },
userMessage: { seq, time, text, attachments?: [{ name, mediaType, sizeBytes }] } | null,
process: { items: [{ kind, label, count, status?: 'OK' | 'FAILED', target?, durationMs? }], durationMs },
assistantMessages: [{
  seq, time, step, status: 'completed' | 'interrupted', model: { provider, model },
  durationMs?, ttftMs?, decodeMs?, usage: DshUsage,
  content: [ { kind: 'reasoning' | 'text', text }
           | { kind: 'tool-call', callId, name, arguments, status?: 'OK' | 'FAILED',
               durationMs?, resultPreview?, resultSeq?, error? } ]
}],
usage: DshUsage, routes: [{ provider, model }], cacheHitPercent?: number
```

`process.items[].kind` 取自 DSH `stepProcess`：`thinking / read / readImage / write / edit / search / commands / code / webSearch / webFetch / subagents / plan / questions / tools`；`label` 用 DSH 中文文案（如「已完成分析」「已读取文件」「已搜索代码」「执行了命令」）。

**`DshTrajectoryRecord`**（轨迹账本）

```
id, type: 'system' | 'user' | 'context' | 'compacted' | 'assistant' | 'tool',
turn, step, requestNumber | null, status: 'completed' | 'failed' | 'running',
label, preview, startedAt?, durationMs?, ttftMs?, decodeMs?,
messageSource?: object, // 用户和上下文记录的脱敏来源，与消息正文分开
argumentsPreview?: string, resultPreview?: string, // 工具参数和结果分别投影
usage?: DshUsage, model?: { provider, model },
tool?: { name, callId, target, isError },
frameSeqs: number[]     // 保留来源帧编号用于追溯
```

`DshTrajectoryRecordDetail`（#6）：`{ record, assistant?: { reasoning, text, toolCalls }, toolCall?: { arguments, schemaAvailable, result, error }, systemPrompt?: { text, tools }, options: { recorded: boolean, value? }, raw: { seq, type, time, payload } }`。

### 3.3 上报处理（#1）要点

1. 校验 `Content-Type`（否则 415，由 Spring 默认返回，不设专项文案）。**不设应用层归档大小上限**，沿用当前 HTTP 入口的请求体限制：Web 容器 nginx 对 `/api/` 的 `client_max_body_size 520M`（server 级 100M 不适用于 `/api/`）；本接口是 `application/zip` 原始流，不走 Spring multipart 的 `max-file-size` / `max-request-size`；K8s Ingress 接入时另受 `proxy-body-size` 约束。超限由入口直接返回 413，不做后端专项异常映射。
2. 流式落本地临时文件（请求结束即删）并同时算 SHA-256，与 `X-DSH-Content-Sha256` 不一致 → 400；该临时文件即后续 ZIP 校验、核心字段提取与对象存储写入的可重放来源，不把整包读入内存。
3. `ZipFile` 打开：必须存在根目录 `session.v4.jsonl`（缺失或结构非法 → 422）；解压总量 / 单条目 / 条目数上限**只作 zip bomb 防护，不是归档大小策略**（默认解压总量 4 GiB、单条目 1 GiB，按入口上限与正常膨胀比配置；触发按非法归档 422 处理）。
4. 读首行 header（上限 64 KiB）：`type='session'`、`version ∈ 支持集合`（当前 4）、`id == X-DSH-Session-Id`（否则 422）。
5. 一次流式扫描其余行，只累计核心字段并丢弃正文：
   - 最新 `session/title`（`displayTitle` 回退 `title → sessionId`）与 `first_turn_start_at / last_turn_end_at`（最早 `turn/start.time` / 最晚 `turn/end.time`，缺失 `turn/end` 时回退该轮最后一条事件时间）；
   - 会话总 token：对 `assistant/message.data.usage` 按四桶求和 `totalTokens = uncachedInput + cacheRead + cacheWrite + output`（`uncachedInput = inputTokens - cacheRead - cacheWrite`；`reasoning` 为 output 子集，不重复相加），只存合计 `total_tokens`；
   - 单行 JSON 损坏静默跳过；首行之后整体不可解析 → `FAILED`：**保留该行与归档包**，header 字段（`session_id / dsh_application_version`）、归档指针与 `parse_error` 照常入库；`title / first_turn_start_at / last_turn_end_at / total_tokens` 不可信（缺失或部分值按缺失处理，`total_tokens` 记 0 并在页面显示「—」）。详情页对 FAILED 行的元信息卡照常展示会话 ID、所属用户、DSH 应用版本、会话时间、最近采集并展示失败原因（归档对象键不在页面展示）；对话 / 轨迹 / 附件显示失败占位；超管可用 #12 reparse。
6. **对象存储写入（腾讯云 COS）**：临时 ZIP 文件以流式调用 `ObjectStorageService.putObject(key, inputStream, size, "application/zip")`；对象键 `dsh-audit/{userId}/{sessionId}/{sha256}.zip`（`userId` 取当前登录用户 id；`sessionId` 做白名单校验 `[A-Za-z0-9._-]`，非法 400；`sha256` 为小写 hex 摘要）。会话 ZIP 存腾讯云 COS，由 `dshhub-storage` 新增实现 `ObjectStorageService` 接口的 COS 提供方（`CosStorageService`，`dshhub.storage.provider=cos` 装配，经 COS S3 兼容端点复用 `S3StorageService`，不绕过抽象直连 COS SDK）：写入前先落一份可重放暂存文件，再带 `contentLength` 与 `contentType` 单次 PUT 到 COS（不分片）；本地开发 / 测试可切换 `LocalFileStorageService`（`provider=local`），原子写入 `STORAGE_BASE_PATH` 下同名路径。写入失败 → 503 `error.dshSession.archiveUnavailable`，库内行与旧对象均不变。
7. **幂等与入库**：`(user_id, session_id)` 行锁；新对象键与当前 `session_object_key` 相同 → 不重写对象、不更新行，返回 `duplicate:true`（`FAILED` 同键也不自愈，走 #12）；不同 → 先写新对象成功，再覆盖 `title / dsh_application_version / first_turn_start_at / last_turn_end_at / total_tokens / session_object_key / session_received_at / parse_status` 与 `parse_error`，提交后删旧对象；DB 写入失败时尽力删除刚写入的新对象并保留旧指针，不留悬空引用。
8. `dsh_application_version` 取上报头 `X-DSH-Client-Version`（可空，展示为「DSH 应用版本」）；不要求与会话日志相关。


### 3.4 读时投影（#4–#9）规则

- **入口**：`DshArchiveReader` 按 `session_object_key` 取 ZIP；`DshSessionProjector` 解析事件并投影；`DshAuditRedactor` 对返回文本脱敏（Bearer / Authorization / Cookie / `password|secret|token|api_key` 赋值 → `••••••`，规则可配）。原文始终只在对象存储 ZIP 与下载响应中。
- **缓存**：按 `session_object_key` 的 Guava Cache LRU（解析后的不可变事件列表 + 投影索引），`maximumSize(20)`、`expireAfterWrite(Duration.ofMinutes(30))`；归档替换或对象被删除时 `invalidate(key)` 失效。
- **对话投影**：按 `turn/start`…`turn/end` 分轮；`trigger` 取该轮首条 `user/message` 的 `source.kind`（`user` → 「收到执行请求」，其他按类型映射 DSH 触发文案）；`process` 按每个 step 的 `reasoning`（→ `已完成分析`）与工具种类聚合（`read_file` → `已读取文件`，`grep` → `已搜索代码`，`bash` → `执行了命令`…）；`assistantMessages` 保留每个 `assistant/message` 的 `content[]` 顺序，`tool-call` 按 `callId` 内联配对 `tool/result` 的 `status / durationMs / resultPreview / error`；`usage` 为该轮各次 `assistant/message.usage` 四桶求和，`routes` 去重，`cacheHitPercent = cacheRead / (uncached + cacheRead + cacheWrite)`。
- **轨迹投影**：记录类型 `system`（首次请求的 `request/header` 系统提示词 + 工具定义）、`user`（`user/message` 且 `source.kind === 'user'`，即本轮的对话触发消息）、`context`（其余 `source.kind` 的注入消息，含 `subagent-settled` 子智能体完成通知）、`compacted`（`compaction/*`）、`assistant`（`assistant/message`，附请求序号、模型、用量、`ttft/decode`）、`tool`（配对工具调用）；首版不解析 `subtool` 嵌套调用；轮次内顺序 = 事件顺序；`requestNumber` 为按出现顺序的模型请求编号（工具记录沿用所属请求号）；未捕获的请求选项标 `recorded:false`，不编造默认值。
- **统计口径**：严格按 §1.2 `sessionStats`；`turns` 不是 `turn/start` 计数；`steps` 是 `step/end` 计数；`llmMs` 只计组装出消息的 step；`toolMs` 只计成功配对；未记录耗时 / 用量的字段展示「未记录 / —」，不补 0 之外的假值（汇总默认 0 时也不显示成「0 毫秒」）。库内只持久化 `total_tokens`（会话级四桶之和）；**完整 sessionStats（含 `ttftMs / ttftSteps / decodeMs / decodeTokens`）、token 四桶与缓存命中率均由 #4 / #5 每次从 ZIP 投影**，不落库；对话 / 轨迹里的 `totalTokens` 为读时四桶之和，详情页的 `totalTokens` 来自 `total_tokens` 列。
- **失败语义**：对象不存在 → 404；对象存储不可用 / 超时 → 503 可重试；ZIP 损坏或日志整体不可解析 → 422 `error.dshSession.parseFailed`，前端保留下载入口。读时失败**不改变** `parse_status`。
- **保护**：单次解析超时（默认 5 秒）、节点级并发信号量、按用户读接口限流（429）。

### 3.5 错误码

| HTTP | 场景 | 文案 key |
| --- | --- | --- |
| 400 | 缺头 / 头非法 / SHA 不一致 / 分页参数非法 | `error.dshArchive.invalidRequest`、`error.dshArchive.sha256Mismatch` |
| 401 | 未登录 | `error.auth.required` |
| 403 | 非 `AUDITOR` / `SUPER_ADMIN` 或非超管调 `reparse` | `error.dshAudit.forbidden` |
| 404 | 会话 / 事件 `seq` / 轨迹记录 / 附件条目 / 归档对象不存在 | `error.dshSession.notFound`、`error.dshSession.archiveUnavailable` |
| 409 | 归档对象不存在（对象存储中缺失）无法重算 | `error.dshSession.archiveUnavailable` |
| 413 | 请求体超过 HTTP 入口上限 | 入口直接返回，无后端专项文案 |
| 415 | 非 `application/zip` | Spring 默认 415，无专项文案 |
| 422 | ZIP 结构非法（含解压防炸弹超限）、缺 `session.v4.jsonl`、header 版本不支持或 id 不一致 | `error.dshArchive.invalidArchive` |
| 429 | 限流 | `error.rateLimit.exceeded` |
| 503 | 对象存储不可用 / 解析超时 / 并发占满 | `error.dshSession.archiveUnavailable` |
| 500 | 其他服务端异常 | `error.internal` |

---

## 4. 数据库设计

### 4.1 一张表

完整 DDL 见 [`dsh-audit-v1.0-ddl.sql`](./dsh-audit-v1.0-ddl.sql)（落地改名 `V10008__dsh_session_audit.sql`）。`dsh_session`：一行 = 一个用户的一个 DSH 会话 = header 身份 + 列表展示字段 + 会话总 token + 当前归档指针。共 14 列。**没有** `dsh_session_frame`、`dsh_session_artifact`、归档历史表。

| 列组 | 列 |
| --- | --- |
| 归属 | `id`、`user_id`（不存 `organization_id`：用户可多组织、上报无组织上下文） |
| header 身份 | `session_id`；唯一键 `(user_id, session_id)` |
| 列表展示与时间 | `title`、`dsh_application_version`（上报头，展示「DSH 应用版本」）、`first_turn_start_at`（列表展示 + 倒序排序 + 按会话开始时间筛选）、`last_turn_end_at`（与 `first_turn_start_at` 之差 = 会话总耗时，展示时计算）；不存 `cwd` |
| Token | `total_tokens`（会话总 token = DSH 四桶之和；按 `user_id` SUM 即用户 token 消耗） |
| 当前归档 | `session_object_key`（含 sha256）、`session_received_at`（成对约束） |
| 状态 | `parse_status`（`PENDING`/`PARSED`/`FAILED`，仅表示核心字段提取）、`parse_error`、`created_at`、`updated_at` |

索引：`idx_dsh_session_received (session_received_at DESC, id DESC)`（默认列表）；`idx_dsh_session_user_received (user_id, session_received_at DESC, id DESC)`（用户筛选 + `SUM(total_tokens)`）；`idx_dsh_session_not_parsed (parse_status) WHERE parse_status <> 'PARSED'`。无组织索引。

### 4.2 取舍

| 决策 | 理由 |
| --- | --- |
| 只存核心摘要，不存帧 | 单会话 6.7 MB 原文，帧落库放大千倍；DSH 自身也不存派生表 |
| 原文只在对象存储（ZIP，每会话一份） | 归档是唯一事实来源；附件与子目录都在 ZIP / 日志内；替换即删旧对象 |
| 无归档历史表 | 采集端只上报最新一份；同内容幂等由对象键（`dsh-audit/{userId}/{sessionId}/{sha256}.zip`）判定；历史回执价值低 |
| token 只存会话总量 `total_tokens` | 需求是会话总 token 与按用户 token 消耗统计，`SUM(total_tokens)` 即可；四桶、推理与缓存命中率在对话 / 轨迹页签订阅 ZIP 时投影，不落库 |
| 总耗时存起止时间，不冗余存 `duration_ms` | 会话总耗时 = `last_turn_end_at - first_turn_start_at`；保留起止时间还能按会话发生时间筛选与展示 |
| 不存 `cwd` | 列表不展示工作区、搜索不按路径匹配；不提供工作区展示，`displayTitle` 回退改为 `title → sessionId` |
| 不存规模 / 工具计数 | 列表不展示规模列与工具计数，这些值不为落库而存；v1.8 的列表统计卡只用存量列聚合（`COUNT(*)` / `COUNT(DISTINCT user_id)` / `SUM(total_tokens)`），随 #2 的 `stats` 返回，不额外落库也不增设 `/stats` 接口；对话规模等仍在打开对话 / 轨迹页签读 ZIP 时投影 |
| 不存 `organization_id` | 当前为内部团队使用，不考虑组织级隔离；且用户与组织是多对多（`organization_membership`）、上报请求无组织上下文，不预埋组织列，将来如有需要另行设计 |
| 归档只存对象键 + 接收时间 | sha256 已编码在对象键内，幂等比较对象键；归档大小不再展示，需要时查对象存储元数据 |
| 保留 FAILED 行 | header 校验通过即入库；正文提取失败仅置 `FAILED` 并保留 header 字段与归档包，列表状态列可见、可下载排查、可 `reparse`，不因提取失败丢弃归档 |
| 精确保留 `session_received_at` 与 `updated_at` | `session_received_at` 表示最近一次归档成功接收（排序 / 展示「最近采集」），reparse 与状态变化只改 `updated_at`，两者不等价 |
| 不自动删除 `dsh_session` 行 | 审计数据长期保留；不设定时清理与级联删除任务，归档被新版本替换时只删旧对象；如后续需要淘汰另立策略 |
| 详情专属统计不落库 | TTFT / 解码耗时（#4、#5 读 ZIP 投影）、事件总数（#7）、附件缺失（#9）只在查看时计算，避免口径升级反复 reparse |
| 枚举加 `CHECK`（`parse_status`） | 业务词表稳定；`frame_type` 这类演进词表不入库 |
| 全部时间 `TIMESTAMPTZ` | 与近期迁移一致，展示按浏览器时区 |

### 4.3 保留策略

- `dsh_session` 行与当前归档对象**不设定时清理、不自动删除**（不提供 `retention-days` 任务）；数据长期保留，若后续需要归档淘汰另行设计。
- 归档被新版本替换：新对象写入并提交后，删除被替换的旧 ZIP 对象（避免无引用对象堆积）。
- `PENDING` 超过 1 小时只告警（正常路径下上报同步完成提取）。
- `q` 先不建 trigram 索引，量级上来再评估；会话内全文检索留到 v2。

---

## 5. 页面与原型

独立页面，不并入现有「审计日志」，原文也不进 `audit_log.detail_json`。

- **入口**：控制台侧栏「管理员」分组、位于「审计日志」之后：`会话审计`（`MessagesSquare`），`AUDITOR` / `SUPER_ADMIN` 可见。
- **路由**：列表 `/dashboard/dsh-audit`；详情 `/dashboard/dsh-audit/$id`（`id` 为 `dsh_session.id`）。
- **列表页**：页头仅标题（放 27px 标题，不放说明文字）+ 筛选行（搜索 / **用户多选下拉（支持按姓名或用户 ID 搜索）** / 状态 / **会话开始时间选择器**：点击展开弹层，选择快捷项「最近 1 小时 / 今日 / 最近 24 小时 / 最近 7 天 / 全部开始时间」，或填自定义起止时间（开始、结束两个 `datetime-local`，开始晚于结束时就地报错不合入），确定后在按钮上显示当前范围，按 `first_turn_start_at` 过滤并映射 `sessionStartFrom` / `sessionStartTo`；右侧「查询」「重置」按钮，不设刷新按钮）+ **3 张统计卡**（会话总数 / 用户数 / Token 消耗，取 #2 的 `stats`，随筛选条件实时变化；无命中时展示 0）+ **7 列表格**（会话 `displayTitle` + 第二行 `sessionId`、用户、DSH 应用版本、会话开始时间、最近采集、状态、操作；操作列「查看」为纯文字不带箭头；表头按设计系统：40px 高、12px 内边距、底部分隔线、灰底）+ 分页 + 空态。不展示「共 N 个主会话 · 按最近采集时间排序」等统计/说明行。
- **详情页**：
  - 页头为「返回会话审计」；其下是标题 + 状态徽标 +（无 title 时的回退提示）；不设头部副标题，右侧为复制会话 ID、下载归档包。
  - 单行 7 格元信息卡（只来自 #3 库内字段）：会话 ID / 所属用户（`userName`（`userId`））/ DSH 应用版本 / 会话时间（首个 turn/start → 最后 turn/end）/ 总耗时（起止之差）/ 最近采集 / Token 用量（`totalTokens`）。只展示标签与值，不放口径注释；归档对象键（`sessionObjectKey`）只用于服务端取数与下载、页面不展示；附件数由页签计数呈现。工作区、对话规模、工具调用等库内没有的字段不在元信息卡展示；对话规模在「对话」页签的统计胶囊 / 统计面板里看。
  - **FAILED 行**：元信息卡仍展示可用的 header 字段（会话 ID / 所属用户 / DSH 应用版本 / 会话时间 / 最近采集）与失败原因，总耗时与 Token 用量显示「—」，对话 / 轨迹 / 附件显示失败占位（含下载归档包、超管 reparse）。
  - 3 个页签，当前项使用蓝色下划线标识。**对话 / 轨迹 / 附件(N)**。
  - **对话（对齐 DSH chat）**：
    - 正文居中，最大阅读宽度 748px。顶部汇总轮次、步数、速度、Token、缓存命中和首 token 时间。「会话统计」展开用量与耗时明细。
    - 用户消息靠右，时间在气泡下方。非用户触发展示触发卡。已完成轮次默认收起过程，正文显示最终回答。展开后按顺序展示过程摘要、中间消息、思考和工具调用。失败或中断轮次始终展开。轮尾可查看本轮用量。
    - 右侧刻度悬停预览各轮问题和回答，点击定位。
  - **轨迹（对齐 DSH trajectory）**：
    - 工具栏提供时长切换、轮次／调用／子调用折叠和搜索。默认按等宽序列展示，开启时长后压缩空闲间隙。
    - 时间线分输入、模型和工具三条泳道。滚轮缩放，右键平移，点击条带定位记录，拖选范围同步淡化列表外部记录，Esc 清除。
    - 列表每行 30px，轮次标记位于首条非系统记录左上方。记录类型标签对齐 DSH `kind.*`：用户／上下文／助手／工具／系统（`assistant` 显示「助手」，不显示「消息」）。工具行并排展示调用参数和结果摘要。双击轮次首行或消息行可折叠，点击汇总行展开。
    - 系统行显示初始或更新类型。用户和上下文行显示附件数与首段文本，纯工具增删通知单独汇总。助手行优先显示正文，其次显示思考，均未记录时再显示仅工具调用或图片数。工具行根据调用 ID 匹配参数和结果，左侧展示工具名与参数 JSON，右侧展示首个非空文本结果，缺失时按错误码、图片数或无输出展示。
    - 单行预览最多读取 2,048 个字符，按 Markdown 提取纯文本，合并空白后截取至 512 个字符，截断时追加省略号。预览不覆盖完整正文。用户与上下文有来源时，概述提供来源链接，来源页签展示可折叠的脱敏 JSON。来源参与搜索。没有记录来源的消息不推断来源。
    - 请求圆点打开概述、选项、用量和计时。记录详情按类型提供页签。用户／上下文／助手显示概述、预览、原始内容（用户／上下文有来源时增加来源）。工具显示概述、参数、结果、Schema、计时。系统显示提示词及已记录的工具。详情分隔线支持拖动调整宽度和双击复位，窄屏时详情排在列表下方。
    - 检查器标题栏对齐 DSH：左侧为带色类型标签（用户／上下文／助手／工具／系统，10px、650 字重、19px 高），其后是 11px 等宽位置（`第 N 轮 · 第 M 步`、助手按 DSH `group.message` 显示的 `第 N 轮 · 消息`、系统记录的 `初始系统提示词`／`系统提示词已更新`）；请求视图为 5px 圆点、等宽 `请求 #N` 与 `第 N 轮`。
    - 概述页签对齐 DSH `overview`：无内边距的 13px 两列字段表（左列 94px、行高 22px、左右 14px、值单行省略），按类型输出 来源（用户／上下文为 `sourceLabel` 链接进入来源页签；助手为 `请求 #N` 链接进入请求视图）、层级（工具为 `助手消息` 链接选中对应助手记录）、状态（纯文字 `已完成`／`等待中`／`失败`，失败红字）、助手 `Token`（`{output} tok`，无用量为 `—`）及子行 `推理`、`内容`、用户／上下文／已压缩 `时长`（按 DSH `formatDurationMillis` 输出千分位毫秒）。
    - 概述下方为分区（标题 24px、次级文字色、右尖括号，点击进入对应页签；预览区限高内部滚动）：用户／上下文／助手为 `预览`（助手含默认折叠的 `思考` 引用与可点击选中的工具调用列表）；助手另有 `请求计时`（开始时间可切换本地／Unix 时间戳、总时长、首 token 延迟、生成、吞吐量）；工具为 `参数`、`结果`（JSON 或等宽预格式，空为 `未捕获参数`／`未捕获结果`）、`Schema`（不可用显示 `Schema 不可用`）、`计时`（开始时间、时长）；请求为 `选项`、`用量`（输入／缓存读取／缓存写入／其他／输出／推理／内容，未上报为 `未报告用量`）、`计时`。
  - 事件查询接口 #7、#8 保留，详情页不提供独立事件浏览入口。
  - **附件**：读 ZIP 目录；`attachments-missing.txt` 存在时顶部黄条；下载走代理并记审计。
- **状态**：加载骨架；读时解析中 / 失败（重试 + 下载归档，不改会话状态）；`FAILED`（红色徽章、保留行，元信息卡照常展示会话 ID / 所属用户 / DSH 应用版本 / 会话时间 / 最近采集与失败原因，仍可下载，超管可 `reparse`）；`PENDING` 等待态；403 / 404 整页说明；缺附件；响应式（≤1280 右栏 / 检查器下移；≤1024 侧栏折叠；≤900 元信息卡 2 列；表格内部横向滚动；390px 无页面级溢出）。
- **视觉**：沿用现有设计系统（黑白灰主调、浅蓝仅交互强调、状态用文字 + 图标 + 色彩、组件复用 `DashboardPageHeader` / `Card` / `Table` / `Badge` / `Button`）；原型 token 对齐 `docs/prds/plugin-market/plugin-market-v1.0-prototype.html`。

原型示例数据为合成会话：1042（4 轮 / 12 步 / 8 次工具调用其中 1 次失败 / 71 帧，含 12 条助手消息、26 条轨迹记录）；其余会话用于筛选、状态与占位。真实样本单会话最多 3,768 帧，页面靠轮次 / 记录分页与折叠承载。

---

## 6. 隐私与合规

- 只读审计视图；库内只有摘要，没有可反查的对话正文；正文默认脱敏展示，完整原文只经带审计的归档下载获取。
- 归档接收与所有审计读取都不对 API Token 开放，避免 Token 旁路读原文。
- 归属隔离：归档写入始终记到当前登录用户的 `user_id`；同 `session_id` 在不同用户下互不覆盖；仅 `AUDITOR` / `SUPER_ADMIN` 可查看会话，不允许普通用户查看自己的会话（本地客户端可直接查看）；当前为内部团队使用，不考虑组织级隔离，不预埋组织列。
- 不上传 Cookie、启动 token、`credentials.json`；上报头只含会话 ID、内容摘要、客户端版本。
- 脱敏是尽力而为的规则匹配，不能替代访问控制；内网路径、源码、命令输出等仍属敏感，需保障数据库、对象存储与备份的访问控制。

---

## 7. 已决议问题（2026-12-28 确认）

1. **FAILED 且同 sha 重复上报**：**不自愈，手动重试**。同一对象键重复上报一律 `duplicate:true`，不自动重新提取；失败会话由超管通过 `reparse` 手动重算。
2. **组织级隔离与所有者自查**：**不允许用户查看自己的会话，仅管理员审计使用**；用户在本地客户端可直接查看会话。当前为内部团队使用，**不考虑组织级隔离**，不存 `organization_id`、不按 `organization_membership` 过滤。
3. **会话内搜索**：**本期暂不做**；列表 `q` 只匹配标题 / `sessionId`，会话内全文检索留待后续版本并单独做隐私评审。
4. **读时缓存参数**：**Guava Cache LRU，最多 20 条会话 / TTL 30 分钟**（`maximumSize(20)`、`expireAfterWrite(30, MINUTES)`，按 `session_object_key` 淘汰，归档替换或对象删除时 `invalidate(key)`）；依赖 `com.google.guava:guava:33.7.2-jre`。解析超时与并发上限按 §3.4 的现行设计执行，后续按压测结果调整。
5. **轨迹检查器页签范围**：**按现行设计实现**——未捕获到的数据按「未记录 / 不可用」显示，不编造默认值；首版**不解析 `subtool` 嵌套调用**，只识别顶层 `tool/call` 与 `tool/result` 配对。
6. **会话总耗时口径**：**按实际对话窗口计算**（`last_turn_end_at - first_turn_start_at`，含轮次之间的等待，不含会话创建到首轮之间及末轮之后的空闲），不改为有效用时投影。

---

## 8. 落地顺序

1. 迁移 `V10008__dsh_session_audit.sql` + `POST /api/v1/dsh/sessions/archive`（ZIP 校验、标题 / 起止时间 / `total_tokens` 折叠、对象存储、按对象键幂等）。
2. `DshArchiveReader` / `DshSessionProjector` / `DshAuditRedactor` 与查询接口 #2–#12 + OpenAPI 生成（先 #2/#3/#4/#5/#9）。
3. 前端列表页（3 张统计卡、7 列、快捷 + 自定义会话开始时间筛选）+ 详情「返回会话审计」与「对话 / 轨迹 / 附件」三页签（统计胶囊、过程折叠、轮尾用量、时间线、账本、检查器）。
4. 附件、加载 / 失败 / 重试状态；审计动作文案与 i18n、限流、`reparse` 入口。
