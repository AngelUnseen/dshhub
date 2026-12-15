# Design: 服务端构建插件包（server-side-plugin-build）

## 1. 边界：谁执行代码

改造后整条链路的执行者分工如下，这是本设计的出发点：

| 环节 | 形态 | 是否执行作者代码 | 读到的字节 |
|---|---|---|---|
| 受理 | 后端进程内，纯解析 | 否 | 上传/克隆得到的源码树 |
| **构建（新增）** | **独立 builder 容器，HTTP** | **是**（install + build 脚本） | 源码 tarball |
| 扫描 | 独立 scanner 容器，HTTP | 否（只读字节 + 静态/LLM） | 构建后 tarball |
| 代发 | 后端进程内，HTTP `PUT /{name}` | 否 | 同一份构建后 tarball |

代发能在进程内做，是因为它只发字节；构建不能，因为它执行字节。因此构建必须有自己的笼子，而**后端只做编排，永不亲自执行别人的代码**。

## 2. 构建判定（源码入口总是构建）

判定放在 `PluginPackageIntakeService` 之后、`PluginPackageValidator#requireValid` 之前，输入是 `entries` + `metadata` + `submissionSource`：

```
PluginBuildDecision decide(origin, entries, metadata)
  ├─ NO_BUILD            origin = REGISTRY / RERELEASE
  │                      或 origin = UPLOAD|GIT + 无 lockfile + 入口已存在
  ├─ BUILD               origin = UPLOAD|GIT + 有 lockfile（入口存在与否都构建）
  │                      origin = UPLOAD|GIT + 无 lockfile + 入口缺失 + 有 scripts.build
  └─ UNBUILDABLE(reason) origin = UPLOAD|GIT + 入口缺失 + 无 build 脚本
```

四条判据各自的理由：

- **来源优先，且由调用方声明而非嗅探**：判定入口带一个 `PackageOrigin`（`UPLOAD` / `GIT` / `RERELEASE` / `REGISTRY`）。`REGISTRY`（从 registry 下载）与 `RERELEASE`（`PluginRereleaseAppService` 从本站已有版本读回）拿到的字节已经是产物，再构建一次既无源码也无意义，直接 `NO_BUILD`。之所以不靠内容推断：重发时 `source` 恒为 `ZIP`、`submissionSource` 继承源版本，与首次上传在字段上无法区分，靠 lockfile 猜会让「重发一个带 lockfile 的历史版本」意外走进构建。
- **lockfile 是「源码树」的信号**：`bun.lock` / `bun.lockb` / `package-lock.json` / `pnpm-lock.yaml` / `yarn.lock` 命中即视为源码树，**即使包内已有声明的入口也构建**——这正是「总是构建」的落点，用来覆盖仓库里提交的陈旧 `../../../.workbuddy/dist`。判据成立的前提是 `npm pack` / `bun pm pack` 不把 lockfile 打进产物，这一点必须在 builder 侧的测试里固定住（T9），否则判据会漂。
- **无 lockfile 的兜底构建**：入口缺失 + 有 `scripts.build` 时仍然构建一次（非 frozen 安装），否则这类包今天无解。
- **pnpm / yarn 仍是 `BUILD`**：它确实是源码树，隐藏这个事实只会给出更差的提示。builder 会以 `unsupported_package_manager` 终态拒绝，文案是「检测到 pnpm 工程，请上传构建产物」，比「缺入口」准确。
- **入口声明来源**与 `validateEntry` 完全一致（`exports` 字符串、`exports["."]`、`exports["."].default`、`main`、`dsh.main`），复用同一份解析，不另写一套。
- `NO_BUILD` 时链路与今天逐字节相同：不建构建任务、不写源码对象、状态不含 `BUILDING`。
- `UNBUILDABLE` 在受理与预检时返回 400 `error.plugin.publish.buildRequired`（`PLUGIN_PACKAGE_BUILD_REQUIRED`），`details.reason` 带「缺哪个入口 / 谁声明的 / 没有 build 脚本」，同一句还作为消息参数填进本地化文案的 `{0}`。
- ~~构建关闭（`dshhub.plugin.build.enabled=false`）时，`BUILD` 降级为 `UNBUILDABLE`~~：**该开关已删除**（见文末修订）。判定只看包内容；builder 不可用属于 `BUILD_FAILED`（可重试），不是 `UNBUILDABLE`。

判定结果写入 `plugin_version.source_payload.build`：

```json
{"mode": "server", "packageName": "@scope/demo", "reason": "LOCKFILE_PRESENT",
 "packageManager": "bun", "lockfile": "bun.lock", "entryPath": null,
 "entryDeclaredBy": null, "attempt": 1, "durationMs": 0, "artifactSha512": ""}
```

### 落地偏差（实施时对齐真实契约，非改语义）

