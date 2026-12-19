# Tasks: 服务端构建插件包（server-side-plugin-build）

> **已下线（2026-12-14，`5114695e`）**：本清单只是历史记录。被勾选项对应的实现大多已删除，
> 不要照着它恢复代码；当前契约见 [docs/28](../../../docs/28-plugin-build-and-publish.md)。

设计见 `design.md`。勾选只代表代码与定向验证完成，不代表全量验收。
开工前提：`dshhub.plugin.build.enabled` 默认 `false`，未开启时全链路行为与今天逐字节一致；每个阶段结束时都必须保持这一点。

## P0 契约与数据

- [x] T1 `PluginVersionStatus` 加 `BUILDING` / `BUILD_FAILED`；同步 `V10001__plugin_market.sql` 的 `ck_plugin_version_status`（10 → 12，只在合并迁移里改，不新增 ALTER）。
- [x] T2 `plugin_version` 加 `build_error VARCHAR(1000)`；实体加 `recordBuildFailure` / `markBuilding`，状态守卫集中在这里（`requireStatus` 扩展），不在 service 里散写。
- [x] T3 新表 `plugin_build_task`（见 `design.md` §5.1）+ 实体 `PluginBuildTask` + 仓储：`claimDispatchable(now, limit, owner, lease)`、`markDone`、`markRetry`、`markFailed`、`resetForRetry`。照 `PluginPackagePublishTask` 写，含乐观锁列。
- [x] T4 `PluginMarketContract` 加 `SOURCE_KEY_PREFIX = "plugin-sources/"` 与 `sourceObjectKey(versionId)`；同步 `PluginGovernanceService#purgeVersionArtifacts`、`PluginHardDeleteService`、`PluginStorageDeletionCompensationService` 的键清单（产物整包 + 源码行对象 + 源码 tarball 三类），否则删版本会留孤儿对象。
- [x] T4b `PluginVersionArtifactWriter` 拆成 `writeSource(versionId, entries, sourceTarball)`（写行 + 每文件对象 + 源码 tarball）与 `writeArtifact(versionId, builtTarball)`（只写 `tarballKey`，不产生行）；`Written` 拆成 `WrittenSource` / `WrittenArtifact`，后者额外带产物 `fileCount`/`totalSize`（由调用方传入的内存 entries 数出）。
- [ ] T4c 未发布版本的产物 TTL 清理：`BUILD_FAILED` / 拒绝 / 长挂起按 `updated_at + ttl` 清产物整包与源码 tarball，`tarballKey` 置空（不是留空对象键；确认 `PluginVersion` 上新增的 `clearArtifact` 而非复用 `recordArtifact`，后者应拒绝 null），源码行与对象保留到版本删除；补一条「置空后重试构建能从行重建快照」的单测。
- [x] T5 `PluginBuildDecision`（domain）：`NO_BUILD` / `BUILD` / `UNBUILDABLE`，输入是 `PackageOrigin`（`UPLOAD` / `GIT` / `RERELEASE` / `REGISTRY`，由调用方声明，不靠内容嗅探）+ `entries` + `metadata`；lockfile 识别（`bun.lock` / `bun.lockb` / `package-lock.json` / `pnpm-lock.yaml` / `yarn.lock`）；有 lockfile 时**无论入口是否存在都 `BUILD`**；入口声明解析复用 `PluginPackageValidator` 已有的归一化逻辑，不写第二份。
- [x] T5b 判定正交性单测：同一份 `entries` 上，去掉 lockfile 会从 `BUILD` 变 `NO_BUILD`、保留 lockfile 且入口存在仍是 `BUILD`；pnpm lockfile 命中后是 `BUILD` 而不是 `UNBUILDABLE`。

## P1 builder 容器

- [x] T6 新增 `builder/`：`Dockerfile`（`node:22-bookworm-slim` + 精确版本 bun + sha256 校验，非 root，`npx` 运行期禁用）、`server.mjs`（`POST /build`、`GET /health`）、`README.md`（契约、错误码、限额）。
- [x] T7 `server.mjs` 实现 `design.md` §6.2 的六步：解包（路径校验）→ 检测包管理器 → 安装 → 构建 → `pack` → 返回；超时用独立子进程 + 硬杀，输出只留尾部 4KB。
- [x] T8 `docker-compose.yml` 加 `builder` 服务：独立 network（不接 postgres/redis/minio）、`read_only` + `tmpfs /work`、`mem_limit` / `cpus` / `pids_limit` / `cap_drop` / `no-new-privileges`、healthcheck。
- [x] T9 `builder/tests/`：正常构建、缺 build 脚本、脚本非零退出、pnpm 工程拒绝、超时、产物超限、`node_modules` 不进产物、**lockfile 不进产物**（后两条是「lockfile = 源码树」判据的前提，必须固定住）各一例。

