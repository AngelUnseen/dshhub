## Purpose

为 DSHHub 引入独立的「会话审计」能力：接收 DSH 客户端会话归档 ZIP，以单表保存核心摘要与当前归档指针，向审计角色提供只读查询、读时投影与带审计的下载，并在控制台提供列表页与详情页。原文只存对象存储，库内不存帧、对话、轨迹或附件正文。

行为口径以 [`design/dsh-audit-v1.0-design.md`](../../design/dsh-audit-v1.0-design.md) 为准，以下为可验收的需求与场景。

## ADDED Requirements

### Requirement: 归档上报与幂等

系统 SHALL 提供 `POST /api/v1/dsh/sessions/archive`，要求登录会话与 CSRF，接收 `application/zip` 原始流，头含 `X-DSH-Session-Id`、`X-DSH-Content-Sha256`，可选 `X-DSH-Client-Version`。系统 SHALL 流式落临时文件并计算 SHA-256，不设应用层归档大小上限（沿用 HTTP 入口上限），校验根目录 `session.v4.jsonl` 首行 header（`type='session'`、支持版本、`id == X-DSH-Session-Id`），一次流式折叠核心字段后经实现 `ObjectStorageService` 接口的 COS 提供方写入腾讯云 COS 的 `dsh-audit/{userId}/{sessionId}/{sha256}.zip`（`dshhub-storage` 新增实现，不绕过抽象直连 COS SDK），并按 `(user_id, session_id)` upsert 单行 `dsh_session`。

#### Scenario: 合法归档上报

- **WHEN** 已登录用户提交含合法 `session.v4.jsonl` 的 ZIP 且 SHA 一致
- **THEN** 系统写入新对象、保存核心摘要与归档指针、删除被替换的旧对象，并返回 `{ id, sessionId, sha256, duplicate, parseStatus, receivedAt }`

#### Scenario: 同内容重复上报

- **WHEN** 计算出的新对象键与当前 `session_object_key` 相同
- **THEN** 系统不重写对象、不更新库内行，返回 `duplicate:true`；`FAILED` 同键亦不自愈，仅由超管通过 `reparse` 手动重试

#### Scenario: 非法请求或归档

- **WHEN** 缺少/非法头、SHA 不一致、非 `application/zip`、缺 `session.v4.jsonl`、header 版本不支持或 id 不一致、或触发 zip bomb 解压上限
- **THEN** 系统按错误码表返回 400 / 415 / 422 / 413，不写入对象与库内行

#### Scenario: 对象存储不可用

- **WHEN** `ObjectStorageService` 写入失败
- **THEN** 系统返回 503 `error.dshSession.archiveUnavailable`，库内行与旧对象保持不变

#### Scenario: 正文提取失败

- **WHEN** header 校验通过但首行之后整体不可解析
- **THEN** 系统保留 header 字段、归档指针与 `parse_error`，置 `parse_status = 'FAILED'`，`total_tokens` 记 0，不丢弃归档

### Requirement: 单表摘要模型与保留策略

系统 SHALL 以 Flyway 迁移 `V10008__dsh_session_audit.sql` 创建单表 `dsh_session`（14 列），只保存归属、header 身份、列表展示与时间、会话总 token、当前归档指针与提取状态；SHALL NOT 保存帧、对话、轨迹、`cwd`、`sessionStats`、token 四桶、工具计数、附件清单、组织归属或归档历史。系统 SHALL NOT 设置定时清理或自动删除 `dsh_session` 行与当前归档对象；归档被替换时只在提交成功后删除旧对象。

#### Scenario: 列表只读库

- **WHEN** 查询会话列表
- **THEN** 仅访问 `dsh_session`，不访问对象存储

#### Scenario: 归档替换

- **WHEN** 同一用户同一会话收到不同 SHA 的新归档
- **THEN** 先写新对象成功并更新库内指针，提交后删除旧对象；数据库写入失败时尽力删除新对象并保留旧指针

### Requirement: 会话列表与统计卡