- `UNBUILDABLE` 的错误码落地为 `PLUGIN_PACKAGE_BUILD_REQUIRED`（新增 `PACKAGE` 族），
  `details.reason` 放的是**服务端已本地化的一句话**（缺哪个入口 / 是不是 pnpm 工程 / 构建开关关闭），
  不是结构化的 `entryPath` + `packageManagerHint`：后者要求前端再拼一次句子，等于两份文案。
  前端对这条码采用服务端原文（`PLUGIN_SERVER_COPY_CODES`），其余稳定码仍用码表。
- 预检响应新增 `buildRequired`（布尔），**不含包管理器名**：页面只说「会构建」与「原样上架」两种情况，
  不点名 bun / npm——点了名就得维护第二份「支持哪些包管理器」的清单。
- `source_payload.build` 额外带 `packageName`：`archive` / `git` 载荷顶层没有包名，
  worker 没有它就既盖不出构建请求、也无法核对产物坐标。
- 构建失败重试的语义收窄为「只有 `BUILD_FAILED` 可重试，`BUILDING` 幂等 200」，其余 409
  （`PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE`）。

## 3. 状态机

新增两个状态，其余状态语义不变：

```
                    ┌─────────── NO_BUILD ───────────┐
受理 ──判定─────────┤                                ├──→ UPLOADED / PENDING_REVIEW （今天的行为）
                    └── BUILD ──→ BUILDING ──成功────┘
                                     │
                                     └──失败──→ BUILD_FAILED ──重试──→ BUILDING
```

`BUILDING` 与 `BUILD_FAILED` 都是**未对外存在**的状态：不进索引、不生成下载、不参与 latest 指针、不允许被代发。

### 3.1 三条受理分支在构建后的走向

受理尾段的判定（`autoPublish` / `visibility` / 是否开审核 / 是否触发扫描）**位置整体后移到构建成功之后**，判定条件一字不改，只是搬到 `PluginBuildWorker` 里执行：

| 受理分支 | 建版本时 | 构建成功后 | 构建失败 |
|---|---|---|---|
| `PRIVATE` | `BUILDING` | `→ UPLOADED` → `triggerScan` → `SCANNING` | `BUILD_FAILED` |
| 公开 / 空间可见（需审核） | `BUILDING` | `→ PENDING_REVIEW` + 建审核任务 → `triggerScan` → `SCANNING` | `BUILD_FAILED`，不建审核任务 |
| 直发（会话 `SUPER_ADMIN`，`autoPublish=true`） | `BUILDING` | `→ UPLOADED` → `releaseDirectlyAtAcceptance()` → `PUBLISHING`（需代发）或 `PUBLISHED`（npm 来源）；`triggerScan` 按既有规则不回退状态 | `BUILD_FAILED`，**无代发任务、未上架** |

直发路径的关键约束：

- `releaseDirectlyAtAcceptance` 内部走 `requireAvailablePackage` → `queueInternalPublication`（要求状态是 `PENDING_REVIEW`/`UPLOADED`/`PUBLISH_FAILED`）或 `markPublished`，所以必须先落 `UPLOADED` 再调用，顺序与今天的 `createVersion` 一致。
- 直发版本**在构建完成前对外不可见**。这是有意接受的行为变化：今天填完表单即上架，改造后要等构建；前端必须把 `BUILDING` 呈现为「构建中，完成后自动上架」，而不是「发布成功」。
- 扫描对直发版本仍是**上架后审计**（`triggerScan` 遇到 `isAutoPublish()` 或 `PUBLISHED` 不回退状态），保持与技能侧同构。

### 3.2 `BUILD_FAILED` 的重试与替换

- 手动「重试构建」：`BUILD_FAILED → BUILDING`，任务行 `attempt_count` 归零、`next_attempt_at=now`、`last_error` 清空。
- 同坐标重传：把 `BUILD_FAILED` 加入 `PluginGovernanceService.REPLACEABLE_VERSION_STATUSES`（与 `DRAFT`/`SCAN_FAILED`/`UPLOADED`/`REJECTED` 同义——从未对外存在过）。
- `BUILDING` **不**可替换：正在跑的构建不能被静默顶掉。同坐标重传返回既有 409，`existingStatus=BUILDING`，前端据 `status` 提示「该版本正在构建」。

## 4. 受理流程改造

`PluginVersionAcceptService.createVersion` 今天在一个事务里做完：建版本 → 写整包与逐文件 → 冻结元数据 → 开审核/直发 → 触发扫描。改造后按判定分叉：