## P2 后端编排

- [x] T10 `domain` 加端口 `PluginBuilder`（`BuildRequest(versionId, packageName, version, sourceTarball)` → `BuildResult(tarball, packageManager, durationMs)`）与失败分类枚举（`retryable` / `terminal(code, reason)`）。
- [x] T11 `infra` 加 `PluginBuilderHttpClient`：multipart、260s 读超时、错误码 → 分类映射、原因脱敏（复用 `PluginScannerAdapter` 的绝对路径正则与长度上限，抽成共享工具而不是复制粘贴）。
- [x] T12 `PluginPackageIntakeService.prepare` 之后接 `PluginBuildDecision`，三个调用方各传自己的 `PackageOrigin`：`PluginPublishAppService`（`UPLOAD` / `GIT`）、`PluginRereleaseAppService`（`RERELEASE`）、registry 建版本链路（`REGISTRY`）；`PluginPublishAppService` 把判定结果传进 `PluginVersionAcceptService`。
- [x] T13 `PluginPackageValidator`：入口检查可被显式跳过（`BUILD` 判定时跳过、构建后强制完整校验）；`PluginPackagePreviewService` 对 `BUILD` 追加 `PLUGIN_BUILD_REQUIRED` 提示而不是 400。
- [x] T14 `PluginVersionAcceptService.createVersion` 分叉：`NO_BUILD` 原样保留（一次写整包 + 逐文件）；`BUILD` 走 Tx1（建版本 `BUILDING` + `writeSource` 写源码行与源码 tarball + 建任务 + 审计），返回 `PluginSubmitAccepted(versionId, "BUILDING", 5000)`。
- [x] T14b 源码受理限额：`PluginPublishProperties` 增加源码一套（5000 条 / 500 MiB / 单文件 32 MiB），与发布包上限分开注入；`PluginStagedFileListingResponse.Limits` 下发实际生效值，前端不硬编码。
- [x] T15 `PluginVersionStateService` 加构建相关方法：`claimBuildTasks`、`loadBuildVersion`、`applyBuiltArtifact`（Tx2，调 `writeArtifact` 并回写 `sha512`/`tarballSizeBytes`/产物 `fileCount`/`totalSize`）、`completeBuild`（Tx3）、`failBuild`（Tx4）。尾段复用 `releaseDirectlyAtAcceptance` / `openReviewIfNeeded` / `triggerScan`，不复制判定。
- [x] T16 `openReviewIfNeeded` 加幂等守卫（已有 `PENDING` 任务则不建），这是 Tx3 可重入的前提；补一条单测覆盖「重入不产生第二个审核任务」。
- [x] T17 `PluginBuildWorker`（`task/plugin/`）：认领 → 事务外调 builder → `tarballKey != null` 时跳过 Tx2 直接重做 Tx3 → 按分类重试/终态；配置项 `dshhub.plugin.build.*`（enabled、url、timeout、max-attempts、backoff、lease、interval-ms、batch-size）。
- [x] T18 `POST .../build/retry` 接口与权限（与 `SecurityScanRetryAppService` 同一套身份判定），版本响应加 `buildError` / `buildAttempt`。
- [x] T18b 文件浏览身份改内容指纹：`domain.shared` 提取 `PackageContentFingerprint`（算法同 `SkillFingerprint`），`domain.skill` 改为委托它（行为不变，补一条等价性单测）；`StagedFileListing.sha512` → `fingerprint`，`PluginStoredFileReader#listing` 由行计算；无行回退路径（`TarballContentSource`）由 entries 计算同一指纹；`PluginStagedFileIndexCache` 键改 `versionId:fingerprint`。
- [x] T18c `PluginRereleaseAppService#rebuildEntries` 改为读 `tarballKey` 解包（源码行已不能代表包内容），只改 `package.json#version` 后重新规范化；补「重发出来的包仍含 `lib/`」单测。

## P3 直发与状态清单

