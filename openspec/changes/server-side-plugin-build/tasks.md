# Tasks: 服务端构建插件包（server-side-plugin-build）

设计见 `design.md`。勾选只代表代码与定向验证完成，不代表全量验收。
开工前提：`dshhub.plugin.build.enabled` 默认 `false`，未开启时全链路行为与今天逐字节一致；每个阶段结束时都必须保持这一点。

## P0 契约与数据

- [ ] T1 `PluginVersionStatus` 加 `BUILDING` / `BUILD_FAILED`；同步 `V10001__plugin_market.sql` 的 `ck_plugin_version_status`（10 → 12，只在合并迁移里改，不新增 ALTER）。
- [ ] T2 `plugin_version` 加 `build_error VARCHAR(1000)`；实体加 `recordBuildFailure` / `markBuilding`，状态守卫集中在这里（`requireStatus` 扩展），不在 service 里散写。
- [ ] T3 新表 `plugin_build_task`（见 `design.md` §5.1）+ 实体 `PluginBuildTask` + 仓储：`claimDispatchable(now, limit, owner, lease)`、`markDone`、`markRetry`、`markFailed`、`resetForRetry`。照 `PluginPublicationTask` 写，含乐观锁列。
- [ ] T4 `PluginMarketContract` 加 `SOURCE_KEY_PREFIX = "plugin-sources/"` 与 `sourceObjectKey(versionId)`；同步 `PluginGovernanceService#purgeVersionArtifacts`、`PluginHardDeleteService`、`PluginStorageDeletionCompensationService` 的键清单，否则删版本会留孤儿对象。
- [ ] T5 `PluginBuildDecision`（domain）：`NO_BUILD` / `BUILD` / `UNBUILDABLE`，输入是 `PackageOrigin`（`UPLOAD` / `GIT` / `RERELEASE` / `REGISTRY`，由调用方声明，不靠内容嗅探）+ `entries` + `metadata`；lockfile 识别（`bun.lock` / `bun.lockb` / `package-lock.json` / `pnpm-lock.yaml` / `yarn.lock`）；有 lockfile 时**无论入口是否存在都 `BUILD`**；入口声明解析复用 `PluginPackageValidator` 已有的归一化逻辑，不写第二份。
- [ ] T5b 判定正交性单测：同一份 `entries` 上，去掉 lockfile 会从 `BUILD` 变 `NO_BUILD`、保留 lockfile 且入口存在仍是 `BUILD`；pnpm lockfile 命中后是 `BUILD` 而不是 `UNBUILDABLE`。

## P1 builder 容器

- [ ] T6 新增 `builder/`：`Dockerfile`（`node:22-bookworm-slim` + 精确版本 bun + sha256 校验，非 root，`npx` 运行期禁用）、`server.mjs`（`POST /build`、`GET /health`）、`README.md`（契约、错误码、限额）。
- [ ] T7 `server.mjs` 实现 `design.md` §6.2 的六步：解包（路径校验）→ 检测包管理器 → 安装 → 构建 → `pack` → 返回；超时用独立子进程 + 硬杀，输出只留尾部 4KB。
- [ ] T8 `docker-compose.yml` 加 `builder` 服务：独立 network（不接 postgres/redis/minio）、`read_only` + `tmpfs /work`、`mem_limit` / `cpus` / `pids_limit` / `cap_drop` / `no-new-privileges`、healthcheck。
- [ ] T9 `builder/tests/`：正常构建、缺 build 脚本、脚本非零退出、pnpm 工程拒绝、超时、产物超限、`node_modules` 不进产物、**lockfile 不进产物**（后两条是「lockfile = 源码树」判据的前提，必须固定住）各一例。

## P2 后端编排

- [ ] T10 `domain` 加端口 `PluginBuilder`（`BuildRequest(versionId, packageName, version, sourceTarball)` → `BuildResult(tarball, packageManager, durationMs)`）与失败分类枚举（`retryable` / `terminal(code, reason)`）。
- [ ] T11 `infra` 加 `PluginBuilderHttpClient`：multipart、260s 读超时、错误码 → 分类映射、原因脱敏（复用 `PluginScannerAdapter` 的绝对路径正则与长度上限，抽成共享工具而不是复制粘贴）。
- [ ] T12 `PluginPackageIntakeService.prepare` 之后接 `PluginBuildDecision`，三个调用方各传自己的 `PackageOrigin`：`PluginPublishAppService`（`UPLOAD` / `GIT`）、`PluginRereleaseAppService`（`RERELEASE`）、registry 建版本链路（`REGISTRY`）；`PluginPublishAppService` 把判定结果传进 `PluginVersionAcceptService`。
- [ ] T13 `PluginPackageValidator`：入口检查可被显式跳过（`BUILD` 判定时跳过、构建后强制完整校验）；`PluginPackagePreviewService` 对 `BUILD` 追加 `PLUGIN_BUILD_REQUIRED` 提示而不是 400。
- [ ] T14 `PluginVersionAcceptService.createVersion` 分叉：`NO_BUILD` 原样保留；`BUILD` 走 Tx1（建版本 `BUILDING` + 写源码对象 + 建任务 + 审计），返回 `PluginSubmitAccepted(versionId, "BUILDING", 5000)`。
- [ ] T15 `PluginVersionStateService` 加构建相关方法：`claimBuildTasks`、`loadBuildVersion`、`applyBuiltArtifact`（Tx2）、`completeBuild`（Tx3）、`failBuild`（Tx4）。尾段复用 `releaseDirectlyAtAcceptance` / `openReviewIfNeeded` / `triggerScan`，不复制判定。
- [ ] T16 `openReviewIfNeeded` 加幂等守卫（已有 `PENDING` 任务则不建），这是 Tx3 可重入的前提；补一条单测覆盖「重入不产生第二个审核任务」。
- [ ] T17 `PluginBuildWorker`（`task/plugin/`）：认领 → 事务外调 builder → `tarballKey != null` 时跳过 Tx2 直接重做 Tx3 → 按分类重试/终态；配置项 `dshhub.plugin.build.*`（enabled、url、timeout、max-attempts、backoff、lease、interval-ms、batch-size）。
- [ ] T18 `POST .../build/retry` 接口与权限（与 `SecurityScanRetryAppService` 同一套身份判定），版本响应加 `buildError` / `buildAttempt`。

