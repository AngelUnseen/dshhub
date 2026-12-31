# Tasks

> 状态：阶段 0–3 已实施，阶段 4 待验收与归档。设计与原型原文见 [`design/dsh-audit-v1.0-design.md`](./design/dsh-audit-v1.0-design.md) §8「落地顺序」；§7 六项待决问题已于 2026-12-28 收口。

## 阶段 0 · 设计确认

- [x] 0.1 收口 `design/dsh-audit-v1.0-design.md` §7：FAILED 同 sha 不自愈仅手动 `reparse`；不允许用户自查、仅管理员审计、不考虑组织隔离；会话内搜索本期不做；读时缓存 Guava Cache LRU 最多 20 条 / 30 分钟；会话 ZIP 存腾讯云 COS 并实现 `ObjectStorageService`；检查器按现行设计且首版不解析 `subtool`；总耗时按墙钟计算
- [x] 0.2 核对设计文档接口编号与正文交叉引用（清单编号跳号、正文中的 reparse 编号引用）并统一为 #1–#12 连续编号

## 阶段 1 · 数据模型与归档上报

- [x] 1.1 将 `design/dsh-audit-v1.0-ddl.sql` 落地为 `server/dshhub-app/src/main/resources/db/migration/V10008__dsh_session_audit.sql`（14 列 `dsh_session`，含索引、约束与注释）
- [x] 1.2 新增 `POST /api/v1/dsh/sessions/archive`：登录会话 + CSRF，`application/zip` 原始流按入口上限流式接收、流式算 SHA-256，头校验（`X-DSH-Session-Id` / `X-DSH-Content-Sha256` / `X-DSH-Client-Version`）
- [x] 1.3 实现 ZIP 校验（`session.v4.jsonl` 存在、header 首行 `type='session'` / 支持版本 / id 一致、zip bomb 解压上限）与一次流式折叠核心字段（标题、起止时间、四桶求和得到 `total_tokens`）
- [x] 1.4 在 `dshhub-storage` 新增 `CosStorageService implements ObjectStorageService`（`dshhub.storage.provider=cos` 装配，含 COS 配置属性与暂存重放写入；经 COS S3 兼容端点复用 AWS S3 SDK），经 `ObjectStorageService.putObject` 将 ZIP 写入腾讯云 COS 的 `dsh-audit/{userId}/{sessionId}/{sha256}.zip`；按 `(user_id, session_id)` 行锁 upsert，同键 `duplicate:true`，先写新对象再写库、提交后删旧对象，DB 失败尽力清理新对象
- [x] 1.5 实现 FAILED 行保留语义、错误码与 i18n 文案（`error.dshArchive.*`、`error.dshSession.*`）
- [x] 1.6 `CosStorageService` 单测（put/get/delete/exists/metadata/失败处理）与迁移、上报接口测试：合法上报、重复上报、非法头/SHA/ZIP、COS 写入失败、正文提取失败、新旧对象替换与回滚
- [x] 1.7 验证：后端定向测试（`make test-backend-app` 或等效 `-pl <module> -am` 调用）

## 阶段 2 · 读时投影、查询接口与审计接入

- [x] 2.1 引入 `com.google.guava:guava:33.7.2-jre`（`server/pom.xml` dependencyManagement + `dshhub-app` 依赖），实现 `DshArchiveReader` / `DshSessionProjector` / `DshAuditRedactor` 与按 `session_object_key` 的 Guava Cache LRU（`maximumSize(20)`、`expireAfterWrite(30, MINUTES)`，归档替换或对象删除时 `invalidate(key)`）、解析超时、节点级并发信号量、按用户读接口限流
- [x] 2.2 实现列表 `#2`（含 `stats` 聚合、用户多值、会话开始时间区间）、详情 `#3`、对话 `#4`、轨迹 `#5`、轨迹记录检查器 `#6`
- [x] 2.3 实现原始事件列表 `#7`、单帧 `#8`、附件清单 `#9`、附件下载 `#10`、归档包下载 `#11`、`reparse` `#12`
- [x] 2.4 接入权限与审计：`AUDITOR` / `SUPER_ADMIN` 分级、`reparse` 仅超管、两类接口在 `RouteSecurityPolicyRegistry` 声明不对 API Token 开放；`VIEW_DSH_SESSION` / `DOWNLOAD_DSH_SESSION_ATTACHMENT` / `DOWNLOAD_DSH_SESSION_ARCHIVE` / `REPARSE_DSH_SESSION` 审计动作与文案
- [x] 2.5 生成 OpenAPI 类型并检查受影响消费者
- [x] 2.6 测试：投影口径（sessionStats、四桶、TTFT/解码耗时、未知事件透传）、脱敏、404/409/422/503、审计留痕与权限边界

## 阶段 3 · 控制台页面

- [x] 3.1 侧栏「管理员」分组新增「会话审计」入口与路由 `/dashboard/dsh-audit`、`/dashboard/dsh-audit/$id`
- [x] 3.2 列表页：筛选行（搜索、用户多选下拉、状态、会话开始时间快捷项 + 自定义起止时间）、3 张统计卡、7 列表格、分页、空态
- [x] 3.3 详情页：「返回会话审计」、7 格元信息卡、复制会话 ID、下载归档包、FAILED 行失败占位与超管 `reparse` 入口
- [x] 3.4 对话页签（统计胶囊、过程折叠、轮尾用量、轮次导航）与轨迹页签（时间线、轮次账本、记录检查器），对齐 `design/dsh-audit-v1.0-prototype.html` 与真实数据预览原型；未捕获数据按「未记录 / 不可用」显示，兼容接口仅解析顶层调用，不做会话内全文检索
- [x] 3.5 附件页签（缺失提示黄条、代理下载）、加载/读时失败/重试状态、i18n 文案与响应式布局
- [x] 3.6 验证：前端定向单测（受影响文件 `vitest run <路径>`）、页面交互与视觉检查
- [x] 3.7 对话与轨迹共享不分页的脱敏事件流，在前端关联命令、工具和子调用，生成时间线与记录检查器。

## 阶段 4 · 验收与归档

- [ ] 4.1 对照 `specs/dsh-session-audit/spec.md` 逐条核对行为与场景
- [ ] 4.2 按 `.trellis/spec/testing/index.md` 的变更影响矩阵执行相关验证，分别报告通过 / 失败 / 未验证 / 环境阻断
- [ ] 4.3 验收通过后按 OpenSpec 归档流程将本变更移入 `openspec/changes/archive/`

## 会话附件还原
- [x] 归档索引、受限磁盘缓存及流式预览，移除列表 API
- [x] 对话和轨迹共用附件展示，删除附件页签
- [x] 验证契约、前后端测试（后端 45 项及 PostgreSQL 7 项、前端 32 项、类型与 ESLint 通过，两套数据库环境导出的生成类型一致）
- [x] 使用真实客户端归档验收图片消息（对话、轨迹、原图尺寸、缩放和 Esc 关闭）。普通文件和工具截图仅由自动化用例覆盖。