- [x] T19 直发路径专项核对：`autoPublish` 版本构建成功后才 `releaseDirectlyAtAcceptance`；`PENDING_REVIEW`/`PUBLISHING` 由既有方法自己落，不在 worker 里手写状态；确认 `triggerScan` 对直发版本仍不回退状态。补两条单测：直发成功、直发构建失败（无代发任务、无审核任务）。 —— 落地：`PluginVersionStateServiceTest#buildTailQueuesADirectPublishVersion`（直发版本尾段进代发队列、不建审核任务）、`PluginBuildWorkerTest#terminalFailureIsNotRetried`（构建失败不调 `applyBuildTail`，因此不会有代发任务或审核任务）。
- [x] T20 逐条核对 `design.md` §8 的清单：`JpaMyPluginQueryRepository`、`PluginVisibilityQueryRepository`、`PluginQueryService#lifecycleListPriority`、`PluginGovernanceService#REPLACEABLE_VERSION_STATUSES`（加 `BUILD_FAILED`，不加 `BUILDING`）、`SecurityScanRetryAppService`，以及制品口径带来的四处——`PluginStoredFileReader#listing`、`PluginStagedFileIndexCache`、前端 `review-files.tsx` / `review-detail`、`PluginRereleaseAppService`。 —— 落地：T23a 的状态 IN 列表、`lifecycleListPriority`、`REPLACEABLE_VERSION_STATUSES`（仅 `BUILD_FAILED`）、`PluginSecurityAuditController`/`SecurityScanRetryAppService`（`BUILD_FAILED` 不放行重扫）已逐条核对；制品口径四处随 T18b/T18c 完成；`PluginStorageDeletionCompensationPostgresTest` 的键集已补源码快照。
- [x] T21 `source_payload.build` 写入（mode/reason/entryPath/packageManager/attempt），构建成功后补 `durationMs` / `sourceFingerprint` / `artifactSha512` / `builderImageDigest` / `lockfileSha256` 占位（若首版未传 digest，字段留空但键存在）。 —— 落地：受理写 `mode/packageName/reason/packageManager/lockfile/entryPath/entryDeclaredBy/attempt`，`applyBuiltArtifact` 同事务补 `durationMs/artifactSha512/artifactFileCount/attempt/finishedAt`；`builderImageDigest` 预留键位（首版 builder 回报不含 digest 时留空）。

## P4 前端与文档

- [x] T22 `PLUGIN_IN_FLIGHT_STATUSES` 加 `BUILDING`；四语言 i18n 补 `BUILDING` / `BUILD_FAILED` 状态文案。
- [x] T23 构建状态的唯一落点是详情页生命周期卡（`plugin-detail.tsx`，仅 `canManageLifecycle`），**不另造发布结果面板、不往扫描摘要卡里塞**：`BUILDING` → 「待审核版本」格显示 `v{{version}} 构建中`（副行「预计 1–3 分钟」），动作区不渲染按钮，5s 轮询靠 `PLUGIN_IN_FLIGHT_STATUSES` 自动恢复；`BUILD_FAILED` → 该格显示「构建失败」+ 脱敏 `buildError`（两行截断 + `title` 全文），动作区（分隔线下方，与可见性 / 生命周期控件 / 删除同列）出现「重试构建」按钮，调 retry 接口并在成功后 invalidate 详情与版本列表。`plugin-error-codes.ts` 加 `PLUGIN_BUILD_*` 映射。
- [x] T23a 前置：确认 `JpaMyPluginQueryRepository` / `PluginVisibilityQueryRepository` 的 IN 列表已含两状态，`ownerPreviewVersion` 能带回 `BUILDING` / `BUILD_FAILED`——漏了的表现是「构建失败但生命周期卡只显示『暂无待审核版本』」，按钮无处挂。
- [x] T23b 审核文件页：queryKey 从 `listing.sha512` 换成 `listing.fingerprint`；头部展示内容指纹与「源码 N 个文件 / M MB」；新增产物摘要区（`artifactSha512`、入口文件、产物文件数/大小、builder 镜像 digest），让审核员能对上「这份源码 → 这份产物」。
- [x] T24 发布页提示改写，三种情况分开说：有 lockfile →「检测到源码工程（bun / npm），平台将自动构建并覆盖包内产物，约 1–3 分钟」；无 lockfile →「未检测到 lockfile，按已构建产物直接发布」；`UNBUILDABLE` → 缺哪个入口、要跑什么命令。pnpm / yarn 工程补「请上传构建产物」。 —— 落地说明：预检只回 `buildRequired` 布尔（契约不含包管理器），因此「有 lockfile」分支不点名 bun / npm，写成「检测到源码工程（package.json 与 lockfile）……最终分发的是构建产物」；「无 lockfile」分支写「按你上传的产物原样上架」。`UNBUILDABLE` 的原因（缺哪个入口 / pnpm 工程）由服务端 `msg` 拼出，前端对 `PLUGIN_PACKAGE_BUILD_REQUIRED` 采用服务端原文（`PLUGIN_SERVER_COPY_CODES`），不再显示通用码表句。pnpm / yarn 判为 `BUILD` 是既有刻意取舍（`PluginBuildDecisionTest` 固定），故其提示在 builder 的 400 原因里，而不是预览 400。
- [x] T25 文档：`docs/security-scanning.md` 无需改；新增/更新插件发布相关文档（受理 → 构建 → 扫描 → 代发的时序），`.trellis/spec/backend/` 补「构建阶段不得在后端进程内执行作者代码」的约定，`README`/部署文档补 builder 服务与 `dshhub.plugin.build.*` 配置。 —— 落地：新增 [docs/28-plugin-build-and-publish.md](../../../docs/28-plugin-build-and-publish.md)（时序、判定表、存储口径、双哈希、状态机增量）并挂进 docs 索引；新增 [.trellis/spec/backend/plugin-build.md](../../../.trellis/spec/backend/plugin-build.md) 并在后端规范索引与 AGENTS.md 登记「后端进程内不执行作者代码」；`docs/09-deployment.md` 增 §12（builder 服务、网络隔离、`DSHHUB_PLUGIN_BUILD_*`、上线顺序）；`application.yml` 补 `dshhub.plugin.build` 段与默认值。

