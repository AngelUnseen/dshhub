# Proposal: 插件扫描运行时对齐技能侧（unify-scan-runtime）

## Why

插件市场与技能市场各有一套扫描运行时：技能侧是「版本状态 + `security_audit` 每轮一行 + `scan_task_outbox` + Redis Stream 消费」；插件侧是「版本表当队列 + 行锁租约 + `plugin_scan_report` 独立结论表 + 自建 worker」。两套编排解决同一个问题，却各自演化出不同的命名、表结构和失败语义：

- 同名概念两套命名：`PluginTrustScanPort` / `TrustCheckReport` / `PluginScanVerdict(clear|review|red)` 对 `SecurityScanner` / `SecurityScanResponse` / `SecurityVerdict(SAFE|SUSPICIOUS|DANGEROUS|BLOCKED)`。
- 同名语义两套落库：`plugin_scan_report` 的结论 + 明细混装，对 `security_audit` 的轮次 + 结论。
- 审核队列的「扫描结论」列只按 `skill_version_id` join，插件行永远取不到值（`JpaReviewQueueQueryRepository` 的 `CURRENT_SCAN` LATERAL），这是既有缺陷。
- 插件的扫描结论能阻断上架，技能的不能；同一平台两套「扫描发现问题能不能放行」的答案。

用户裁决：插件扫描严格按技能侧改造，命名、表结构、字段、触发时机、失败语义一律对齐；**不保留插件侧的红线门禁**，`SCAN_FAILED` 也允许人工审批通过；团队自动发布（`TeamAutoPublicationService`）同样按技能侧对齐，插件不设例外。

## What Changes

### 契约与命名（消除平行体系）

- 删除 `PluginTrustScanPort`，统一实现 `domain/security/SecurityScanner`。
- `PluginTrustScanClient` → `infra/scanner/PluginScannerAdapter`；配套 `PluginScannerService`（HTTP 客户端）、`PluginScannerConfig`、`PluginScannerProperties`，与 `SkillScanner*` 同形。
- 删除 `TrustCheckReport` / `PluginScanSpec`：扫描器返回统一 `SecurityScanResponse`，npm / git 坐标走 `SecurityScanRequest.scanOptions`。
- 删除 `PluginScanVerdict` / `ScanReportStatus`：结论统一 `SecurityVerdict`，成功/失败由 `scannedAt` 与 `failureReason` 表达（与技能侧 `SecurityAudit` 一致）。
- 四裁决逻辑保留，迁到 `domain/security/SecurityScanVerdictPolicy`，输出 `SecurityVerdict`（CLEAR→SAFE、REVIEW→SUSPICIOUS、RED→BLOCKED）。
- 删除 `PluginVersionScanWorker`，改由 `ScanTaskConsumer` 消费；删除 `PluginVersionStateService.claimVersionScanBatch` / `completeVersionScan` / `failVersionScan`，改由 `SecurityScanService.processScanResult` / `processScanFailure`。
- `PluginPackageMaterializer.materializeForScan` → `PluginBundleService.ensureScanBundle`，与 `SkillDownloadService.ensureScanBundle` 同职责同名。
- `PluginScanWaiver` → `domain/security/SecurityScanWaiver`；`PluginScanSummaryService` → `SecurityAuditSummaryService`；`PluginScanReportAccessPolicy` → `SecurityAuditAccessGuard`。

### 共用契约去技能化

- `SecurityScanRequest(skillVersionId, skillPackagePath)` → `(versionId, packagePath)`。
- `ScanTask.skillPath` / `scan_task_outbox.skill_path` → `packagePath` / `package_path`。
- `SecurityAudit.skillVersionId` / `security_audit.skill_version_id` → `versionId` / `version_id`，新增 `subjectType`（`SKILL_VERSION` / `PLUGIN_VERSION`）与 `fingerprint`。
- `SecurityAuditRepository.findBySkillVersionId` / `deleteBySkillVersionId` → `findByVersionId` / `deleteByVersionId`。
- `ScannerType` 新增 `PLUGIN_SCANNER("plugin-scanner")`。

### 插件流程对齐

