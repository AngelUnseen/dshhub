# Scanner

本目录提供 scanner 容器的构建上下文，用于 `make dev-all` 开发流程。容器同时承载两条扫描线：

- **技能扫描**（`cisco-ai-skill-scanner`）：`POST /scan`、`POST /scan-upload`，结论语义是 `severity` / `findings` / `isSafe`；
- **插件扫描**（`dsh-trust-check`，Node 22 CLI）：`POST /scan-plugin-upload`，结论语义是 `capabilities` / `redLines` / 四裁决。

两条线共用容器、硬超时框架与脱敏工具，**不共用信号量、不共用报告 schema、不共用裁决词表**（PRD §7.5）。

## 插件扫描接口

```text
POST /scan-plugin-upload          (multipart/form-data)
  package  : 规范化 npm tarball（.tgz，必须带 package/ 根），必填
  name     : npm 包名，必填（与 package.json 一致，服务端复核）
  version  : 精确 SemVer，必填
  spec     : 来源标签，必填。npm/zip/folder → "npm:{name}@{version}"，git → "git+{url}#{commit}"

200  { schemaVersion: 2, profile: "", dir: "<容器内相对目录名>", generatedAt, plugins: [...], errors: [...] }
4xx/5xx { error: "<稳定 code>", detail: "<脱敏说明>" }
```

| HTTP | code | 含义 | 后端处置 |
|---|---|---|---|
| 400 | `unpack_failed` | 无法解包 / 缺 `package/` 根 / 符号链接 / 路径穿越 | 不可重试 |
| 422 | `invalid_package` | 缺 `package.json`、`name`/`version` 与请求不符 | 不可重试 |
| 413 | `too_large` | 解包后超限（> 50 MiB 或 > 2000 文件） | 不可重试 |
| 503 | `busy` | 并发满或排队 > 30s（带 `Retry-After: 30`） | 可重试 |
| 504 | `scan_timeout` | 120s 预算耗尽，子进程被杀 | 可重试 |
| 500 | `scan_crashed` | 子进程异常退出或 stdout 无 JSON | 可重试 |

运行约束：非 root；每请求一个 0700 临时目录（`finally` 删除）；**不执行包内脚本**（只 `tarfile` 解包 + 读文件，
不 `npm install` / 不 `npm pack` / 不 `node` 执行包内代码）；`stderr` 按 `_STATUS_*` 系列正则脱敏后只进容器日志；
`dir` 字段改写为容器内相对目录名，不暴露宿主机路径。

## 快速开始

### 环境变量

技能扫描：

- `SKILL_SCANNER_LLM_API_KEY` - LLM API 密钥
- `SKILL_SCANNER_LLM_BASE_URL` - LLM API 基础 URL
- `SKILL_SCANNER_LLM_MODEL` - LLM 模型名称
- `DSHHUB_SCANNER_MAX_CONCURRENT_SCANS` - 技能扫描并发上限（默认 1）
- `DSHHUB_SCANNER_MAX_UPLOAD_SIZE_BYTES` - 上传上限（默认 110100480）

插件扫描（全部可选，未设置时使用括号内默认值）：

- `DSHHUB_SCANNER_MAX_CONCURRENT_PLUGIN_SCANS` - **独立**并发上限（默认等于技能扫描上限）
- `DSHHUB_SCANNER_PLUGIN_QUEUE_TIMEOUT_SECONDS` - 排队预算，超时返 503（30）
- `DSHHUB_SCANNER_PLUGIN_SCAN_BUDGET_SECONDS` - 单次扫描预算，超时返 504（120）
- `DSHHUB_SCANNER_PLUGIN_HARD_TIMEOUT_SECONDS` - 外层兜底强杀（130）
- `DSHHUB_SCANNER_PLUGIN_MAX_COMPRESSED_BYTES` - 上传压缩体上限（110100480）
- `DSHHUB_SCANNER_PLUGIN_MAX_UNCOMPRESSED_BYTES` - 解包后总量上限（52428800）
- `DSHHUB_SCANNER_PLUGIN_MAX_FILES` - 解包后文件数上限（2000）
- `DSHHUB_SCANNER_PLUGIN_SCAN_DIR` - 每请求临时目录的父目录（`/tmp/dshhub-plugin-scans`，0700）
- `DSHHUB_SCANNER_PLUGIN_TOOL` - trust-check 可执行文件（`/usr/local/bin/dsh-trust-check`）