## P5 验证

- [x] T26 单测：`PluginBuildDecisionTest`、`PluginBuilderHttpClientTest`（错误码映射 + 脱敏）、`PluginBuildWorkerTest`（终态/可重试/重入跳过 Tx2）、`PluginVersionAcceptServiceTest`（BUILD 分支建任务、NO_BUILD 不建任务）、`openReviewIfNeeded` 幂等。 —— 已落地：`PackageContentFingerprintTest`(7)、`PluginBuilderHttpClientTest`(11，进程内 HttpServer 验协议与错误分类)、`PackageReasonRedactorTest`(8)、`PluginBuildWorkerTest`(7)、`PluginBuildRetryServiceTest`(7)、`openReviewIfNeeded` 幂等(1)、`buildTail` 直发(1)、`PluginVersionAcceptServiceTest`(3)。**受理分叉的三例**：BUILD → 状态 `BUILDING`、写 `writeSource` + `writeSourceTarball` 且 `write` 从未被调、不建审核 / 不直发 / 不触发扫描、任务行冻结 `maySubmit` 与 grant、`source_payload.build` 含指纹与 lockfile 摘要；NO_BUILD → 写整包、照旧开审 + 触发扫描、`save(buildTask)` 从未被调、载荷里没有 `build` 键（写一条空记录会让人以为构建跑过）；直发源码树 → 受理时不上架、不扫描、任务里不多出 grant。
- [x] T26b 前端测试（`plugin-detail.test.tsx`）：`BUILDING` 时生命周期卡显示「构建中」且**没有**重试按钮；`BUILD_FAILED` 时显示失败原因 + 「重试构建」，点击只发一次 retry 请求；`canManageLifecycle=false` 的用户看不到这两个状态与按钮。 —— 落地：`plugin-detail.test.tsx` 三例（`BUILDING` 无按钮且无「撤销审核」；`BUILD_FAILED` 显示原因 + 点击只发一次 `retryPluginBuild(ns, slug, version)`；`canManageLifecycle=false` 整卡不可见）。
- [ ] T27 端到端（本机 compose）：用 `@astron-team/skillhub-dsh@0.6.4` 的**源码仓库**跑一次完整构建；断言两侧形态不同——`plugin_file` 是 312 条源码（含 `src/`、`test/`、`bun.lock`），产物整包是 112 条（含 `lib/index.js`），且 `sha512` 与重新归一化的字节一致。 —— **部分完成 / 该仓库不可独立构建**。已核实的部分是两侧形态：库里那份提交（version 1）确实是 312 条源码，**没有 `lib/`**（这正是当初「卡在扫描中」的根因——源码树被当产物扫），而 npm 上 0.6.4 的正式产物是 **112 条**（`lib/index.js`、`lib/local-core.js`、`lib/types/**`，无 `src/`），两侧数字与形态都对得上。**没跑成的是「在流水线里把这个仓库构建出来」**：`scripts/build.ts` 会 `resolve(root, '../../cli')` 并 import `./build-core.js`，即它只能在 monorepo（`packages/plugin` + `cli`）里跑，单包提交必然 `build_failed`；这是作者侧的仓库结构约束，不是流水线缺陷，也与「构建失败不回退作者产物」一致。**这一趟跑出两个真实缺陷并已修**（详见 T30）。完整的 `BUILD` 端到端用合成源码树跑通（`happy` 场景：源码 7 条 / 产物 3 条，产物只含 `files` 白名单），真实规模的产物侧由 T28 的 `realpkg` 场景覆盖（112 条）。
- [x] T28 回归：`NO_BUILD` 路径（`npm pack` 产物、npm 官方 tgz、registry 建版本、本站重发）与今天逐字节一致——`sha512`、`file_count`、扫描与代发时序不变，且不产生 `plugin_build_task`；`plugin_file` 仍是提交的产物（语义只是改名，不是改内容）。 —— 落地：`nobuild` 场景（合成产物）：受理仍是 `DRAFT`、`plugin_build_task` 0 条、`source_payload` 无 `build` 键、`plugin_file` 3 条 = 产物 3 条、发布的字节就是提交的字节、载荷里不塞包名；`realpkg` 场景（npm 上 0.6.4 的真实 112 文件产物）：0 任务、0 build 记录、`plugin_file` 112 条 = `file_count` 112、产物含 `lib/index.js` 且不含 `src/`。产物 `sha512` 与归档字节一致由 `happy` 场景逐字节校验（重算存储对象 sha512 与版本行比对）。
- [x] T28b 「总是构建」专项：同一份源码树，提交前把 `lib/index.js` 改成一段可识别的旧内容，构建后**产物整包里**必须是新构建的字节，而 `plugin_file` 里仍是作者提交的旧内容——这一条同时证明「入口存在也不跳过构建」和「源码/产物分离」。 —— 落地：`happy` 场景。提交的树含 `package-lock.json` 与 `lib/index.js`（内容 `STALE-COMMITTED-OUTPUT`），构建脚本把 `lib/index.js` 写成 `BUILT-BY-SERVER`。结果：受理即 `BUILDING`（入口存在也没跳过构建）；产物整包里是 `BUILT-BY-SERVER`、**不含**旧内容；`plugins/{id}/lib/index.js` 与 `plugin-sources/{id}/package.tgz` 里仍是旧内容；产物 3 条 / 源码 7 条（含 `src/`、`test/`、lockfile）。
- [x] T29 失败演练：停 builder、超时、脚本 exit 1、pnpm 工程，四种情况各自落到正确的终态与原因，且版本不会永久 `BUILDING`。 —— 落地（`run.sh` 的 `down` / `slow` / `fail` / `pnpm` 场景，四种都断言：终态 `BUILD_FAILED`、原因点名病根、原因不含容器路径、`tarball_key` 为空、任务行 `FAILED`）：
  - 停 builder → `the build service is unreachable; retry after it recovers`；
  - 超时（把容器预算临时压到 20s，脚本睡 60s）→ `the build exceeded the time budget; retry shortly`，跑完已把预算恢复 240s；
  - `exit 7` → `build_failed: build script exited with code 7`（带日志尾部，无绝对路径）；
  - pnpm → `unsupported_package_manager: detected a pnpm project; upload the built package instead`。**注意**：pnpm 在受理时被判为 `BUILD`（`PluginBuildDecisionTest` 固定的刻意取舍），因此它的终态是 `BUILD_FAILED` 而不是 `UNBUILDABLE`。
  - 另外补了 `retry` 场景：对失败版本调 `POST .../build/retry` → 200、回 `BUILDING`、构建成功、旧原因清空、任务重置后一次 `DONE`（证明「不会永久 BUILDING」的正向出口）。
  - 演练期间后端用 `DSHHUB_PLUGIN_BUILD_MAX_ATTEMPTS=1`（避免每例等 30s×N 退避），演练结束后恢复默认。
