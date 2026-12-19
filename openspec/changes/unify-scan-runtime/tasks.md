# Tasks: 统一扫描运行时（unify-scan-runtime）

设计见 `design.md`。勾选只代表代码与定向验证完成，不代表全量验收。

## P0 契约与表结构

- [x] T1 `ScannerType` 新增 `PLUGIN_SCANNER("plugin-scanner")`。
- [x] T2 迁移（原 `V10015__unify_scan_runtime.sql`，2026-12-12 并入 `V10001__plugin_market.sql` 第 11 段）：`security_audit.skill_version_id → version_id`、加 `subject_type` / `fingerprint` / 约束 / 索引；`scan_task_outbox.skill_path → package_path`、加 `subject_type`。
- [x] T3 `SecurityAudit` 增 `subjectType`、`fingerprint`；仓储接口改为 `(versionId, subjectType)` 键（`findByVersionIdAndSubjectType` / `deleteByVersionIdAndSubjectType` / `findAllActiveByVersionIdAndSubjectType` / `findLatestActiveByVersionIdAndSubjectType`），`findLatestActiveByVersionIdAndScannerType` 签名不变。
- [x] T4 `SecurityScanRequest(versionId, packagePath)`、`ScanTask.packagePath` + `subjectType`、`ScanTaskOutbox.packagePath` + `subjectType`，同步消费者/生产者/适配器与测试；Redis 消息字段改名 `packagePath`，消费者回退读旧键 `skillPath`。
- [x] T5 `domain` / `infra` / `app` 三模块 `compile` / `test-compile` **全绿**（含修好先前挡住编译的 `PluginPublishControllerTest`：补齐 `expectedSlug` / `expectedPackageName` 两个参数）。domain 侧定向单测 36 例全绿。
- 构建注意：必须带 `-am`，`-pl dshhub-app` 单模块会解析到本地仓库里的旧兄弟模块，出现大量假的「找不到符号」。

## P1 编排骨架

- [x] T6 `SecurityScanService` 支持 `subjectType`：`triggerScan(subjectType, versionId, entries, publisherId)` 重载，审计行与 `ScanTask` 都带主体类型；技能分支行为不变（旧签名委托 `SKILL_VERSION`）。
- [x] T7 `ScanTaskConsumer` 按 `ScannerType` 选扫描器：新增 `SecurityScannerRegistry`（按适配器声明的 `getScannerType()` 建索引），消费者构造器改为注入注册表，缺失适配器按 `SecurityScanException` 走重试；保留单扫描器兼容构造器。
- [x] T8 扫描相关定向测试全绿：`ScanTaskConsumerTest` 14、`ScanTaskConsumerLoggingTest` 6、`ScanTaskConsumerPathSafetyTest` 1、`ScanTaskOutboxDispatcherTest` 9、`RedissonScanTaskProducerTest` 1 + `LoggingTest` 1、`SecurityAuditControllerTest` 9、`SecurityScanRetryAppServiceTest` 6、`PluginPublishControllerTest` 5。

## P2 插件接入

- [x] T9 `PluginScannerAdapter` 实现 `SecurityScanner`（`getScannerType()="plugin-scanner"`），报告解析与裁决投影都在适配器内完成，输出统一 `SecurityScanResponse`；`PluginScannerConfig` 与技能侧共用 `dshhub.security.scanner.enabled` 开关装配（无独立插件开关）。定向 7 例全绿。
- [x] T9b 传输层改名：`infra/plugin/scan/PluginTrustScanClient` → `infra/scanner/PluginScannerService`（HTTP，与 `SkillScannerService` 同包同层），报告模型随之搬进 infra 改名 `PluginScannerApiResponse`；适配器直连具体类。删除 `domain/plugin/scan` 的 `PluginTrustScanPort` / `TrustCheckReport` / `PluginScanSpec`，`infra/plugin/scan` 包整体消失。`PluginScanVerdict` 保留（报告里仍承载"解析器不下裁决"的空位）。定向：infra 31 例（传输层 15 + 适配器 7 + 技能侧 9）全绿，三模块 `test-compile` 绿。
- [x] T10 四裁决改为适配器内投影：红线 → `BLOCKED`、能力/补丁覆盖 → `SUSPICIOUS`、其余 → `SAFE`，不再引入独立策略类（与技能侧 `SkillScannerAdapter#mapVerdict` 同形）；报告不完整/`errors` 非空按可重试失败处理。
- [x] T11 受理即落三态起点（PUBLIC→`PENDING_REVIEW`、PRIVATE→`UPLOADED`、直发→审核前直接放行），删除 `DRAFT` 起点与 `claimVersionScanBatch` 调用。
- [x] T12 受理事务内 `triggerScan` + `scan_task_outbox`；`PluginVersionScanWorker` 与其单测已删除，`PluginVersionStateService` 的 `claimVersionScanBatch` / `completeVersionScan` / `failVersionScan` / `assertVersionScanAttempt` 同步移除。七个扫描列在合并后的 `V10001` 里**从未建过**，读者改读审计（见 T20）。
- [x] T13 扫描材料直接复用受理时冻结的 `tarballKey`（消费者按 `bundleKey` 从对象存储取回），不再调用 `materializeForScan`；方法改名 `PluginBundleService.ensureScanBundle` 随 P4 与 `PluginPackageMaterializer` 一起收口。