系统 SHALL 提供 `GET /api/v1/admin/dsh-sessions`，支持 `q`、`userId`（可重复多值）、`parseStatus`、`sessionStartFrom` / `sessionStartTo`（按 `first_turn_start_at` 闭区间）、`page`、`size`，按 `first_turn_start_at DESC NULLS LAST, id DESC` 排序，并返回 `{ items, total, page, size, stats }`，其中 `stats = { sessionCount, userCount, totalTokens }` 由与列表相同的一组 WHERE 条件聚合全部命中行而非当前页得到。

#### Scenario: 筛选驱动统计

- **WHEN** 用户按会话开始时间或用户多选筛选列表
- **THEN** 7 列表格与 3 张统计卡同步反映命中结果，无命中时三项统计均为 0

#### Scenario: 保留 FAILED 行

- **WHEN** 会话核心字段提取失败
- **THEN** 该行仍出现在列表中并在状态列可见，可打开详情、下载归档并由超管重算

### Requirement: 详情元信息与读时投影

系统 SHALL 提供详情 `#3` 与读时投影接口（对话 `#4`、轨迹 `#5`、轨迹记录检查器 `#6`、原始事件列表 `#7`、单帧 `#8`、附件预览 `#9`、附件下载 `#10`、归档下载 `#11`），按 DSH chat / trajectory 口径从 ZIP 折叠投影，并对返回文本脱敏。详情元信息 SHALL 只来自库内字段，不展示 `sessionObjectKey`；会话开始时间 SHALL 取 `first_turn_start_at`（最早 `turn/start.time`），最后结束时间 SHALL 取 `last_turn_end_at`（最晚 `turn/end.time`，轮次缺少 `turn/end` 时回退该轮最后一条事件时间），会话总耗时按 `last_turn_end_at - first_turn_start_at` 计算，无轮次会话两字段为空、总耗时显示「—」；对话规模、`sessionStats`、token 四桶、缓存命中率与耗时明细 SHALL 在读时投影，不落库；未知事件类型 SHALL 透传，不因未知类型失败。读时缓存 SHALL 采用 Guava Cache LRU（`maximumSize(20)`、`expireAfterWrite(30, MINUTES)`），归档替换或对象删除时 `invalidate(key)` 失效。兼容接口 #4–#6 保留首版的顶层调用配对。会话内全文检索本期不做。

#### Scenario: 共用完整事件流

- **WHEN** 审计员或超级管理员打开已解析归档，在对话、轨迹及记录检查器之间切换
- **THEN** 前端 SHALL 按身份和会话共享一次 `GET /api/v1/admin/dsh-sessions/{id}/event-stream` 返回的脱敏事件，按 `seq` 顺序在客户端还原轮次、步骤、命令、工具调用及其结果。轨迹支持归档已有的子调用记录、记录过滤和本地检查，不按轮次分页，不执行归档中的命令。会话列表仍分页，附件索引随事件流返回。
- **AND** 事件接口沿用管理员会话访问限制。未授权请求不得读取归档，切换页签不重复触发详情审计。

#### Scenario: 打开会话详情

- **WHEN** 授权用户打开详情
- **THEN** 系统展示 7 格元信息卡并写一条 `VIEW_DSH_SESSION` 审计，两个页签为「对话 / 轨迹」

#### Scenario: FAILED 会话详情

- **WHEN** 授权用户打开 `FAILED` 会话
- **THEN** 元信息卡仍展示可用的 header 字段与失败原因，总耗时与 token 用量显示「—」，对话 / 轨迹显示失败占位，保留下载归档入口与超管 `reparse` 入口

#### Scenario: 读时失败

- **WHEN** 归档对象缺失、对象存储不可用或 ZIP 解析失败
- **THEN** 分别返回 404 / 503（可重试）/ 422 `error.dshSession.parseFailed`，保留归档下载入口，且不改变 `parse_status`

#### Scenario: 轨迹记录检查器

- **WHEN** 用户在轨迹页签查看某条记录
- **THEN** 系统按记录类型返回概述、预览、参数、结果、用量、计时与脱敏原始帧；未捕获的选项标 `recorded:false`，不编造默认值

#### Scenario: 附件浏览与下载