```
createVersion(pkg, decision, ...)
  ├─ NO_BUILD  （原样保留今天的全部代码：write(整包 + 逐文件行)）
  └─ BUILD
       Tx1  建版本（status=BUILDING）
            + writeSource：写源码逐文件行 + 每文件对象 + 源码 tarball（构建输入）
            + 建 plugin_build_task（快照自动发布资格 / maySubmit）
            + 审计 PLUGIN_BUILD_SCHEDULED
            → 返回 PluginSubmitAccepted(versionId, "BUILDING", 5000)
       构建成功
       Tx2  writeArtifact：只写构建后 tarball（不产生行）
            + recordArtifact（sha512 / tarballSize / 产物 fileCount、totalSize）+ freezeMetadataSnapshot
            + status UPLOADED
       Tx3  按 §3.1 的表执行尾段（release / openReview / triggerScan）
       构建失败
       Tx4  status BUILD_FAILED + build_error + 审计 PLUGIN_BUILD_FAILED
```

拆成三个事务的理由，逐条对应一个已知失败模式：

- **Tx1 与 Tx2 必须分开**：写对象要按 `versionId` 生成键，而两者之间隔着分钟级构建。源码对象在 Tx1 内写完（请求内、体积可控），产物对象在 Tx2 写；同事务会把连接占住整段构建时间，且 `PluginVersionArtifactWriter` 的回滚清理由 `TransactionSynchronizationManager` 注册，长事务期间无法及时释放。版本行本身就是天然的锚点。
- **Tx2 与 Tx3 必须分开**：`releaseDirectlyAtAcceptance` 会读 `requireAvailablePackage` 并写 `plugin_publication_task`，`triggerScan` 会写 `security_audit` + `scan_task_outbox`。把它和写对象放在一起，会让「对象写成功、尾段失败」变成不可恢复态。
- **可恢复点**：worker 重入时用 `version.tarballKey != null` 判断「构建已完成」，跳过 Tx2 直接重做 Tx3。因此 Tx3 的每一步必须幂等：
  - `releaseDirectlyAtAcceptance` 天然幂等（状态守卫）；
  - `openReviewIfNeeded` 需加一条守卫：同一版本已有 `PENDING` 审核任务则不再创建（`ReviewTaskRepository#findBySubjectTypeAndSubjectVersionIdAndStatus` 已存在）；
  - `triggerScan` 天然幂等（每轮一行审计 + 一次 outbox）。

### 4.1 `PluginSubmitAccepted` 的状态

`PluginSubmitAccepted.of()` 当前硬编码返回 `DRAFT`（与「受理即落终态起点」的现状已不符）。改为返回真实状态，构建路径返回 `BUILDING`，`pollAfterMs` 用 5000。

### 4.2 预检

`PluginPackagePreviewService.preview` 也走 `PluginPackageValidator`，源码包会因缺入口被拒。改为：判定为 `BUILD` 时在 `warnings` 里追加 `PLUGIN_BUILD_REQUIRED`（前端渲染成「平台将自动构建，约需 1–3 分钟」），不返回 400；判定为 `UNBUILDABLE` 时仍返回 400。

## 5. 构建任务队列

### 5.1 表

```sql
CREATE TABLE plugin_build_task (
    id                  BIGSERIAL PRIMARY KEY,
    plugin_version_id   BIGINT NOT NULL UNIQUE REFERENCES plugin_version(id) ON DELETE CASCADE,
    status              VARCHAR(16) NOT NULL,          -- PENDING / CLAIMED / DONE / FAILED
    attempt_count       INT NOT NULL DEFAULT 0,
    lease_owner         VARCHAR(128),
    lease_until         TIMESTAMPTZ,
    next_attempt_at     TIMESTAMPTZ NOT NULL,
    last_error          VARCHAR(1000),
    auto_publication_grant UUID,                       -- 提交时快照，构建后用于开审核
    may_submit          BOOLEAN NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    entity_version      BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX ix_plugin_build_task_dispatch ON plugin_build_task (status, next_attempt_at);
```

为什么是表 + worker 而不是 Redis Stream：构建是 1–3 分钟的分钟级外部调用，Stream 的 pending/重投语义要在长任务期间反复 reclaim（扫描已经因此需要在 `SCAN_FAILED` 前等一小时）。表 + 租约的语义更直接：认领即写 `lease_until`，到期可被别的副本接管，`attempt_count` 是唯一的重试事实。`plugin_publication_task` 已经是这套形态，照抄即可。

### 5.2 worker

`PluginBuildWorker`（`task/plugin/`，与 `PluginPackagePublishTask` 同包同形）：

```
@Scheduled(fixedDelay = build.interval-ms, scheduler = 插件专用调度器)
dispatch():
  tasks = state.claimBuildTasks(owner, batchSize)     // 短事务：认领 + 租约
  for task in tasks:  build(task)                     // 事务外做外部调用
```

`build(task)` 的步骤与失败处理：

