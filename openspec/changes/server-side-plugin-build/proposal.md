# Proposal: 服务端构建插件包（server-side-plugin-build）

> **状态：已下线（2026-12-14，`5114695e`）。** builder 容器、`PluginBuildWorker`、`plugin_build_task`、
> `BUILDING` / `BUILD_FAILED` 分支与 `.../build/retry` 端点已从产品移除；方向改为「作者本地构建 +
> 上传产物」，源码树在受理门禁被拒（`PLUGIN_PACKAGE_BUILD_REQUIRED`）。本文与同目录的 `design.md`
> 只作当时的设计记录，不再作为实施依据；当前契约见 [docs/28](../../../docs/28-plugin-build-and-publish.md) 与
> [构建门禁规范](../../../.trellis/spec/backend/plugin-build.md)。

## Why

今天插件发布只接受**已构建的 npm 包**：受理时把字节规范化成 tarball、算 sha512、冻结成版本制品，扫描与代发都只认这一份字节。作者如果传的是源码（ZIP 源码树，或填一个只有 `src/` 的 Git 仓库），这份 tarball 里就没有 `lib/index.js`，而 `package.json` 的 `exports` 又指向它，于是：

1. 受理阶段放行（`PluginPackageValidator.validateEntry` 当时只看 `dsh.main`，而入口写在 `exports` 里）；
2. 扫描阶段报 `primary entry unreadable or missing: ./lib/index.js`；
3. 因为这类错误被映射成「扫描器不可用、可重试」，版本在 `SCANNING` 上空转一小时才落 `SCAN_FAILED`，且失败原因被写成「扫描器超时」。

入口校验与错误分类已经把这件事收敛成「受理即拒、原因准确」，但它只是**把门关紧**，没有解决作者真正想要的东西：**我传源码，平台帮我构建**。Git 来源尤其如此——`GitRepositorySource.export` 只做浅克隆导出，UI 提示是「包需位于仓库根目录且已包含构建产物」，等于要求作者把 `lib/` 提交进仓库。

本变更在受理与打包之间插入一次**服务端构建**，让源码来源也能走完整条发布链路，同时保持「被扫字节 = 被发字节」这条审计不变量。

## What Changes

### 1. 源码入口总是构建

「总是构建」不能字面理解成「所有包都构建」。`npm pack` 产物与 npm 上游包本身就是构建结果：里面通常没有 `src/`，`devDependencies` 与构建配置多半也不全，重新构建只会把一条今天能发的路径变成失败。

所以判据落在**这份字节是源码树还是构建产物**上，而可靠的信号是 lockfile——`npm` 的打包排除清单里就有 `package-lock.json`，源码树则必然带着 lockfile（`bun pm pack` 是否同样排除由 T9 的测试固定住，见 `design.md` §10 的已知取舍）：

```
来源是 npm registry / 本站重发？
└─ 是 → 不构建（上游已构建，字节就是产物）

ZIP 上传 / Git 仓库（源码入口）：
├─ 有 lockfile（bun.lock / bun.lockb / package-lock.json / pnpm-lock.yaml / yarn.lock）
│    → 总是构建：即使包内已有声明的入口，也重新构建并覆盖
├─ 无 lockfile，入口缺失，有 scripts.build
│    → 构建（非 frozen 安装）
├─ 无 lockfile，入口存在
│    → 不构建（作者提交的就是构建产物）
└─ 无 lockfile，入口缺失，无 scripts.build
     → 受理即 400，提示缺哪个入口、要跑什么命令
```

「总是构建」要换来的东西很具体：仓库里提交的陈旧 `../../../.workbuddy/dist` 不再被原样发出去。代价同样具体——**源码包一律要多等一次构建**（冷装 1–3 分钟），构建环境差异会让「本来能发的包」变成 `BUILD_FAILED`。因此定一条硬规则：**构建失败不回退作者提交的产物**。回退会让「总是构建」形同虚设，也会让审计里「这份字节是谁产的」变成没人记录的变量；作者要发就修构建，或上传 `npm pack` 出来的产物包（它天然不含 lockfile）。

### 2. 新增独立 builder 容器

构建是整条链路里**第一个执行作者代码**的环节：`npm install` 会跑依赖的 `postinstall`，`bun run build` 会跑 `package.json` 里任意命令。因此它不能放进后端进程（能读 `.dev` 的数据库口令与 MinIO 凭据、能写仓库目录、OOM 会带走 JVM），也不复用 scanner 容器（scanner 的既定姿态是「只读字节」）。

新增 `builder/` 服务，与 `scanner/` 同构：后端 HTTP 调用，容器内非 root、只读 rootfs、独立临时可写卷、内存/CPU/PID/时长限额，且不接入 postgres/redis/minio 网络。

### 3. 新增 `BUILDING` / `BUILD_FAILED` 版本状态