- [x] T30 `make test-backend-app`（带 `-am`）+ 前端 `vitest` 定向全绿；记录通过/失败/未跑/环境阻塞四类结果。 —— 已跑 `make test-backend-app`（2295 例，14 failures / 4 errors）。其中 3 例由本次改动引入并已修：`PluginVersionArtifactWriterTest`×2（拆分后 `write()` 未清理已落的整包——代码已补，回滚登记现在是两条）、`PluginVersionStateServiceTest` 新增用例的桩补 `findById`。`PluginStorageDeletionCompensationPostgresTest` 的键集补 `plugin-sources/{id}/package.tgz`。剩余为既有红：`SkillControllerTest`（`/api/v1/plugins/submissions` 在 HEAD 已不存在，`OpenApiConfig` 提前返回、schema 不生成）、`SkillLifecycleControllerTest`×7（archive 响应已无 `skillId`）、`S17InstallPromptContractTest`（HEAD 的 DTO 已有 `fileCount`，测试清单未跟）、`JpaMyPluginQueryRepositoryTest` / `PluginMarketLabelFilterTest`（H2 侧：native query 未打桩、测试 DDL 里从来没有 `review_task` 表）、`PluginStorageDeletionCompensationPostgresTest` 之外的 `PostgresVersionCompatibilityTest` / `NotificationEmailSchedulingIsolationTest`（环境相关，未逐条追因）。插件/构建切片 491 例复跑后仅剩上述 2 例 H2 既有红。前端 `vitest` 全量：2269 例，唯一失败是分析清单行号漂移，已用 `node web/scripts/analytics-manifest.mjs --write` 重生成后转绿；`tsc --noEmit` 仅剩 `client.ts` 的 `/api/web/suites/{suiteId}/archive`（HEAD 的生成类型也缺这条路径）。

  后续追加（本轮）：
  - **通过**：`PluginVersionAcceptServiceTest` 3 例（T26 的缺口已补，BUILDING / NO_BUILD / 直发三支）；builder `harness.mjs` **9/9**（7 例既有 + `manyFiles`、`listingTooLarge`、`osTempDir` 三例中前两例为缺陷回归，实际是 9 条用例全绿）；端到端 8 个场景：`happy` 16/16、`nobuild` 7/7、`realpkg` 7/7、`fail` 5/5、`pnpm` 5/5、`slow` 5/5、`down` 5/5、`retry` 5/5，共 **55 条断言全绿**。
  - **未跑**：T27 的「真实仓库跑出 112 条产物」——该仓库构建脚本依赖 monorepo（见 T27）。
  - **环境相关**：端到端需要本机 compose（postgres/redis/minio/verdaccio/scanner + builder）与后端（构建无开关，源码树恒构建）；对象存储本次用 `provider=local`（`D:/tmp/dshhub-storage`），产物/源码/源码快照三类对象直接从磁盘核对，与 S3 口径的差异只在读取方式。