| 步骤 | 失败归类 |
|---|---|
| 取源码对象 → 临时目录 | 对象缺失 = 终态（`PLUGIN_BUILD_SOURCE_MISSING`） |
| 调 builder | 连接失败/超时/5xx = 可重试；4xx 业务码 = 终态 |
| 解析返回 tarball → entries（`TarGzPackageReader` + `PluginPublishProperties`） | 超限/不可解 = 终态 |
| `metadataParser.parse`：`name@version` 必须与版本行一致 | 不一致 = 终态（构建脚本改写了包名/版本） |
| `validator.requireValid(entries, metadata)`（**含入口检查**） | 不通过 = 终态 |
| Tx2 写制品 | 异常 = 可重试（幂等：已写则覆盖同键） |
| Tx3 尾段 | 异常 = 可重试（`tarballKey != null` 时跳过构建重做尾段） |

可重试失败按 `next_attempt_at` 退避（默认 30s、60s），`attempt_count > max-attempts` 后落终态。

### 5.3 并发

builder 一次只跑一个构建（与 scanner 的 `MAX_CONCURRENT_PLUGIN_SCANS=1` 同思路），`batch-size` 默认 1，认领后串行处理。并发度由副本数而非线程数扩展。

## 6. builder 契约

### 6.1 HTTP

```
POST /build                       Content-Type: multipart/form-data
   package : <source tarball bytes>      规范化后的源码包（带 package/ 前缀）
   meta    : {"versionId":1,"packageName":"...","version":"1.0.0"}   仅用于日志

200 application/gzip               body = 构建后 tarball（npm pack 语义）
   X-Dshhub-Package-Manager: bun|npm
   X-Dshhub-Build-Duration-Ms: 84213
   X-Dshhub-Package-Name / X-Dshhub-Package-Version

4xx/5xx application/json
   {"code":"build_failed","message":"tsc exited with 2","log":"<尾部 4KB>"}
```

错误码与重试映射（后端 `PluginBuilderHttpClient` 负责翻译，与 `PluginScannerService` 的错误分类同层）：

| code | HTTP | 语义 | 重试 |
|---|---|---|---|
| `busy` | 503 | 构建位已占满 | 是 |
| `registry_unreachable` | 502 | 依赖源不可达 | 是 |
| `build_timeout` | 504 | 超预算 | 是 |
| `internal` | 500 | 构建器自身异常 | 是 |
| `unsupported_package_manager` | 400 | pnpm / yarn 工程 | 否 |
| `install_failed` | 422 | 依赖安装非零退出 | 否 |
| `build_script_missing` | 400 | 与判定不一致（防御） | 否 |
| `build_failed` | 422 | 构建脚本非零退出 | 否 |
| `pack_failed` | 422 | 打包失败 | 否 |
| `output_too_large` | 413 | 产物超发布包上限 | 否 |

终态原因的脱敏规则沿用 `PluginScannerAdapter#packageFailureReason` 的做法：去掉容器内绝对路径（替换为 `<package>`）、去换行、单条 200 字、整句 400 字，因为它会写进 `security_audit.failure_reason` 与界面。构建日志只留尾部若干行，且同样脱敏。

### 6.2 容器内流程

```
1. 解包到 /work/src（复用与 SafeZipExtractor 同规则的路径校验，拒 .. / 绝对路径 / 符号链接逃逸）
2. 检测包管理器：bun.lock|bun.lockb → bun；package-lock.json → npm；pnpm-lock.yaml|yarn.lock → 拒绝
3. 安装：bun install --frozen-lockfile / npm ci（无 lockfile 时降级为非 frozen）
4. 构建：package.json 有 scripts.build → bun run build / npm run build
5. 打包：bun pm pack --destination /work/out 或 npm pack --pack-destination /work/out
6. 返回 /work/out/*.tgz 字节，清理 /work
```

第 5 步用包管理器自带的 pack，而不是自己实现 `files`/`.npmignore` 过滤：`files` 语义、总是包含 `package.json`/README/LICENSE、排除 `node_modules`，这些规则写错一次就是制品错、审计链错。

### 6.3 镜像与运行约束

- 基础镜像 `node:22-bookworm-slim`（与 scanner 的 Node 大版本一致），bun 按**精确版本 + sha256** 安装，`npx` 运行期禁用——沿用 scanner Dockerfile 的供应链做法。
- 运行：非 root（uid 1000）、`read_only: true` + `tmpfs /work:size=4g`、`cap_drop: ALL`、`security-opt no-new-privileges`、`mem_limit 2g`、`cpus 2`、`pids_limit 512`。
- 网络：独立 compose network，**不接入** postgres/redis/minio；出口需能到 npm registry（内网私服或公网）。出口白名单不在首版范围内，见 §10。
- 超时：容器内 `DSHHUB_BUILDER_BUILD_TIMEOUT_SECONDS=240` 硬杀子进程；后端 HTTP 读超时 260s，留 20s 余量。

## 7. 产物与对账

### 7.1 存储形态

| | 源码（作者提交的字节） | 产物（构建输出的字节） |
|---|---|---|
| 逐文件行 + 每文件对象 | ✅ `plugin_file` + `plugins/{versionId}/...` | ❌ 不写行、不展开 |
| 整包 tarball | 仅构建输入（可从行重建） | ✅ `tarballKey`，扫描与代发唯一字节来源 |