`PluginVersionStatus` 现在没有「构建中」。异步构建必须有它，否则前端只能看到一个 `DRAFT` 在几分钟里不动。状态机见 `design.md`，其中**直发（`autoPublish`）路径单独定义**：构建成功后才放行、才建代发任务；构建失败则版本停在 `BUILD_FAILED`，不会出现「已上架但没有制品」的中间态。

### 4. 新增 `plugin_build_task` 任务表与 worker

照 `plugin_publication_task` 的认领/租约/退避形态：构建是分钟级外部调用，不能挂在 HTTP 请求上，也不能只靠 Redis 消息（消息会在长任务期间反复重投）。任务行同时承载「构建完成后要执行的受理尾段」所需的上下文（自动发布资格、是否可提交），因为这两项按设计是**提交时快照**，不能在构建后重算。

### 5. 制品落库口径

源码与产物各留最适合的形态，谁都不存一份自己用不到的：

| | 源码（作者提交的字节） | 产物（构建输出的字节） |
|---|---|---|
| 逐文件行 + 每文件对象 | ✅ 审核页与文件浏览要看 | ❌ 不写行、不展开 |
| 整包 tarball | 仅作构建输入 | ✅ 唯一的产物形态 |

- `plugin_file` 存**作者提交的字节**：构建路径下是源码（`src/`、`test/`、lockfile 都在），非构建路径下仍是作者上传/registry 拉取的产物。审核员因此看到的是真实源码树，而不是摊平后的 bundle。
- 构建产物只存整包 tarball（`tarballKey`），不展开成逐文件行：产物的逐文件视图既没人核，也不该核。
- `file_count` / `total_size` 仍描述**产物**（规范化时在内存里数一遍，不落行），保持「用户装到本地的东西」这一语义；源码规模由清单接口从行统计下发。
- 产物保留到**代发成功**：扫描与代发读的是同一份 `tarballKey`，代发成功后权威副本已在私服，本地可清；源码 tarball 只是构建输入，可由行确定性重建（`NpmTarballNormalizer` 排序 + mtime/uid/gid 归零），构建成功即可删。
- 文件浏览头部的身份从整包 `sha512` 改为**内容指纹**（`path:sha256` 排序派生，与技能侧 `SkillFingerprint` 同一算法，上移到 `domain.shared`）：它标识「你看到的这棵树」，对打包方式与重建都不敏感。

### 6. 前端与文档

发布页提示从「需为构建后的包」改为「平台会自动构建」；`BUILDING` 进入在途状态（5s 轮询）。构建状态与「重试构建」按钮统一落在插件详情页的**生命周期管理卡**内——这张卡已经承载「当前公开版本 / 待审核版本 / 容器状态」与撤回、删除等动作，构建中的版本天然属于「待审核版本」那一格，不再为构建失败单开一个入口（见 `design.md` §9.1）。

## Impact

- **状态机**：新增两个状态，`ck_plugin_version_status` 与六处硬编码状态清单（`JpaMyPluginQueryRepository`、`PluginVisibilityQueryRepository`、`PluginQueryService#lifecycleListPriority`、`PluginGovernanceService#REPLACEABLE_VERSION_STATUSES`、`SecurityScanRetryAppService`、前端 `PLUGIN_IN_FLIGHT_STATUSES`）必须同步。
- **受理流程**：`PluginVersionAcceptService.createVersion` 拆成「建版本 + 构建 + 尾段」三段，直发/待审/私有三条分支的判定位置后移到构建之后。
- **部署**：`docker-compose.yml` 多一个服务；builder 镜像需要能访问 npm registry（内网私服或公网），这是新增的部署前置条件。
- **数据**：`plugin_version` 增 `build_error`，新表 `plugin_build_task`，`PluginMarketContract` 增源码对象键；`source_payload.build` 记 `sourceFingerprint` / `artifactSha512` / 镜像 digest / lockfile 哈希，不新增源码哈希列。
- **文件浏览**：`StagedFileListing` 的 `sha512` 改为 `fingerprint`，`PluginStagedFileIndexCache` 的键与前端 `review-files.tsx` 的 queryKey 跟着换，缓存不再因产物重建而失效。
- **改动**：`PluginVersionArtifactWriter` 拆成「写源码」与「写产物」两个方法；`PluginRereleaseAppService` 从「按行重建」改为「读 `tarballKey` 解包」，否则重发会把源码当包发出去。
- **不改**：扫描、代发、审核、索引、下载链路的字节来源仍是 `version.tarballKey`；构建只是让这份字节从「作者提交的」变成「平台构建的」。

## Out of Scope

- pnpm / yarn 工程（能识别为源码树，但构建器明确拒绝并提示上传构建产物）。
- 依赖缓存与热构建（首版每次冷装依赖）。
- builder 的出口流量白名单（首版靠独立网络 + 不接入业务网络收敛，见 `design.md` 风险）。
- 对 npm 上游包与本站重发再构建一次（它们的字节已是产物）。
- 构建失败时回退作者提交的产物。
- 平台为第三方作者构建产物的责任归属与 SLA。
