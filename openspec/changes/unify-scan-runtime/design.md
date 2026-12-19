# Design: 统一扫描运行时

## 1. 目标形态

一套编排，两种扫描器：

```
受理事务 ──► triggerScan(subject) ──► security_audit(一轮一行, 默认 SUSPICIOUS)
                     │                └► scan_task_outbox(PENDING)
                     └► status = SCANNING（PUBLISHED 不回退）
scan_task_outbox ──► Dispatcher(租约/10 次退避) ──► Redis Stream
Redis Stream ──► ScanTaskConsumer(幂等/锁/reclaim) ──► ScannerType 选择 SecurityScanner
                     └► SecurityScanService.processScanResult / processScanFailure
                              └► 结论落 security_audit ──► status 迁移 + 团队自动发布回调
```

技能与插件的差异只剩三处，且都在 `SecurityScanService` 内按 `subjectType` 分支：

| 差异点 | SKILL_VERSION | PLUGIN_VERSION |
|---|---|---|
| 扫描材料 | `packages/{skillId}/{versionId}/bundle.zip` | 既有 `tarballKey`（不可变制品） |
| 扫描器 | `SkillScannerAdapter`（skill-scanner） | `PluginScannerAdapter`（Trust Scan） |
| 结论加工 | 直接采用 `SecurityScanResponse` | 先过 `SecurityScanVerdictPolicy` 四裁决，再投影为 `SecurityVerdict` |

## 2. 数据模型

### 2.1 `security_audit`（唯一结论表）

```sql
ALTER TABLE security_audit RENAME COLUMN skill_version_id TO version_id;
ALTER TABLE security_audit ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION';
ALTER TABLE security_audit ADD COLUMN fingerprint VARCHAR(128);
ALTER TABLE security_audit ADD CONSTRAINT ck_security_audit_subject
    CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'));
CREATE INDEX idx_security_audit_subject_latest
    ON security_audit (subject_type, version_id, scanner_type, created_at DESC)
    WHERE deleted_at IS NULL;
```

`verdict` / `is_safe` / `max_severity` / `findings_count` / `findings` / `scan_duration_seconds` / `scanned_at` / `failure_reason` / `deleted_at` 一字不改。插件侧的 `capabilities`、`red_line_codes`、`summary`、`evidence` 全部折进 `findings` 的 JSON 数组（每项带 `category` 区分），超过 1 MiB 时丢弃 `evidence` 并把 `report_truncated` 语义改为 `findings` 内一个标记项——截断逻辑从 `PluginVersionStateService` 搬进 `SecurityScanService`。

失败语义沿用技能侧：审计行创建即 `verdict=SUSPICIOUS`、`isSafe=false`、`findingsCount=0`、`findings="[]"`；失败只写 `failure_reason`，不改 verdict。

### 2.2 `scan_task_outbox`

```sql
ALTER TABLE scan_task_outbox RENAME COLUMN skill_path TO package_path;
ALTER TABLE scan_task_outbox ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION';
ALTER TABLE scan_task_outbox ADD CONSTRAINT ck_scan_task_outbox_subject
    CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'));
```

`version_id` 语义由 `subject_type` 决定。投递按 `ScannerType` 路由（`SKILL_SCANNER` / `PLUGIN_SCANNER`），与技能侧 `scannerType` 元数据一致。

### 2.3 `plugin_version` 收缩

删除：`scan_verdict`、`scan_report_id`、`scan_waived`、`scan_attempt`、`scan_lease_owner`、`scan_lease_until`、`scan_next_attempt_at`，以及 `idx_plugin_version_report`、`idx_plugin_version_scan_dispatch`。

保留生命周期列：`status`、`published_at`、`publish_attempt`、`publish_error`、`next_attempt_at`。

「这个版本能不能上架」不再读版本上的 verdict 冗余列，改为 `SecurityAuditRepository.findLatestActiveByVersionIdAndScannerType(versionId, PLUGIN_SCANNER)`；与技能侧 `SecurityAuditController` 同一条读法。

### 2.4 删除的表

- `plugin_scan_report`：结论进 `security_audit`，明细进 `findings`。
- `plugin_scan_waiver`：红线不再阻断，放行失去作用；随表下线，审计保留历史（删除前导出到 `docs/` 归档，不在库内保留）。

## 3. 状态机

与技能侧逐字一致的三态起点：

| 可见性 | 受理后 | 扫描中 | 扫描完成 | 失败 |
|---|---|---|---|---|
| PUBLIC / NAMESPACE_ONLY | `PENDING_REVIEW` | `SCANNING` | `PENDING_REVIEW` | `SCAN_FAILED` |
| PRIVATE | `UPLOADED` | `SCANNING` | `UPLOADED` | `SCAN_FAILED` |
| SUPER_ADMIN 直发 | `PUBLISHED` | 保持 `PUBLISHED` | 保持 | 保持 |

`PUBLISHING` / `PUBLISH_FAILED` 保留为「审核通过后的代发段」，是插件独有链路，不因对齐取消。

`SCAN_FAILED` 可被人工审批通过（与技能侧 `ReviewService.approveCheckedTask` 只拦 `SCANNING` 一致）；`BLOCKED` 不参与审批判定。

## 4. 关键取舍

### 4.1 为什么删 `scan_attempt`

技能侧靠「审计表的 taskId + 最新轮次」做幂等与 fencing：`findLatestActiveByVersionIdAndScannerType` 比对 `taskId`，迟到结果只入审计不改状态。插件原来的 `scan_attempt` 是同一件事的另一种实现。保留两套会让「当前轮次」有两个真源。

### 4.2 为什么删 `scan_waived`