- 构建返回的 tarball **必须重新归一化**：`TarGzPackageReader.read → NpmTarballNormalizer.normalize`。归一化排序条目、把 mtime/uid/gid 归零，因此同一份构建输出 → 同一个 sha512。
- `version.tarballKey` / `sha512` / `tarball_size_bytes` 取**构建后**的值；`file_count` / `total_size` 也在规范化时从内存 entries 数一遍，**不落行**。这样版本行展示的仍是「用户装到本地的东西」，而审核页的文件树来自源码行。
- `plugin_file` 的语义是**作者提交的字节**，不是「发布包成员」：
  - `BUILD` 路径 → 源码树（`src/`、`test/`、lockfile 都在）；
  - `NO_BUILD` 路径 → 作者提交/registry 拉取的产物（与今天完全一致）；
  - `plugin_file` 的类注释、API 文档与前端文案都要按这个语义改写，否则后来人看到 312 个 `.ts` 会以为存错了。
- `PluginVersionArtifactWriter` 拆成两个方法，不再假设「整包与逐文件同源」：
  ```
  writeSource(versionId, sourceEntries, sourceTarball) → 写行 + 每文件对象（+ 源码 tarball）
  writeArtifact(versionId, builtTarball)               → 只写 tarballKey，不产生任何行
  ```

### 7.2 两份字节的身份

| 身份 | 值 | 用途 | 什么时候产生 |
|---|---|---|---|
| 源码内容指纹 | `sha256:…`（`path:sha256` 排序派生） | 文件浏览头部、清单缓存键、审核记录、`source_payload.build.sourceFingerprint` | 受理时（由行算出） |
| 产物 sha512 | 归一化后 tarball 的 sha512 | 扫描、代发、`security_audit`、版本行 `sha512` | 构建成功后 |

审核的对象是「源码指纹」，扫描与代发的对象是「产物 sha512」，两者都在版本行或 `source_payload` 里可查，`被扫字节 = 被发字节` 仍由 `tarballKey` 单点保证。

### 7.3 文件浏览的头部身份改为内容指纹

`StagedFileListing` 现在带整包 `sha512`，三处在用：`PluginStagedFileIndexCache` 的键（`versionId:sha512`）、前端 `review-files.tsx` 的 `queryKey`、审核页展示。`plugin_file` 改存源码后，这个 sha512 指向的是产物，列出来的却是源码树——语义打架，而且重建一次产物就让源码浏览的缓存全部失效。

改法与技能侧对齐：

- `domain.shared` 提取 `PackageContentFingerprint`（算法与 `SkillFingerprint` 完全一致：按 path 排序拼 `path:sha256\n`，整体 sha256，前缀 `sha256:`），`domain.skill` 与 `domain.plugin` 共用，避免 plugin 依赖 skill。
- `StagedFileListing.sha512` → `fingerprint`；`PluginStoredFileReader.listing` 由行计算得出（不读对象、不落库）。
- `PluginStagedFileIndexCache.get(versionId, fingerprint, loader)`，键改为 `versionId:fingerprint`。
- 无行可读的历史版本走 `TarballContentSource` 回退，指纹由解包得到的 entries 计算——两条路径必须返回同一字段、同一算法，否则前端要写两套判断。
- 前端 `review-files.tsx` 的 `queryKey` 与类型同步；`review-detail` 同时展示 `artifactSha512`（产物）与 `sourceFingerprint`（源码），让审核员能对上「这份源码构成了这份产物」。

### 7.4 产物保留期

产物必须在「构建成功 → 代发成功」这段窗口里存在，因为 `PluginPackagePublishTask` 会重新 `materializeForPublication` 读取 `tarballKey` 并复核 sha512，重试时还要再读一次。窗口之后分两种情况：

- **已发布版本不提前清**：重发（`PluginRereleaseAppService`）要拿这份字节重建新版本。`NpmRegistryPort` 已有 `downloadTarball(name, version, target)`，理论上可从私服回取，但那样重发就依赖私服可用性、且要区分「内部发布」与「外部 registry」两类来源，首版不做。因此产物随版本生命周期存续到版本被删除；首版的存储收益来自「不展开成逐文件行」，而不是「提前删整包」——一份整包只有几百 KB。
- **从未发布的版本按 TTL 清产物**：`BUILD_FAILED`、审核拒绝、长期挂起的版本，按 `updated_at` + TTL（首版 30 天）清理产物整包与源码 tarball；**源码行及其对象保留**，它们是审核记录，等版本被删除时再随 §7.5 一起清。清理时把 `tarball_key` 置空（而不是留一个指向空对象的键），让重试构建走「从源码行重建快照」的路径。
- 清理实现放在版本清理链路里，与下面 §7.5 的键清单同一处，不另起一个扫描任务。

### 7.5 清理链路的键清单