## P3 审核、自动发布与 API

- [x] T14 审任务在受理事务内创建（`PluginVersionStateService.openReviewIfNeeded`，规则 `!autoPublish && requiresReview`），重新发布链路同样接入；`requireReleaseAllowed` 改为空实现，红线不再阻止放行。
- [x] T15 `TeamAutoPublicationService` 泛化出插件分支：`TeamAutoPublicationPolicy.grantForSubmission` 增插件重载（团队 + 目标 `NAMESPACE_ONLY` + 提交人即 owner + 可提交能力），受理事务内捕获到 `review_task`（`openReviewIfNeeded(..., grant, maySubmit)`，有资格不播报）。扫描完成按 `PLUGIN_SCANNER` 走 `lockForPluginScanCompletion` / `onCurrentPluginScanCompleted` / `onCurrentPluginScanFailed`，`SAFE` 且资格有效时经 `PluginAutoPublicationPort`（`PluginReviewDecisionService`）条件更新审任务并通过：npm/git 直接 `PUBLISHED`，需要代发的进 `PUBLISHING`。降级播报按 subjectType 分流（插件发 `PluginReviewSubmittedEvent`）。定向：domain 1017 例、app 相关 117 例全绿。
- [x] T16 `PluginSecurityAuditController`：`GET /plugins/{namespace}/{slug}/versions/{version}/security-audit` 与 `/retry`，返回 `SecurityAuditResponse`（与技能侧共用 `SecurityAuditResponses` 映射）；不可见与不存在统一 404；`SecurityScanRetryAppService.retryPlugin` 只接受 `SCAN_FAILED`、`SCANNING` 幂等返回、复用冻结 tarball。旧路由 `security-scan` / `security-scan/report` / `scan-reports/{id}` 已删除（前端已改读审计接口）。
- [x] T17 插件审核详情移除扫描结论块（`ReviewPluginDetailResponse` 仅保留包名/版本/sha512/`visibilityChange`）；可见性变更单改为绑定 `visibilityScanTaskId`，审批凭审计回查（对齐 `SkillVisibilityService#validateApproval`）。审核队列 `CURRENT_SCAN` 的 `scanVerdict` 列上一步已统一读 `security_audit.version_id`；筛选项值域**未改动**（仍是 `SAFE/SUSPICIOUS/DANGEROUS/BLOCKED` 白名单，属于既有实现）。
- [x] T18 索引不再按 verdict 过滤：`PluginVersion#isIndexable()` 只判 `PUBLISHED`，索引行去掉报告指纹，`RULE_SHA512_MATCH`（15）保留编号但不再产出；"扫的就是发的"改由 `ScanTaskConsumer` 在交给扫描器前比对 `plugin_version.sha512`。

## P4 清理与回填

- [x] T19 不单独回填：受理即触发之后每一轮都有 `security_audit` 行，报告表从未是第二真源。**遗留风险**：若线上存在只落在 `plugin_scan_report` 的历史行，需要一次性按 `clear→SAFE` / `review→SUSPICIOUS` / `red→BLOCKED` 映射搬入审计；该回填脚本未编写。
- [x] T20 扫描镜像退役（原 `V10016__drop_plugin_scan_mirror.sql`，2026-12-12 合并后**不需要"删"这一步**——合并后的 `V10001` 直接不建 `plugin_scan_report` / `plugin_scan_waiver`、不建 `plugin_version` 的七个 `scan_*` 列、不建 `review_task.plugin_visibility_scan_report_id`）；`PluginScanReport*` / `PluginScanWaiver*` / `ScanReportStatus` / `PluginScanReportAccessPolicy` / `PluginScanDecision` 全删；`NamespacePluginQueryRepository`（无调用方的报告漂移查询）删除；硬删除改调 `SecurityScanService.hardDeleteByVersionId(…, PLUGIN_VERSION)`。
- [x] T21 存量 `SCANNING` 版本：终态 `SCAN_FAILED` 走新重扫端点，长期 `SCANNING` 由消费者的 `max-unavailable-age` 收敛；不再单独补写 outbox 行。
- [x] T22 前端改读审计接口（`plugin-scan-report.tsx` → `/security-audit`）、`review-fields.tsx` 移除扫描字段、审核详情测试与 `plugin.review.scanStatus` 四语言文案齐平。**`npm run generate-api` 未执行**：`web/src/api/types.ts` 暂以手写交集补 `visibilityChange`，服务栈可用后需再生成并删该扩展。

## 验证

- [ ] V1 迁移在真实 PostgreSQL 执行并校验 `ddl-auto: validate`。
- [ ] V2 `make test-backend-app` 全量结果按「通过 / 失败 / 未运行 / 环境受阻」分别记录。
  已执行：domain 定向 99 例、app 定向 196 + 104 + 47 例全绿；`web` 全量 vitest 2203/2204，唯一失败是 `analytics-manifest.test.ts` 的行号漂移（涉及 `pages/dashboard/my-skills.tsx`，该文件不在本次改动内，属他人未提交改动）。
- [ ] V3 插件扫描端到端：受理 → `SCANNING` → 审计行 → `PENDING_REVIEW`；`SCAN_FAILED` 可审批通过。
- [ ] V4 团队自动发布：`SAFE` 免审直发可复现，`BLOCKED` 不再阻断。