红线不再阻断上架、不再阻断索引、不再阻断审批，放行表就没有消费方。保留一张无人读的表比删掉更危险——它会让人误以为红线仍有门禁。`SecurityVerdict.BLOCKED` 仍会展示在审计接口与审核队列，供人工判断。

### 4.3 为什么 `teamAutoPublication` 要进插件

用户裁决对齐。技能侧的做法是：受理时在审任务上 `captureAutoPublicationEligibility(grantId, maySubmit)`，扫描完成回调 `onCurrentScanCompleted(versionId, taskId, verdict)`，`SAFE` 且资格有效则 `approveAutomatically`。插件复用同一条路径，差异只在免审通过后的动作：需要代发的进 `PUBLISHING`，npm/git 直接 `PUBLISHED`。

`TeamAutoPublicationService` 现有实现绑死 `SkillVersionRepository` / `SkillRepository` / `ReviewService.approveAutomatically`。实际改造：把「判定」留在领域侧共用（拒绝原因、锁序、轮次回查完全同形，只是聚合不同），把「放行」抽成 `PluginAutoPublicationPort#approveAutomatically(task, versionId, scanTaskId)`——由 `PluginReviewDecisionService` 实现，内部走条件更新（乐观版本落空即返回 false）后复用人工审核同一条 `releaseApproved`（写回可见范围、npm/git 直接上架、其余登记代发）。技能分支的调用序列一字未改。插件协作件（`PluginRepository` / `PluginVersionRepository` / 端口）用 `@Autowired(required=false)` 注入，缺省即插件分支静默，技能侧切片测试无需感知。`TeamAutoPublicationPolicy` 本身不含技能字段，直接加一个插件重载即可。

### 4.4 扫描器协议不迁

Trust Scan 与 skill-scanner 是两个服务、两套 wire 契约（`schemaVersion 2` vs 技能侧响应）。对齐范围到 `SecurityScanner` 端口为止：适配器各自解析自己的协议，产出统一 `SecurityScanResponse`。

### 4.5 存储键不迁

技能侧扫描前会 `ensureScanBundle` 生成 `packages/{skillId}/{versionId}/bundle.zip`；插件的 tarball 在受理时已冻结为 `PluginMarketContract.tarballObjectKey(versionId)`。改键意味着全量迁移既有制品，收益只有命名一致。因此只对齐方法名 `ensureScanBundle(version)`，键保持不变。

## 5. 迁移顺序

1. **P0 契约**：`ScannerType.PLUGIN_SCANNER`、`security_audit` / `scan_task_outbox` 改名与增列、`SecurityAudit` 增 `subjectType` / `fingerprint`、`SecurityScanRequest` 去技能化、`ScanTask.packagePath`。技能行为零变化，`domain` / `infra` / `app` 三模块 `compile` + `test-compile` 绿。
2. **P1 骨架**：`SecurityScanService` 抽 `subjectType` 分支（暂只有技能分支），`ScanTaskConsumer` 按 `ScannerType` 选 bean；技能 8 个扫描测试类全绿。
3. **P2 插件接入**：受理即触发、`PluginScannerAdapter` 实现 `SecurityScanner`、四裁决改输出 `SecurityVerdict`、删 `PluginVersionScanWorker` 与版本扫描列。
4. **P3 收口**：审任务前移、团队自动发布插件分支、审计 API 与重扫端点、审核详情/队列改造。
5. **P4 清理与回填**：存量 `plugin_scan_report` → `security_audit`、删表删列、前端接入与类型再生成。

## 6. 回填 SQL（P4 执行）

```sql
INSERT INTO security_audit (version_id, subject_type, scanner_type, verdict, is_safe,
                            max_severity, findings_count, findings, scan_duration_seconds,
                            scanned_at, failure_reason, created_at, task_id, fingerprint)
SELECT r.plugin_version_id, 'PLUGIN_VERSION', 'PLUGIN_SCANNER',
       CASE r.verdict WHEN 'clear' THEN 'SAFE' WHEN 'review' THEN 'SUSPICIOUS'
                      WHEN 'red' THEN 'BLOCKED' ELSE 'SUSPICIOUS' END,
       COALESCE(r.verdict = 'clear', FALSE),
       NULL,
       jsonb_array_length(r.red_line_codes) + jsonb_array_length(r.capabilities),
       (r.red_line_codes || r.capabilities),
       r.duration_ms / 1000.0,
       CASE WHEN r.status = 'SUCCESS' THEN r.created_at END,
       r.error_message, r.created_at, NULL, r.fingerprint
FROM plugin_scan_report r
WHERE r.plugin_version_id IS NOT NULL;
```

`FAILED` 报告行按技能侧语义落 `verdict=SUSPICIOUS` + `scanned_at IS NULL` + `failure_reason`。

## 7. 风险

| 风险 | 处置 |
|---|---|
| 删 `plugin_scan_report` 丢失历史证据 | 回填时把 `report` JSON 整体塞进 `findings[].metadata`，保留 `fingerprint` 与 `tarball_sha512` |
| 前端按 `clear/review/red` 渲染的地方会失真 | 一次改到 `SAFE/SUSPICIOUS/DANGEROUS/BLOCKED`，并补 `code` ↔ 展示文案映射 |
| 总开关关掉会连带停插件扫描 | 插件扫描与技能扫描共用 `dshhub.security.scanner.enabled`，无独立开关 |
| 团队自动发布泛化时改坏技能分支 | 技能分支调用序列保持原样，用既有 `TeamAutoPublicationServiceTest` 钉住 |
| 存量 `SCANNING` 版本迁移时无 outbox 记录 | 迁移时为这类版本补写 outbox 行（`PENDING`），与技能侧 1h pending 语义一致 |