`PluginGovernanceService#purgeVersionArtifacts` 与 `PluginHardDeleteService` 现在按 `tarballKey` + `plugin_file.storageKey` 逐个删。改造后覆盖三类键，漏一类就是孤儿对象：

1. 产物 `tarballKey`；
2. 源码行的 `plugin_file.storageKey`（可能几百个）；
3. 源码 tarball `plugin-sources/{versionId}/package.tgz`（若构建成功后未及时删除）。

### 7.6 限额

`PluginPublishProperties`（2000 条 / 200 MiB / 单文件 8 MiB）原本卡的是 `npm pack` 产物；启用服务端构建后它先卡源码树，而源码树天然比产物大（`test/`、fixture 都在）。因此：

- 源码受理用单独一套上限：`5000` 条 / `500 MiB` / 单文件 `32 MiB`；
- 产物仍用现有发布包上限（`output_too_large` 也按它判，builder 与后端各判一次）；
- 源码这套上限经 `PluginStagedFileListingResponse.Limits` 下发，前端按服务端下发的值渲染，不硬编码。

### 7.7 审计

`PLUGIN_BUILD_SCHEDULED` / `PLUGIN_BUILD_SUCCEEDED` / `PLUGIN_BUILD_FAILED`，detail 记 `packageManager`、`durationMs`、`sourceFingerprint`、`artifactSha512`、`builderImageDigest`、`lockfileSha256`，不记对象键。

## 8. 需要同步的状态清单

新增两个状态后，下列位置必须逐条确认，漏一处就是「构建中的版本被当成已完成」或「永远列不出来」：

| 位置 | 现在的写法 | 改为 |
|---|---|---|
| `V10001__plugin_market.sql` `ck_plugin_version_status` | 10 个状态 | 加 `BUILDING` / `BUILD_FAILED` |
| `JpaMyPluginQueryRepository`（我的插件，preview 状态 IN 列表） | 7 个状态 | 加两个 |
| `PluginVisibilityQueryRepository#hasPendingContent` | 同上 | 加两个 |
| `PluginQueryService#lifecycleListPriority` | switch | `BUILDING`→1（与扫描中同档）、`BUILD_FAILED`→3（与发布失败同档） |
| `PluginGovernanceService#REPLACEABLE_VERSION_STATUSES` | 4 个 | 加 `BUILD_FAILED`，不加 `BUILDING` |
| `PluginVersion.beginScan` / `completeScan` / `failScan` 的状态守卫 | 见 §3.1 | 构建尾段落 `UPLOADED`/`PENDING_REVIEW` 后可原样复用，不改 |
| `SecurityScanRetryAppService`（插件分支） | 仅 `SCAN_FAILED` 可重扫 | `BUILD_FAILED` 走「重试构建」而非重扫 |
| 前端 `PLUGIN_IN_FLIGHT_STATUSES` | `SCANNING/PENDING_REVIEW/PUBLISHING` | 加 `BUILDING` |
| 前端 `plugin-detail.tsx` 生命周期卡 | 三个信息盒 + 动作区，无构建概念 | 「待审核版本」格呈现 `BUILDING`/`BUILD_FAILED` + 原因，动作区放「重试构建」（§9.1） |
| `PluginStoredFileReader#listing` | 头部 `version.getSha512()` | 改为由行计算的 `fingerprint`（§7.3） |
| `PluginStagedFileIndexCache` | 键 `versionId:sha512` | 键 `versionId:fingerprint` |
| 前端 `review-files.tsx` / `review-detail` | queryKey 用 `listing.sha512`；详情展示 `tarballSha512` | queryKey 用 `listing.fingerprint`；详情展示 `artifactSha512` + `sourceFingerprint` |
| `PluginRereleaseAppService#rebuildEntries` | 从 `plugin_file` 行重建包 | 读 `tarballKey` 解包（行已是源码，按行重建会发出无 `lib/` 的包） |
| 四语言 i18n 状态文案 + `plugin-error-codes.ts` | — | 加状态与 `PLUGIN_BUILD_*` 码 |

## 9. 需要新增的 API

| 方法 | 路径 | 语义 |
|---|---|---|
| `POST` | `/api/v1/plugins/{pluginId}/versions/{versionId}/build/retry` | `BUILD_FAILED → BUILDING`，重置任务行；`BUILDING` 幂等返回 200；其它状态 409 |

版本列表/详情响应两个字段：`buildError`（脱敏原因）、`buildAttempt`。审核文件清单响应的 `sha512` 改为 `fingerprint`（§7.3）；产物 sha512 仍从版本/审核详情响应取（前端展示为 `artifactSha512`）。

### 9.1 前端入口：构建状态与「重试构建」在生命周期卡内

构建状态与重试动作**只有一个落点**：`plugin-detail.tsx` 的生命周期管理卡（`plugin.detail.lifecycleTitle`，仅 `canManageLifecycle` 渲染）。不新建独立的「构建」面板，也不把按钮铺到扫描摘要卡或发布页。