## P6 端到端跑出来的两个真实缺陷（已修）

- [x] T31 builder 条目清单被日志缓冲截断：`run()` 给 `tar -tzf` 的清单也套了「只留尾部 8 KiB」的日志缓冲。真实仓库（312 个文件 → 清单 ~15 KiB）被截断后，首个「条目名」是半行，`--strip-components` 判定落空成 0，`package/` 没剥掉，于是包管理器检测在错误的目录里找不到 lockfile（回退 npm），`npm ci` 再报一个与真实原因无关的 `install_failed`。**这是「源码树永远能被构建」这个功能主场景上的缺陷**：合成用例只有 7 个文件，命中不了。修法：`run()` 增加 `captureLimit`（默认仍是日志尾部），清单单独走 `DSHHUB_BUILDER_MAX_LISTING_BYTES`（默认 4 MiB）且**一旦截断就 `too_many_entries` 拒绝**——截断清单同时会让越界路径检查只看得到尾部，宁可拒绝也不用没检查过的清单解包。回归：`harness.mjs` 的 `manyFiles`（400 个文件）与 `listingTooLarge`（把上限压到 40 字节断言 413）。
- [x] T32 构建脚本用 `os.tmpdir()` 直接 EROFS：根文件系统只读、只有 `/work` 是 tmpfs，真实插件的 `mkdtemp(join(tmpdir(), 'skillhub-dsh-build-'))` 立刻 `EROFS`。修法：`TMPDIR` / `TMP` / `TEMP` 指向**本请求目录下的 `tmp/`**（按请求隔离，不用共享 `/tmp`，否则两个构建的临时文件互相可见）。回归：`harness.mjs` 的 `osTempDir`。

两条都是端到端才暴露的：单元测试与合成夹具（7 个文件、不写临时目录）都覆盖不到。
