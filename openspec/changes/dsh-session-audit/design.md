# Design

> 本变更的完整设计与原型以原生产物为准，均原样保留在 `design/` 目录，不另复制第二套口径：
>
> - [`design/dsh-audit-v1.0-design.md`](./design/dsh-audit-v1.0-design.md)：接口清单（12 个）、返回结构、上报处理、读时投影规则、错误码、数据模型取舍、页面与原型、隐私合规、已决议问题、落地顺序。
> - [`design/dsh-audit-v1.0-ddl.sql`](./design/dsh-audit-v1.0-ddl.sql)：`dsh_session` 表完整 DDL（14 列，落地命名为 `V10008__dsh_session_audit.sql`）。
> - [`design/dsh-audit-v1.0-prototype.html`](./design/dsh-audit-v1.0-prototype.html)：交互原型（合成示例数据）。
> - [`design/dsh-audit-real-data-preview.html`](./design/dsh-audit-real-data-preview.html)：真实样本数据预览原型。
> - [`design/dsh审计页面原型设计.miora`](./design/dsh审计页面原型设计.miora)、[`design/real-list.miora`](./design/real-list.miora)：原型设计源文件。

## 架构决策摘要

| 决策 | 做法 | 理由 |
| --- | --- | --- |
| 原文存储 | 腾讯云 COS `dsh-audit/{userId}/{sessionId}/{sha256}.zip`（每会话只留最新一份），经 `dshhub-storage` 新增实现 `ObjectStorageService` 接口的 COS 提供方写入（不绕过抽象直连 COS SDK） | 单会话典型 6.7 MB 明文 / 3,768 行，帧落库会放大 3–4 个数量级；归档是唯一事实来源 |
| 数据库 | 单表 `dsh_session`（14 列），只存归属、header 身份、列表展示与时间、会话总 token、当前归档指针、提取状态 | 摘要字段是稳定子集，投影规则升级只需改代码并按需 `reparse` |
| 投影 | `DshArchiveReader` 取 ZIP → `DshSessionProjector` 折叠 → `DshAuditRedactor` 脱敏；按 `session_object_key` 用 Guava Cache 做 LRU 缓存（`maximumSize(20)`、TTL 30 分钟） | 对话、轨迹、统计、附件全部读时计算，不落派生表；按节点限制解析并发与超时 |
| 上报幂等 | 临时 ZIP 流式落盘并算 SHA → 校验 header → 写新对象 → 按 `(user_id, session_id)` 行锁 upsert → 提交后删旧对象；对象键相同返回 `duplicate:true` | 不重写同内容归档；DB 失败时尽力删除新对象并保留旧指针，避免悬空引用 |
| 保留策略 | `dsh_session` 行与当前归档对象不设定时清理、不自动删除；新版本替换后只删旧对象 | 审计数据长期保留；无归档历史表 |
| 失败语义 | header 校验通过即入库；正文提取失败置 `FAILED` 并保留 header 字段与归档包；读时对象缺失 404、存储不可用 503、解析失败 422 且不改 `parse_status` | 保留可下载、可排查、可 `reparse` 的审计证据 |
| 权限与隐私 | 查询/下载需 `AUDITOR` 或 `SUPER_ADMIN`，`reparse` 仅 `SUPER_ADMIN`；两类接口均不对 API Token 开放；正文默认脱敏，审计动作写 `DSH_SESSION` | 避免 Token 旁路读原文；只读审计视图 |

## 分层与边界

- 后端遵循 `AGENTS.md`：Controller 处理传输与身份提取，应用服务编排用例，领域服务拥有业务规则；`ObjectStorageService` 沿用现有可替换接口；迁移文件走 Flyway 高位段 `V10008`，不改既有迁移。
- 前端遵循现有规范：TanStack Query 管理服务端状态，复用共享 UI 组件与 `cn()`，用户文案进翻译资源，API 类型由 OpenAPI 生成，不手改生成文件。
- 部署依赖：Web nginx `/api/` 的 `client_max_body_size 520M` 已就位（见本分支先前提交），K8s Ingress 另受 `proxy-body-size` 约束。

## 已决议（2026-12-28）

`design/dsh-audit-v1.0-design.md` §7 六项问题已收口：FAILED 同 sha 不自愈（仅超管手动 `reparse`）；仅管理员审计、不允许用户自查、不考虑组织隔离；会话内搜索本期不做；读时缓存 Guava Cache LRU 最多 20 条 / 30 分钟；会话 ZIP 存腾讯云 COS，通过实现 `ObjectStorageService` 的 COS 提供方写入；兼容轨迹接口只解析顶层调用，前端事件视图可展示归档中的子调用；会话总耗时按墙钟计算。

## 对话与轨迹的共享事件视图

详情在解析成功后读取一次 `event-stream`。服务端沿用归档缓存、解析限制和递归脱敏，按序返回每个事件的 seq、type、time、data 和 surfaceOp。前端按会话生成时间线，以 callId、commandId 和 parentCallId 关联记录，按显示策略分别派生对话过程组、轮次导航及轨迹行。检查器直接使用已脱敏的关联帧。旧的 #4–#8 接口继续服务已有调用方。

一次加载的传输量及内存随会话大小增长。轨迹表只挂载可见范围及缓冲区的行，原始帧仅在选中记录时格式化。缓存键包含登录身份，离开详情清除查询缓存。

## 会话附件还原
以 event-stream 为共同快照，按归档对象键隔离有界临时磁盘缓存，合并并发读取。ZipFile 定位并流式传输，拒绝非图片预览，不做服务端解码。优先以明确路径关联，缺少路径时用完整 attachmentId 匹配 media/sha256:<digest>.<ext> 或 files/<prefix>/<digest>/<name>，同一摘要命中多个条目时保留未关联状态，不以名称或顺序猜测。预览按详情读取，下载继续单独审计。

磁盘缓存按 MiB 加权，上限 2048，每份最少计 64，空闲 30 分钟过期。进行中的下载和已淘汰但仍在读取的文件会额外占用空间。每节点允许 2 路归档拉取、8 路附件传输。解析结果按日志大小和附件数估算权重，最多 20 份。请求日志保留状态和耗时，附件、归档、事件流不缓存响应体。
