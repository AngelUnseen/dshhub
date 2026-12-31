# Proposal

## Why

DSHHub 控制台已有「审计日志」记录平台自身的操作审计，但没有对 DSH 客户端会话归档的集中留存与只读查阅能力。会话原文（对话、轨迹、工具调用、附件）目前只存在于客户端本机，无法在私有化部署环境下供审计角色追溯、排障或核对 Token 消耗。

DSH 自身把会话保存为一份追加日志 `session.v4.jsonl`（首行 header + 事件流），对话、轨迹、统计等都是读取时折叠出的内存投影，不落派生表。因此本变更不复制逐帧入库的重型方案，而是沿用「对象存储保存原文 ZIP + 单表保存摘要与当前归档指针 + 读取时投影」的架构，在引入审计能力的同时控制数据库膨胀与隐私暴露面。

本变更当前为**设计稿（Draft）**：原型、接口与数据模型已完成，尚未落代码与迁移。

## What Changes

### New Capabilities

- `dsh-session-audit`：DSH 会话归档上报、核心摘要持久化、鉴权只读查询与阅读投影、归档包与附件下载、核心字段重算，以及控制台「会话审计」列表页与详情页。

### 具体范围

- **归档上报**：`POST /api/v1/dsh/sessions/archive`，登录会话 + CSRF，接收 `application/zip` 原始流；按 HTTP 入口上限（Web `/api/` 的 `client_max_body_size 520M`）流式接收并计算 SHA-256，不设应用层大小上限；校验根目录 `session.v4.jsonl` 的 header 与 `X-DSH-Session-Id`；一次流式折叠核心字段；经 `ObjectStorageService` 写入腾讯云 COS 的 `dsh-audit/{userId}/{sessionId}/{sha256}.zip`（`dshhub-storage` 新增 `CosStorageService implements ObjectStorageService`，不绕过抽象直连 COS SDK），按 `(user_id, session_id)` upsert 单行 `dsh_session`。
- **数据模型**：新增 PostgreSQL 单表 `dsh_session`（14 列，迁移落地名 `V10008__dsh_session_audit.sql`），只存归属、header 身份、列表展示与时间、会话总 token、当前归档指针与提取状态；不存帧、对话、轨迹、`cwd`、`sessionStats`、token 四桶、工具计数、附件清单、组织归属与归档历史表。归档对象不设定时清理、行不自动删除。
- **查询与投影**：管理员列表（`GET /api/v1/admin/dsh-sessions`，随页返回 `stats`）、详情、对话、轨迹与轨迹记录检查器、原始事件列表与单帧、附件清单与下载、归档包下载、`reparse`。正文投影按 DSH chat / trajectory 口径，只读、脱敏，完整原文不经页面展示。
- **控制台页面**：侧栏「管理员」分组新增「会话审计」入口（`AUDITOR` / `SUPER_ADMIN` 可见），列表 `/dashboard/dsh-audit`，详情 `/dashboard/dsh-audit/$id`；详情页含 7 格元信息卡与「对话 / 轨迹 / 附件」三个页签。
- **权限与审计**：查询与下载要求 `AUDITOR` 或 `SUPER_ADMIN`，不允许普通用户查看自己的会话（用户在本地客户端可直接查看）；`reparse` 仅 `SUPER_ADMIN`；上报与查询接口均不对 API Token 开放；打开详情、下载附件、下载归档、`reparse` 写审计动作（`resourceType = DSH_SESSION`）。当前为内部团队使用，不考虑组织级隔离。

详细接口清单、字段结构、错误码、页面规则与取舍见 [`design/dsh-audit-v1.0-design.md`](./design/dsh-audit-v1.0-design.md)，DDL 见 [`design/dsh-audit-v1.0-ddl.sql`](./design/dsh-audit-v1.0-ddl.sql)，交互原型见 [`design/dsh-audit-v1.0-prototype.html`](./design/dsh-audit-v1.0-prototype.html) 与 [`design/dsh-audit-real-data-preview.html`](./design/dsh-audit-real-data-preview.html)。

## Capabilities

### New Capabilities

- `dsh-session-audit`：DSH 会话归档上报、摘要存储、鉴权只读查询与读时投影、审计留痕及控制台页面。

### Modified Capabilities

无。页面为独立新增，不并入现有「审计日志」，原文也不进 `audit_log.detail_json`。

### Removed Capabilities

无。

## Risks

- **原文与摘要分离的一致性**：对象写入成功后数据库写入失败会产生悬空对象；设计采用「先写新对象 → 写库 → 提交后删旧对象」，DB 失败时尽力删除新对象并保留旧指针。
- **读时解析开销**：单会话真实样本可达 3,768 帧 / 6.7 MB 明文，需按 `session_object_key` 用 Guava Cache 做 LRU 缓存（最多 20 条 / TTL 30 分钟）、单次解析超时与节点级并发限制，对象存储不可用时列表仍可看、正文页签返回 503 可重试。
- **敏感内容暴露**：会话正文可能含内网路径、源码、命令输出与凭据；脱敏是尽力而为的规则匹配，不能替代访问控制，必须保障数据库、对象存储与备份访问限制，并禁止 API Token 旁路读取。
- **协议演进**：DSH 会话格式仍在演进（v0→v4 迁移链、未知事件类型）；读侧须对未知事件类型透传，不因未知类型失败，摘要字段升级通过 `reparse` 重算而非反复迁移。
- **已决议口径**：FAILED 同 sha 不自愈（手动 `reparse`）、仅管理员审计且不考虑组织隔离、会话内搜索本期不做、读时缓存 Guava Cache LRU 20 条 / 30 分钟、会话 ZIP 存腾讯云 COS 并实现 `ObjectStorageService`、首版不解析 `subtool`、总耗时按墙钟计算，见 `design/dsh-audit-v1.0-design.md` §7。

## 会话附件还原增量
审计人员需要在消息与工具上下文中核对截图。移除单独附件页签与列表 API，保留下载，使用本地受控 ZIP 缓存和浏览器原图预览，避免服务端解码。