## P3 直发与状态清单

- [ ] T19 直发路径专项核对：`autoPublish` 版本构建成功后才 `releaseDirectlyAtAcceptance`；`PENDING_REVIEW`/`PUBLISHING` 由既有方法自己落，不在 worker 里手写状态；确认 `triggerScan` 对直发版本仍不回退状态。补两条单测：直发成功、直发构建失败（无代发任务、无审核任务）。
- [ ] T20 逐条核对 `design.md` §8 的清单：`JpaMyPluginQueryRepository`、`PluginVisibilityQueryRepository`、`PluginQueryService#lifecycleListPriority`、`PluginGovernanceService#REPLACEABLE_VERSION_STATUSES`（加 `BUILD_FAILED`，不加 `BUILDING`）、`SecurityScanRetryAppService`。
- [ ] T21 `source_payload.build` 写入（mode/reason/entryPath/packageManager/attempt），构建成功后补 `durationMs` / `sourceSha512` / `artifactSha512` / 镜像 digest 占位（若首版未传 digest，字段留空但键存在）。

## P4 前端与文档

- [ ] T22 `PLUGIN_IN_FLIGHT_STATUSES` 加 `BUILDING`；四语言 i18n 补 `BUILDING` / `BUILD_FAILED` 状态文案。
- [ ] T23 发布结果面板：`BUILDING` 显示「构建中，预计 1–3 分钟」并继续轮询；`BUILD_FAILED` 展示 `buildError` + 「重试构建」按钮；`plugin-error-codes.ts` 加 `PLUGIN_BUILD_*` 映射。
- [ ] T24 发布页提示改写，三种情况分开说：有 lockfile →「检测到源码工程（bun / npm），平台将自动构建并覆盖包内产物，约 1–3 分钟」；无 lockfile →「未检测到 lockfile，按已构建产物直接发布」；`UNBUILDABLE` → 缺哪个入口、要跑什么命令。pnpm / yarn 工程补「请上传构建产物」。
- [ ] T25 文档：`docs/security-scanning.md` 无需改；新增/更新插件发布相关文档（受理 → 构建 → 扫描 → 代发的时序），`.trellis/spec/backend/` 补「构建阶段不得在后端进程内执行作者代码」的约定，`README`/部署文档补 builder 服务与 `dshhub.plugin.build.*` 配置。

## P5 验证

- [ ] T26 单测：`PluginBuildDecisionTest`、`PluginBuilderHttpClientTest`（错误码映射 + 脱敏）、`PluginBuildWorkerTest`（终态/可重试/重入跳过 Tx2）、`PluginVersionAcceptServiceTest`（BUILD 分支建任务、NO_BUILD 不建任务）、`openReviewIfNeeded` 幂等。
- [ ] T27 端到端（本机 compose）：用 `@astron-team/skillhub-dsh@0.6.4` 的**源码仓库**跑一次完整构建；对照 `plugin_file` 与 npm 官方 tgz 的条目清单，确认产物结构一致、`lib/index.js` 存在。
- [ ] T28 回归：`NO_BUILD` 路径（`npm pack` 产物、npm 官方 tgz、registry 建版本、本站重发）与今天逐字节一致——`sha512`、`file_count`、扫描与代发时序不变，且不产生 `plugin_build_task`。
- [ ] T28b 「总是构建」专项：同一份源码树，提交前把 `lib/index.js` 改成一段可识别的旧内容，构建后 `plugin_file` 里必须是新构建的字节——证明入口存在也不会被跳过。
- [ ] T29 失败演练：停 builder、超时、脚本 exit 1、pnpm 工程，四种情况各自落到正确的终态与原因，且版本不会永久 `BUILDING`。
- [ ] T30 `make test-backend-app`（带 `-am`）+ 前端 `vitest` 定向全绿；记录通过/失败/未跑/环境阻塞四类结果。