- **WHEN** 用户在对话或轨迹中下载附件
- **THEN** 系统从 ZIP 中央目录解析条目与 `attachments-missing.txt` 标记，下载经代理流式抽出、限制 `Content-Type` 白名单并写 `DOWNLOAD_DSH_SESSION_ATTACHMENT` 审计

### Requirement: 核心字段重算

系统 SHALL 提供 `POST /api/v1/admin/dsh-sessions/{id}/reparse`，仅 `SUPER_ADMIN` 可用，重读 ZIP 重新折叠 `title / dsh_application_version / first_turn_start_at / last_turn_end_at / total_tokens`，写 `REPARSE_DSH_SESSION` 审计，且只更新 `updated_at` 不改 `session_received_at`。

#### Scenario: 提取规则升级或 FAILED 重试

- **WHEN** 超管对会话执行 reparse 且归档对象存在
- **THEN** 核心字段按新规则重算并返回 `{ id, parseStatus, totalTokens }`，`session_received_at` 不变

#### Scenario: 归档对象缺失

- **WHEN** 超管对归档对象不存在的会话执行 reparse
- **THEN** 返回 409 `error.dshSession.archiveUnavailable`，库内字段不变

### Requirement: 权限、审计与隐私

系统 SHALL 要求查询与下载接口具备 `AUDITOR` 或 `SUPER_ADMIN` 角色，SHALL NOT 允许普通用户查看自己的会话（用户在本地客户端可直接查看）；`reparse` 仅 `SUPER_ADMIN`；上报接口需登录会话 + CSRF；两类接口均 SHALL NOT 对 API Token 开放（在 `RouteSecurityPolicyRegistry` 的 token 不可达声明中登记）。打开详情、下载附件、下载归档与 `reparse` SHALL 写审计动作，`resourceType = DSH_SESSION`。归档写入始终记到当前登录用户的 `user_id`，不上报 Cookie、启动 token 或 `credentials.json`。内部团队使用，不考虑组织级隔离，不存 `organization_id`。

#### Scenario: 越权访问

- **WHEN** 非 `AUDITOR` / `SUPER_ADMIN` 用户查询会话，或非超管调用 reparse，或 API Token 调用任一接口
- **THEN** 系统拒绝访问并返回 403 / 401，不泄露原文或摘要

#### Scenario: 归档下载审计

- **WHEN** 授权用户下载归档包
- **THEN** 系统代理对象存储返回 `application/zip` 流，并写 `DOWNLOAD_DSH_SESSION_ARCHIVE` 审计

### Requirement: 控制台会话审计页面

系统 SHALL 在控制台侧栏「管理员」分组、「审计日志」之后新增「会话审计」入口（`MessagesSquare`，`AUDITOR` / `SUPER_ADMIN` 可见），列表路由 `/dashboard/dsh-audit`，详情路由 `/dashboard/dsh-audit/$id`；列表含筛选行（搜索、用户多选下拉、状态、会话开始时间快捷项与自定义起止时间）、3 张统计卡、7 列表格与分页；详情含「返回会话审计」、7 格元信息卡与「对话 / 轨迹」两页签，视觉与组件复用现有设计系统。

#### Scenario: 列表筛选与重置

- **WHEN** 用户选择会话开始时间快捷项或自定义起止时间并查询
- **THEN** 按钮显示当前范围，列表与统计卡按 `sessionStartFrom` / `sessionStartTo` 过滤；点击「重置」恢复默认条件

#### Scenario: 详情响应式与状态

- **WHEN** 页面处于加载、读时解析中、读时失败、FAILED、PENDING 或窄屏视口
- **THEN** 分别呈现骨架、解析中提示、重试与下载归档入口、失败占位、等待态及自适应布局，390px 无页面级横向溢出

### Requirement: 会话附件还原（取代独立附件列表及页签）
系统 SHALL 在共享事件流返回归档附件索引，取消 GET /{id}/attachments，保留受审计下载。

#### Scenario: 读取截图
- **WHEN** 审计人员展开带明确附件路径或可唯一匹配的 attachmentId 的消息或工具结果
- **THEN** 在原位置懒加载受鉴权的流式图片，浏览器缩放，普通文件可下载，未关联文件在会话底部折叠展示，缺失引用显示占位。