### 镜像内的版本锁定

- Node 22 LTS 精确版本（`ARG NODE_VERSION`）且 tarball 校验 sha256 后才解包；校验和来自
  <https://nodejs.org/dist/v22.23.5/SHASUMS256.txt>，按 `TARGETARCH` 选择，可用 `NODE_SHA256` 覆盖。
- `dsh-trust-check` 精确锁定（`ARG DSH_TRUST_CHECK_VERSION=0.2.1`），`npm install -g --ignore-scripts`，
  **运行期绝不 `npx`**。
- 镜像不含 `git`，不带构建工具链；`node` 仅供 CLI 使用。
- 升级 = 改 `ARG` + 发布说明 + 全量重扫对比。

镜像体积/启动影响（需写入发布说明）：Node 22 运行时约 +45–55 MB（解压后约 120 MB），镜像总体积预计
从 ~220 MB 增至 ~280 MB（以构建实测为准）；启动时延不变（Node 只在请求内 spawn）。

### 插件扫描工具升级后的重扫

1. 部署新 scanner 镜像后，用一次扫描响应核对 `toolVersion` 的完整值，包括工具名等前缀（如果有）。
2. 使用平台超级管理员会话调用 `POST /api/v1/admin/plugins/scan-backfill`，JSON 请求体为
   `{"targetToolVersion":"dsh-trust-check@0.2.1"}`（示例值）。202 响应的 `queued` 为本次新加入的版本数。
   如要让后端持续发现尚未按目标版本重扫的已上架版本，可将应用环境变量
   `DSHHUB_PLUGIN_SCAN_RESCAN_TARGET_TOOL_VERSION` 设为同一值。默认留空。
3. 同版本的任务依序执行。升级作业失败最多尝试四次，每次写入独立报告，保留原结论。耗尽时日志记录任务目标和最后一份报告 ID，可针对该版本手动重扫。
4. 在 Prometheus 用 `increase(plugin_scan_drift_red_total[5m]) > 0` 识别 P1 漂移事件。
   `PLUGIN_AUTO_HIDDEN_SCAN_DRIFT` 审计和 P1 日志带受影响版本、旧/新裁决、命中码及报告入口，
   命名空间插件列表可筛选漂移命中。告警接收沿用部署环境的监控路由。

### 启动服务

```bash
# 启动所有服务（包括 Scanner）
make dev-all

# 检查 Scanner 服务状态
curl http://localhost:8000/health
```

## 文档

- **[配置说明](./docs/configuration.md)** - 详细的配置项说明和最佳实践
- **[故障影响分析](./docs/failure-impact-analysis.md)** - Scanner 接口故障时的影响分析
- **[运维监控指南](./docs/monitoring-guide.md)** - 监控指标、告警规则和故障排查
- **[改进建议](./docs/improvement-recommendations.md)** - 系统改进建议（待实施）

## 架构说明

技能扫描链路：

```
DSHHub Backend
    ↓
SecurityScanService.triggerScan()
    ↓
Redis Stream (dshhub:scan:requests)
    ↓
ScanTaskConsumer
    ↓
SkillScannerAdapter
    ↓
SkillScannerService (HTTP Client)
    ↓
Cisco skill-scanner API
```

插件扫描链路：

```
PluginSubmissionWorker
    ↓
PluginTrustScanClient (multipart)
    ↓
POST /scan-plugin-upload
    ↓
安全解包 → spawn dsh-trust-check --dir … --spec … --json
    ↓
严格 JSON 解析 + 递归脱敏 + dir 改写
    ↓
PluginScanDecision（RED / REVIEW / CLEAR / ERROR，fail closed）
```

## 相关配置

DSHHub 后端的 Scanner 配置位于：

- `server/dshhub-app/src/main/resources/application.yml`
- `deploy/k8s/configmap.yaml`
- `deploy/k8s/secret.yaml`

详见 [配置说明](./docs/configuration.md)。