- 受理即落终态起点：PUBLIC / NAMESPACE_ONLY → `PENDING_REVIEW`，PRIVATE → `UPLOADED`，SUPER_ADMIN 直发 → `PUBLISHED`；删除插件运行时的 `DRAFT` 起点。
- 审核任务在受理事务内创建（`!autoPublish && visibility != PRIVATE`），与 `SkillPublishService:924` 同条件。扫描完成 `SCAN_FAILED` 仍可被审批通过（技能侧同款）。
- 受理事务内 `triggerScan`：写 `security_audit`（默认 `SUSPICIOUS` / `isSafe=false` / `findings=[]`）+ `scan_task_outbox`，版本置 `SCANNING`（`PUBLISHED` 不回退）。
- 删除 `plugin_version` 的 `scan_verdict` / `scan_report_id` / `scan_waived` / `scan_attempt` / `scan_lease_owner` / `scan_lease_until` / `scan_next_attempt_at` 与 `plugin_scan_report`、`plugin_scan_waiver`；结论只从 `security_audit` 读。
- 红线不再阻断：`BLOCKED` 版本照常可审批、可入代发队列、可上架；索引不再按 verdict 过滤。
- 团队自动发布对齐：审任务在受理时捕获 `autoPublicationEligibility`，扫描完成 `SAFE` 且资格有效时按技能侧同路径免审直发（插件分支走到代发队列或直接 `PUBLISHED`）。

### API 对齐

- 新增 `GET /api/v1/plugins/{pluginId}/versions/{versionId}/security-audit`，响应字段与技能侧逐字一致（`scanId` / `scannerType` / `verdict` / `isSafe` / `maxSeverity` / `findingsCount` / `findings` / `scanDurationSeconds` / `scannedAt` / `createdAt`）。
- 新增 `POST /api/v1/plugins/{pluginId}/versions/{versionId}/security-audit/retry`，语义同 `SecurityScanRetryAppService`。
- 插件审核详情不再返回扫描结论（`fingerprint` / `toolVersion` / `capabilities` / `redLines` / `report`），改由上述审计接口提供。
- 审核队列 `CURRENT_SCAN` 增加插件分支，插件行的 `scanVerdict` 不再是空值；筛选值域统一为 `SAFE|SUSPICIOUS|DANGEROUS|BLOCKED`。

## BREAKING

- `plugin_version` 删除 7 列；`plugin_scan_report`、`plugin_scan_waiver` 两张表下线（放行数据随之废弃，因红线不再阻断）。
- 插件安全扫描查询接口路径与响应字段变更，前端 `web/src/features/plugin` 相关调用与类型需同步再生成。
- 插件扫描不再有独立开关语义：共用 `dshhub.security.scanner.enabled`，无单独插件开关；超时复用技能侧 `dshhub.security.scanner.connect-timeout-ms` / `read-timeout-ms`，插件扫描接口路径平铺在 `dshhub.security.scanner.plugin-scan-path`。
- 扫描器协议不迁：插件仍调用 Trust Scan（`schemaVersion 2`），只对齐客户端编排；`/scan-plugin-upload` 服务端契约不变。

## Impact

- 数据库：本变更**不再单独占用迁移号**——内容已并入插件市场的唯一迁移 `V10001__plugin_market.sql`（原 `V10015` / `V10016`，2026-12-12 合并）：`security_audit` 列改名 + 2 个新列 + 约束/索引，`scan_task_outbox` 列改名 + 1 个新列；插件侧 `plugin_scan_report` / `plugin_scan_waiver` 与 `plugin_version` 的七个 `scan_*` 列在合并后的迁移里**从未建过**（故无需"先回填再删表"）。
- 代码：`domain/security`、`infra/scanner`、`app/stream`、`app/service`、`app/repository`、`controller/portal` 与插件扫描相关类；删除 9 个类/表，新增 6 个类。
- 前端：插件扫描状态与报告展示改读审计接口，审核页移除扫描结论块。
- 测试：技能侧 8 个扫描测试类需随契约改名；插件侧 `PluginVersionScanWorkerTest` 平移为 `PluginScanConsumerTest`，新增迁移契约测试。