理由是这张卡本来就是「当前公开版本 / 待审核版本 / 容器状态 → 分隔线 → 动作区（可见性 / 生命周期控件 / 删除）」的形态：构建中的版本天然属于「待审核版本」那一格，撤回审核和删除也都在这里。发布页提交后现行为就是跳到详情页（`navigate({ to: '/plugins/$namespace/$slug', search: { version } })`），所以用户落地的第一屏就是这张卡，不必再记第二个地方。

三格的呈现：

| 状态 | 「待审核版本」格 | 动作区 |
|---|---|---|
| `BUILDING` | `v{{version}} 构建中`，副行「预计 1–3 分钟」 | 不渲染重试按钮（避免一个点了没反应的按钮） |
| `BUILD_FAILED` | `v{{version}} 构建失败`，副行是 `buildError`（服务端已脱敏、≤400 字，两行截断 + `title` 全文） | 「重试构建」按钮，调 §9 的 retry 接口 |
| 其它（`PENDING_REVIEW` / `SCANNING` / …） | 维持今天的行为 | 不渲染构建相关动作 |

三个实现约束：

- **`ownerPreviewVersion` 必须能取到这两个状态**，否则卡片只会显示「暂无待审核版本」，按钮无处挂。落实在 §8 的 `JpaMyPluginQueryRepository` 与 `PluginVisibilityQueryRepository` 两处 IN 列表——这是这次最容易漏的一处，漏了表现为「构建失败但页面上什么都看不到」。
- **不新增查询**：`buildError` / `buildAttempt` 随详情响应下发，重试成功后 invalidate 详情与版本列表即可；`BUILDING` 已在 `PLUGIN_IN_FLIGHT_STATUSES` 里，5s 轮询会自动恢复，不需要额外的定时器。
- **扫描重试卡不动**：`SecurityAuditSummary` 的「重试」只管重扫，`BUILD_FAILED` 不进那张卡。两种失败原因不同（包内容 vs 构建过程），混在同一个按钮下会让人以为重扫能修构建。
- **格标题不改**：「待审核版本」这个标题保留（四语言各改一条的代价大于收益），状态行本身已写「构建中 / 构建失败」，不会被误读成审核中。

## 10. 不做的与已知取舍

- **「总是构建」只对源码树成立**：带 lockfile 的 ZIP / Git 来源一律构建（含已提交 `../../../.workbuddy/dist` 的仓库），npm 上游包与本站重发不构建。字面上的「所有包都构建」不可行——`npm pack` 产物里没有 `src/`，构建必然失败，等于把今天能发的路径全堵死。
- **构建失败不回退作者产物**：包内有入口但构建失败时，版本仍落 `BUILD_FAILED`，不会「那就发你上传的那份吧」。回退会让「总是构建」失去意义，也会让审计里「这份字节是谁产的」变成未记录变量。作者要发就修构建，或上传 `npm pack` 出来的产物包（天然不含 lockfile，走 `NO_BUILD`）。
- **lockfile 判据依赖打包器的排除规则**：如果某个包把 `bun.lock` 显式写进 `files` 白名单，它会被误判为源码树而被重新构建。首版接受这个误判——失败是显性的 `BUILD_FAILED`，且改判定只需换一个信号，不动状态机。
- **不支持 pnpm / yarn**：环境矩阵无边界（版本、`node-gyp`、workspace、私有依赖鉴权），首版明确拒绝并提示，比「努力构建但结果不确定」更诚实。
- **没有依赖缓存**：每次冷装，首版预计 1–3 分钟。加缓存要管失效（包管理器版本、私有 registry 令牌），不是首版该解决的。
- **出口流量不做白名单**：靠独立 network + 不接入业务网络收敛爆炸半径；真正的 egress allowlist 需要额外组件（如代理 sidecar），列入后续。
- **产物的逐文件视图不存在**：产物只以整包 tarball 存在，因此无法在界面上逐文件浏览产物（只能浏览源码、看产物摘要）。这是有意取舍：没人会去审 106 个 `.d.ts`，而展开它要多存一份 4.4 MB、多几百个对象、多一套对账口径。需要看产物时走已有 `TarballContentSource` 临时解包，绝不落库。
- **源码限额单独一套**：源码树天然比发布包大（`test/`、fixture 都在），沿用发布包上限会误拒「包很小、仓库很大」的工程。两套上限都要进响应体，前端不得硬编码。
- **文件浏览身份换成内容指纹**：与技能侧 `SkillFingerprint` 同算法，由 `domain.shared` 共用。代价是前端 queryKey 与缓存键要迁移一次；收益是产物重建、源码重传但内容相同时指纹不变，审核页缓存不会莫名其妙失效。
- **审核效率的代价**：审核员看的是源码，实际运行的是产物，中间隔着一层构建。因此审核范围必须包含 `scripts/`、lockfile 与构建配置，审核页要同时给出 `artifactSha512` 与 `builderImageDigest`，让「这份源码构建出来的就是那个 hash」可以被核对。不做这一步，「审源码」只是心理安慰。
- **责任仍在作者**：构建是把作者源码编译成制品，产物内容仍是作者的行为。平台只保证「同一份源码 + 固定镜像 digest → 同一个 sha512」，并把 digest 与 lockfile 哈希记进 `source_payload`，为事后追责留证据。

## 11. 验收要点

1. 传源码 ZIP（带 `bun.lock`，`exports` 指向 `./lib/index.js`，`files` 含 `lib`，有 `scripts.build`）→ 受理返回 `BUILDING` → 约 1–3 分钟后版本进入 `PENDING_REVIEW`/`SCANNING`；`plugin_file` 是**源码**（条目数与上传的源码树一致），`tarballKey` 指向构建产物，`sha512` 与重新归一化的产物字节一致。
2. 传**带 lockfile 且已提交 `lib/index.js`** 的源码包 → 仍然构建，产物覆盖包内旧产物。这是「总是构建」与「按需」的分界测试，必须能看出差别（旧 `../../../.workbuddy/dist` 的内容不再出现在产物里）。
3. 传 `npm pack` 产物（无 lockfile）→ **不产生** `plugin_build_task`，链路时序与今天完全一致。
4. 传 npm 官方 tgz 或从 registry 建版本 / 本站重发 → 不构建。
5. 传无 lockfile、无 build 脚本、缺入口的包 → 受理即 400，提示缺哪个入口。
6. 传 pnpm 工程 → `BUILD` → `BUILD_FAILED`，原因写明「不支持 pnpm，请上传构建产物」。
7. 直发（`SUPER_ADMIN`）传源码包 → `BUILDING` 期间不可见；构建成功后进代发队列，代发成功才 `PUBLISHED`；构建失败则无代发任务、未上架。
8. 构建脚本故意 `exit 1` → `BUILD_FAILED`，`buildError` 是脱敏后的真实原因（无绝对路径），重试构建可再跑一次；**不回退**作者提交的产物。
9. builder 容器停掉 → 任务按退避重试，超过 `max-attempts` 后 `BUILD_FAILED` 且原因为「构建服务不可用」，版本不会永久 `BUILDING`。
10. 并发两副本 → 同一任务只被一个副本执行（租约 + 状态守卫）。
11. 删除该版本 → 产物 tarball、源码逐文件对象、源码 tarball 三类键一起被删，不留孤儿。
12. 文件浏览：头部显示内容指纹（`sha256:...`），条目是源码；对同一版本重跑一次构建（产物 sha512 变化）后，指纹与清单缓存键**不变**，审核页浏览不失效。
13. 重发一个**已发布**版本 → 读 `tarballKey`（产物仍在）而不是 `plugin_file` 行，重发出来的包仍含 `lib/`、`exports` 可解析。
14. 构造 `BUILD_FAILED` 版本并推进 TTL → 产物整包被清且 `tarball_key` 置空，源码行与对象仍在；此时点「重试构建」，worker 从源码行重建快照后正常构建。
15. 详情页（`canManageLifecycle`）：`BUILDING` 时生命周期卡的「待审核版本」格显示「构建中」，无重试按钮；`BUILD_FAILED` 时同一格显示失败原因，动作区出现「重试构建」，点击后该格回到「构建中」并恢复 5s 轮询；扫描摘要卡与本卡**都不**把构建失败当成可重扫的错误。

## 修订：删除服务端构建开关（2026-12-13）

原设计把 `dshhub.plugin.build.enabled`（默认 `false`）当作可回退手段：关闭时所有 `BUILD`
降级为 `UNBUILDABLE`，作者被要求「本地构建后上传产物」。实际运行暴露了两个问题：

1. **判定被部署状态污染**：同一份源码包在开关关闭的实例上必然 400，而作者看到的原因与
   服务端构建无关（本地实例默认就是关闭的，builder 起着也发不出去）。该开关已删除，
   `PluginBuildDecision` 不再接收 `buildEnabled`，`Reason.BUILD_DISABLED` 一并移除。
2. **原因没进文案**：`{0}` 占位符没有消息参数可填，界面显示「这个包无法在服务端构建：{0}。…」。
   现由 `PluginBuildRequired` 统一抛出：`details.reason`（机器可读）与 `messageArgs`（填 `{0}`）
   是同一句，预检与受理共用，不再各拼一份。

代价与约束：builder 从「可选」变成**必需组件**。它不可用时的表现是版本 `BUILD_FAILED`
（可重试），不是提交页 400——把部署故障伪装成「包不合规」是本次刻意避开的事。
部署侧同步见 `docs/09-deployment.md` §12、`docs/28-plugin-build-and-publish.md`。
