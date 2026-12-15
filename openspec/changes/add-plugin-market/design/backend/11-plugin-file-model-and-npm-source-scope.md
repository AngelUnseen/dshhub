# 11 · plugin_file 文件模型 + 收敛 npm 来源

> 状态：**文件模型、读写读模型统一、重发同构（§3–§11）已实施**，本文按落地代码回写；
> §2「收敛 npm 上游来源」仍未实施，保留为方案。
> 前置：`06-domain-state-machines.md`、`05-flow-review-and-file-browse.md`、`10-api-portal-openapi.md`
> 迁移脚本：`dshhub-app/src/main/resources/db/migration/V10001__plugin_market.sql` —— 插件市场的
> **唯一**迁移文件（`plugin_file` 表、`plugin_version.file_count/total_size`、预检暂存层的缺席、
> 扫描运行时统一都在这一份里；开发期的 V10002–V10016 已合并，见 `03` 第 24 条）。

---

## 1. 决策摘要

| 编号 | 决策 | 理由 |
|---|---|---|
| F1 | 新增 `plugin_file`，与 `plugin_version.tarball_key` **双存** | 照抄技能侧 `skill_file` + `bundle.zip` 的既有模型：整包是权威分发字节，文件表是可重建索引 + 浏览数据源。不是替代关系 |
| F2 | 文件对象键**按版本组织**：`plugins/{versionId}/{path}` | 与技能侧 `skills/{skillId}/{versionId}/{path}` 同形，落地最省事；`sha256` 已逐行落库，跨版本去重（内容寻址）留作阶段二，不阻塞任何本期能力 |
| F3 | 读写两侧共用**同一个读模型** `List<PackageEntry>`（`domain.shared.validation`） | 预检、受理、物化、重发、校验、图标探测六处原来是四套容器（`PackageArchive` / `PackageArchiveFile(s)` / `Map<String,byte[]>` / 裸 `byte[]`），规则（尤其「清单在根还是多一层目录」）抄了多份、必然漂移。统一成一个「路径 + 大小 + 类型 + 可重开流」的类型后，规则只有一份 |
| F4 | 保留枚举值 `PluginSubmitSource.NPM` 与 `PluginSourceType.NPM`，只在**入口**拒绝 | 存量 `plugin_submission.source='npm'` 的行必须可读；`fromDbValue` 找不到会抛 `IllegalArgumentException`。同时几十个测试用 NPM 作 fixture 表达「经私服分发」 |
| F5 | 不改任何 `CHECK` 约束里的 `'npm'` 取值 | 同上。删值 = 存量行违规 |
| F6 | **预检变成纯解析**，不写对象、不写表；`plugin_preview` 表与 `staged_tarball_key` 已删除 | 版本在受理那一刻就把自己的制品写全（整包 + 逐文件），不再有「先 staged 再转正」的两段键，也就不需要一张带 TTL 的预检表 |

---

## 2. 范围变更：本期去掉 npm 上游来源（未实施）

### 2.1 先澄清删的是什么

插件有两个独立的"npm"概念，本期**只删第一个**：

| 概念 | 字段 | 本期 | 说明 |
|---|---|---|---|
| **上游 npm 作为提交渠道** | `plugin_submission.source = 'npm'` | **删除** | 用户填 `lodash@4.17.21`，平台调上游 registry 解析 `latest`、下载 tarball。本期不支持 |
| **内部 npm registry 作为分发通道** | `plugin_version.source_type = 'npm'` | **保留** | zip/folder 制品由平台代发（`npmRegistry.publish`），用户 `npm install` 安装。这是插件的核心分发机制，不能删 |

去 npm 源之后，三种提交渠道的分发路径：

| 提交渠道 | `source_type` | 分发方式 | 是否代发 |
|---|---|---|---|
| `git` | `git` | `git clone` 仓库地址 + 冻结 commit | 否（`requiresPublication()=false`） |
| `zip` | `npm` | 平台代发到内部 registry | 是 |
| `folder` | `npm` | 平台代发到内部 registry | 是 |

### 2.2 删除的能力（代码层面）

| 能力 | 位置 | 处置 |
|---|---|---|
| 提交时 `resolveLatest` 冻结版本 | 提交入口（原 `PluginSubmitService`，现为 `PluginPackageIntakeService` + `PluginPublishAppService`） | 删除 npm 分支 |
| 上游 tarball 下载 | 已随「受理即冻结字节」重构消失（`PluginPackageMaterializer` 现在只读版本自有整包） | 无需再改 |
| 提交能力下发 | `plugin /submit-capabilities` 的 npm 可用性 | 不再下发 npm 渠道 |
| 前端提交入口 | `plugin-submission-service.ts` 的 `'npm'` 类型 + 提交页 tab | 删除；`PluginSubmissionSourceType` 收为 `'git' \| 'zip' \| 'folder'` |
| 四语言文案 | `plugin.submit.source.npm.*` | 删除 |

**保留**：`NpmRegistryPort.publish`（代发唯一仍需的 npm 能力），以及存量 npm 版本的读取路径
（`DefaultPluginDistributionSourceResolver` / `PluginPackagePublishTask` 对 `source_payload` 里冻结坐标的
`resolveMetadata` 复核）——那是 legacy 版本的**读**，不是新提交入口。

### 2.3 存量数据处置（明确写死，不留想象空间）

- `plugin_submission.source='npm'` 的行：**只读**。可查详情、可看审计，不可重发、不可撤回、不可再提交。
- `plugin_version.submission_source='npm'` 且 `source_type='npm'` 的版本：**继续可分发**。它们本来就登记了 `npm_registry` 字段，安装文档按该地址生成（`DshIndexSource` 手工索引目录保留，属管理端收录能力，不走用户提交）。
- 迁移脚本**不 UPDATE 任何存量行**。

### 2.4 接口行为

`POST /api/v1/plugins/submissions`（及 web 版）收到 npm 来源时：

```
400 plugin.error.sourceUnsupported  { source: "npm", supported: ["git","zip","folder"] }
```

前端在类型层就排除，不会构造这种请求；后端兜底防止绕过。

---

## 3. plugin_file 表结构（已实施）

DDL 见 `V10001__plugin_market.sql` §3（`plugin_file` 段）。与 `skill_file` 同列同形，差异只在对象键前缀：

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | BIGSERIAL | |
| `version_id` | BIGINT NOT NULL → `plugin_version(id)` | 挂版本。受理时版本行已 flush 拿到 id，所以不挂提交单 |
| `file_path` | VARCHAR(512) | 包内相对 POSIX 路径，**不含 `package/` 前缀** |
| `file_size` | BIGINT NOT NULL | 未压缩字节数 |
| `content_type` | VARCHAR(128) 可空 | 取自 `PackageEntry.contentType()` |
| `sha256` | VARCHAR(64) NOT NULL | 单文件摘要；读单文件时用它复核「显示的字节就是登记的字节」 |
| `storage_key` | VARCHAR(512) NOT NULL | `plugins/{versionId}/{path}` |
| `created_at` | TIMESTAMPTZ | |

约束与索引：
- `uq_plugin_file_path UNIQUE (version_id, file_path)` —— 同版本不允许同路径两行；它自带的反查索引
  正好服务「按版本取清单 / 按版本+路径取单文件」，因此**不再另建索引**（与 `skill_file` 一致）
- 路径形态不在 DB 层做 CHECK：`file_path` 已由读取层拒绝 `..`、绝对路径、反斜杠与 NUL，
  且 `PluginMarketContract.fileObjectKey` 生成键前再挡一次

同一迁移给 `plugin_version` 补了两列计数字段，与 `skill_version` 同义：

```sql
ALTER TABLE plugin_version
    ADD COLUMN file_count INT NOT NULL DEFAULT 0,
    ADD COLUMN total_size BIGINT NOT NULL DEFAULT 0;
```

域实体 `PluginFile`（`dshhub-domain/.../domain/plugin/PluginFile.java`），仓储 `PluginFileRepository`：

```java
List<PluginFile> findByVersionId(Long versionId);
Optional<PluginFile> findByVersionIdAndFilePath(Long versionId, String filePath);
List<PluginFile> findByVersionIdIn(List<Long> versionIds);
PluginFile save(PluginFile file);
<S extends PluginFile> List<S> saveAll(Iterable<S> files);
void deleteByVersionId(Long versionId);
/** 与 SkillFileRepository 同名的引用计数方法；键含 versionId 时当前恒 false，留给阶段二内容寻址。 */
boolean existsByStorageKeyAndVersionIdNotIn(String storageKey, List<Long> versionIds);
```

---

## 4. 存储 key（已实施）

```
plugin-packages/{versionId}/package.tgz     整包：扫描与代发读它
plugins/{versionId}/{path}                  成员文件：浏览、重发重建读它
```

生成入口集中在 `PluginMarketContract`（domain，纯字符串运算，无第三方依赖）：
`tarballObjectKey(versionId)` / `fileObjectKey(versionId, path)`，后者对越界路径（空、绝对、含 `..`）
直接抛 `IllegalArgumentException`——**不生成一个"看着像"的键**。

- 键里**没有 pluginId**：`versionId` 全局唯一，足以定位；插件的归属在首次上架那一刻才落定，
  上架只改 `plugin_id`、**不搬字节**。键若含 pluginId，受理阶段还不知道它，上架时就得搬一次对象。
  （`V10001` 里 `tarball_key` 的注释写的是「受理时写入」，预检不写对象——暂存层从未落地）
- **不做内容寻址**：跨版本相同文件各存一份。代价是磁盘，换来的是「删除 = 按行收集 key 逐个删」这条
  无需引用计数的简单路径（技能侧同款），并且与本项目其余 5 处对象键完全同构。
- 与既有键不冲突：`dsh/index/`、`dsh/icons/`、`registry` 侧 key 都不带这两个前缀。

---

## 5. 写入链路（已实施）

### 5.1 三段职责

```
1) 预检   PluginPackagePreviewService.preview(entries)
          解析清单 → 校验 → 回响应。零副作用：不写对象、不写表。

2) 受理   PluginPackageIntakeService.prepare(entries, source, submissionSource)
          解析清单 → 图标预检 → README 快照 → NpmTarballNormalizer 出整包字节 + sha512 + 警告

3) 落库   PluginVersionAcceptService.accept(prepared, command, ...)   ← @Transactional
          建/取插件聚合 → 撤回旧待审 → 同坐标替换 → 建版本行 → flush 拿 id
          → PluginVersionArtifactWriter.write(versionId, tarball, entries)
          → 记录 fileCount/totalSize → 元数据快照冻结 → 审核 or 直发 → triggerScan
```

顺序不能反：**对象键由 versionId 决定**，所以必须 `versions.flush()` 之后才写对象；这与技能侧
`SkillPublishService` 的「先建行再写盘」同一条约束。

### 5.2 `PluginVersionArtifactWriter`

```java
PluginVersionArtifactWriter.Written write(Long versionId, byte[] tarball, List<PackageEntry> entries)
// Written(tarballKey, sha512, tarballSizeBytes, fileCount, totalSize)
```

- 先写整包，再逐文件写 `plugins/{versionId}/{path}`，每写一个就往内存里攒一行 `PluginFile`（含 sha256），
  最后 `saveAll` 一次。
- 写对象期间抛异常 → 立即删除本次已写的键；
- 事务回滚 → `afterCompletion(STATUS_COMMITTED != status)` 补删同一批键；
- 两处都只是尽力而为，删不掉记 warn 交给存储侧过期规则与 `plugin_storage_delete_compensation`。

### 5.3 读模型：`PackageEntry` + `PackageEntries`

`domain.shared.validation`（技能与插件共用，见该包 `package-info.java`）：

```java
public final class PackageEntry {                    // 刻意不是 record：要支持「可重复打开」的流式来源
    public interface ContentSource { InputStream open() throws IOException; }

    PackageEntry(String path, byte[] content, long size, String contentType);        // 已物化
    static PackageEntry streaming(String path, long size, String contentType, ContentSource source);

    String path();
    long size();
    String contentType();
    InputStream openStream() throws IOException;     // 扫描 / 代发走这条，堆里只有当前文件
    byte[] content();                                // 校验器要读内容时才物化，并按 size 复核长度
}

public final class PackageEntries {
    static Optional<PackageEntry> find(List<PackageEntry> entries, String path);
    static Optional<PackageEntry> findRootFile(List<PackageEntry> entries, String fileName); // 根 或 多一层顶层目录
    static Optional<PackageEntry> findReadme(List<PackageEntry> entries);
    static List<PackageEntry> stripSingleRootDirectory(List<PackageEntry> entries); // 插件解包后调用
    static String singleRootPrefix(List<PackageEntry> entries);
    static String directoryOf(PackageEntry entry);
    static int fileCount(List<PackageEntry> entries);
    static long totalBytes(List<PackageEntry> entries);
    static String contentTypeOf(String path);
}
```

为什么不用 `record`：record 只能持 `byte[]`，两千个文件就是整包进堆；`ContentSource` 让「边解包边处理」的
实现不必把全部字节留在内存里，同时保留「同一文件可被打开多次」的语义（校验、图标、README 各读一遍）。

`findRootFile` 的两级匹配不可收窄：只认根目录会让「zip 里自带一层顶层目录」的存量包报清单缺失。

`stripSingleRootDirectory` 在 `PluginPackageArchiveExtractor` 拿到 zip 条目后立即调用：
不剥离的话包根找不到 `package.json`/补丁/入口，制品也会被写成 `package/<dir>/package.json`。
技能侧仍用自己的 `SkillPackageArchiveExtractor.stripSingleRootDirectory`，本次未改动其行为。
清单一层的两级匹配继续保留——那是给**已经入库**的存量制品用的兼容，不是新上传路径的依赖。

读模型有三个产出点，但**只有两个直接返回 `PackageEntry`**；`zip` 与 `git` 两条上传来源先返回原始条目
`PackageRawFile(path, bytes)`，再由 `PluginPackageArchiveExtractor#toEntries` 统一转换：

| 入口 | 方法 | 返回 |
|---|---|---|
| zip | `SafeZipExtractor.read(stream, limits, compressedBytes)` | `List<PackageRawFile>`（只做物理安全：symlink / 压缩比 / 防爆内存） |
| git 树 | `GitTreeReader.read(root, limits)` | `List<PackageRawFile>`（只做 symlink / `.gitmodules` / 防爆内存） |
| tar.gz | `TarGzPackageReader.read(...)` | `List<PackageEntry>`（物化链路读的是已冻结制品，不再走上传规则） |

为什么上传的两个来源交 `PackageRawFile` 而不是直接交 `PackageEntry`：**路径归一化、系统垃圾跳过、
`.git` 拒绝、上限与 MIME 必须只有一份实现**，否则「同一个仓库填地址」与「同一目录打 zip 上传」会得到
两份清单、算出两个 sha512。转换点唯一在 `PluginPackageArchiveExtractor#toEntries`，与技能侧
`SkillPackageArchiveExtractor` 的循环同构（差异只在字节从哪来）。

`NpmTarballNormalizer.normalize(List<PackageEntry>)` 按路径排序后确定性重打包，返回
`NormalizedTarball(bytes, sha512, entryCount, uncompressedBytes)`——这就是「受理即冻结的字节」。

---

## 6. 重发链路（已实施）

`PluginRereleaseAppService.rerelease` 与技能侧 `SkillPublishService#rereleasePublishedVersion` **逐行同构**：

```java
@Transactional
public PluginVersion rerelease(Plugin plugin, PluginVersion source, String targetVersion,
                               String actorUserId, Map<Long, NamespaceRole> userNamespaceRoles,
                               boolean confirmWarnings, AuditRequestContext auditContext) {
    pluginGovernanceService.assertCanManageLifecycle(plugin, actorUserId, userNamespaceRoles);
    // 状态前置：ARCHIVED / 空版本号 / 源版本非 PUBLISHED / 源不需要代发 / 目标版本已存在 → 各自 400/409

    List<PackageEntry> entries = rebuildEntries(source.getId(), target);              // ① 文件行 → entries
    Prepared prepared = intake.prepare(entries, PluginSubmitSource.ZIP,               // ② 共享受理
                                       source.getSubmissionSource());
    packageValidator.requireValid(prepared.entries(), prepared.metadata());           // ③ 发布同一套校验
    assertWarningsConfirmed(prepared.warnings(), confirmWarnings);                    //    与发布同一套警告协议
    PluginSubmitAccepted accepted = acceptService.accept(prepared, command(...), ...); // ④ 首次发布同一条流水线
    // ⑤ 继承 changelog + 审计 RERELEASE_PLUGIN_VERSION
}
```

`rebuildEntries` 就是技能侧 `rebuildEntriesForRerelease` 的对位实现：

1. `pluginFileRepository.findByVersionId(versionId)` 按 `filePath` 排序；空 → `plugin.error.stagedPackagePurged`（409）。
2. 逐行 `objectStorageService.getObject(storageKey)` 读回字节，组装 `PackageEntry`（`contentType` 缺省时用
   `PackageEntries.contentTypeOf(path)` 兜底）。
3. `PackageEntries.findRootFile(entries, "package.json")` 定位清单（根 或 多一层目录，与受理同一套规则）。
4. `rewriteVersion` 只改 `version` 一个字段：`ObjectNode.put("version", target)`，其余键与取值保持包内原样。
5. `intake.prepare` 重新走 `NpmTarballNormalizer`，得到新的整包与 sha512。

三处语义继承，缺一不可：

| 继承项 | 取值 | 理由 |
|---|---|---|
| `submissionSource` | 源版本（如 `GIT`） | 「最初从哪来」是版本的事实，不能因为重发走本地字节就改写成 `ZIP` |
| `source` | 恒 `ZIP` | 字节已在本站，走代发通道；决定 `PluginSourceType` 与扫描 spec |
| 展示三项 | 源版本 `parsedMetadataJson` 里的 `displayNameOverride` / `shortDescriptionOverride` / `overviewOverride` | 重发是「同一份内容再上一次架」，不该把后来改的标题叠进去 |

**为什么不需要「tarball 组装端口」**：早期方案设想在 domain 建 `PluginTarballAssembler` 端口 + 
`AssembledTarball` / `PackageArchiveFile`，以便在 domain 内重打包。落地时发现这层完全多余——
重打包发生在 `NpmTarballNormalizer`（infra），而 domain 只需要拿到 `List<PackageEntry>` 这个纯数据。
于是：`PluginTarballAssembler`、`CommonsCompressTarballAssembler`、`AssembledTarball`、
`PackageArchiveFile(s)`、`PackageArchive`、`PluginFileBundleService` **一个都没有保留**，
`commons-compress` 也就仍然只在 infra（`dshhub-infra/pom.xml` 的约束注释不变）。
`PluginRereleaseAppService` 保留在 app 层（未下沉进 `PluginGovernanceService`）：它要编排对象存储、
受理与受理服务，放进 domain 等于让 domain 依赖 infra 类型。

---

## 7. 删除链路（已实施）

```
硬删插件（PluginHardDeleteService）
  for version in pluginVersionRepository.findByPluginId(id):
      storageKeys += version.tarballKey                 // 整包键
      storageKeys += pluginFileRepository.findByVersionId(version.id).map(storageKey)   // 逐文件键
      pluginFileRepository.deleteByVersionId(version.id)                                // 行先删
  afterCommit: objectStorage.deleteObjects(storageKeys)                                 // 键后删
  失败 → plugin_storage_delete_compensation（可重试，幂等）
```

- **不做前缀扫描**：键从行上收集，删多少行就删多少键。
- **不做跨版本引用计数**：键含 `versionId`，天然不共享；`existsByStorageKeyAndVersionIdNotIn` 只为与
  `SkillFileRepository` 保持同形而留在契约里。
- 单版本删除（`PluginGovernanceService.deleteVersion`）同规则，`ON DELETE CASCADE` 只是 DB 兜底。

---

## 8. 预检与审核浏览（已实施）

| 场景 | 数据源 |
|---|---|
| 预检 `POST .../preview` | 请求体里的字节 → `List<PackageEntry>`，**纯解析**，不落任何对象/行 |
| 提交后审核浏览（清单/单文件） | `plugin_file` 行 + 对象存储（`PluginStoredFileReader`） |
| 代发与扫描 | `plugin_version.tarball_key` 指向的整包 |

`PluginStoredFileReader` 的两条约束：

- `listing(version, limits)`：只读行，`binary` / `sensitive` 先按路径判定（扩展名 + 敏感文件名）；
  行数为空表示历史版本没有逐文件行，调用方回退到整包读取。
- `read(version, entry, limits)`：读对象后**复核 `file_size` 与 `sha256`**，不符一律
  `409 PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH`（`field` 标明是 SIZE 还是 SHA256），对象已被清理回
  `410 PLUGIN_FILE_PACKAGE_PURGED`。这是「显示的字节就是登记的字节」从整包粒度降到文件粒度。

---

## 9. 改动文件清单（按落地代码）

### 新增

| 文件 | 内容 |
|---|---|
| `db/migration/V10001__plugin_market.sql` | `plugin_file` 表 + `plugin_version.file_count/total_size`（与插件市场其余表同一份迁移；本需求的迁移文件自始至终只有这一个） |
| `dshhub-domain/.../domain/plugin/PluginFile.java` | 实体（与 `SkillFile` 同形） |
| `dshhub-domain/.../domain/plugin/PluginFileRepository.java` | 仓储契约 |
| `dshhub-domain/.../domain/shared/validation/PackageEntry.java` | 统一读模型（技能侧原在 `domain.skill.validation`，`git mv` 而来） |
| `dshhub-domain/.../domain/shared/validation/PackageEntries.java` | 查找/计数/类型推断静态工具（收敛 `PackageArchive` 与 `PackageArchiveFiles` 两份实现） |
| `dshhub-domain/.../domain/shared/validation/package-info.java` | 说明两侧共用 |
| `dshhub-infra/.../infra/jpa/JpaPluginFileRepository.java` | JPA 实现 |
| `dshhub-app/.../service/plugin/PluginVersionArtifactWriter.java` | 整包 + 逐文件写入、登记行、回滚补删 |
| `dshhub-app/.../service/plugin/PluginStoredFileReader.java` | 按行浏览 + 单文件复核 |

### 修改

| 文件 | 改动 |
|---|---|
| `SafeZipExtractor` / `GitTreeReader` | 降级为只产 `PackageRawFile`；构造 `PackageEntry` 的判定全部收在 `PluginPackageArchiveExtractor#toEntries` |
| `TarGzPackageReader` | 返回 `List<PackageEntry>`（物化链路入口，不走上传规则） |
| `NpmTarballNormalizer` | 入参 `List<PackageEntry>`，按路径排序后确定性打包 |
| `PluginPackageIntakeService` | 从 entries 起受理；`Prepared` 增 `submissionSource`（首次 = `source`，重发 = 继承源版本） |
| `PluginVersionAcceptService` | 建版本后 `artifactWriter.write(id, tarball, entries)`；`submissionSource` 取自 `Prepared` |
| `PluginRereleaseAppService` | `repack` → `rebuildEntries`（文件行 → entries → 改清单版本）+ 共享受理流水线 |
| `PluginPackageValidator` / `PluginIconPrecheck` / `PluginPackageMaterializer` | 全部改 `List<PackageEntry>` |
| `PluginPackagePreviewService` | `preview(List<PackageEntry>)`，与 `SkillPackagePreviewService` 同形 |
| `PluginHardDeleteService` / `PluginGovernanceService` | 删版本时收集 `plugin_file` 键并删行 |
| `NpmRegistryPort` | 收敛为 `publish` + legacy 读（§2，未实施） |
| `PluginSourceType` / `PluginSubmitSource` | 不删值，`NPM` 标注 legacy-only |
| 前端 `plugin-submission-service.ts` / 提交页 / 四语言 | 去 npm 渠道（§2，未实施） |

### 删除

| 文件 | 原因 |
|---|---|
| `infra/plugin/archive/PackageArchive.java` | 被 `List<PackageEntry>` + `PackageEntries` 取代 |
| `domain/plugin/archive/PackageArchiveFile.java` / `PackageArchiveFiles.java` | 同上（合并进 `PackageEntries`） |
| `domain/plugin/archive/PluginTarballAssembler.java` / `AssembledTarball.java` | 重打包实际发生在 `NpmTarballNormalizer`，端口无调用方 |
| `infra/plugin/archive/CommonsCompressTarballAssembler.java` | 同上 |
| `domain/plugin/archive/PluginPackageRebuildService.java` | 重发改为「读行 → entries → 共享受理」，整包重建链无调用方 |
| `domain/plugin/archive/package-info.java` | 目录清空 |

---

## 10. 验收断言

| 编号 | 断言 |
|---|---|
| PF1 | 受理后 `plugin_file` 行数 = `plugin_version.file_count`，`sum(file_size)` = `total_size` |
| PF2 | 同一 `(versionId, path)` 重复写 → 撞 `uq_plugin_file_path`，事务整体回滚，不留孤儿对象 |
| PF3 | 写对象中途失败 → 本次已写的键全部删除；事务回滚同样补删 |
| PF4 | 重发：只改 `package.json.version`，其余成员文件字节与源版本逐字节相同 |
| PF5 | 重发：`submissionSource` 继承源版本、`source` 为 `ZIP`、展示三项沿用源版本快照 |
| PF6 | 重发：源版本无 `plugin_file` 行（历史版本）→ `409 plugin.error.stagedPackagePurged` |
| PF7 | 重发：带未确认警告且 `confirmWarnings=false` → `400 PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED` + `details.unconfirmed` |
| PF8 | 浏览单文件时对象被篡改 → `409`，`field=SHA256`，不返回字节 |
| PF9 | 删插件：整包键与全部成员文件键都被清理；清理失败进补偿表 |
| PF10 | `POST submissions` 带 `source=npm` → `400 plugin.error.sourceUnsupported`（§2 实施后） |

---

## 11. 分阶段与风险

**阶段一（已落地）**：迁移脚本 + 实体/仓储 + 统一读模型 + 受理写整包与逐文件 + 按行浏览 + 重发同构 + 删除收集键。

**阶段二（可选）**：内容寻址去重（键改 `plugin/files/{sha256:2}/{sha256}`，删除改引用计数）、
孤儿 blob GC、版本间文件 diff、按文件下载。

**风险**

| 风险 | 缓解 |
|---|---|
| 单包数千文件，逐文件 put 拖慢受理 | 受理本就在异步链路的后段（解析在事务外、写对象在事务内但只做 put）；上限 200 MiB / 2000 文件由 `PluginPublishProperties` 拦在更前面 |
| 写对象多、事务长 | 行只在最后 `saveAll` 一次；对象先写、行后写——行没提交时对象由回滚回调清掉 |
| `commons-compress` 泄漏进 domain | 读模型是纯数据 `PackageEntry`；解包/打包全在 infra，domain 只做查找与计数 |
| `findRootFile` 规则被某处收窄 | 规则只有 `PackageEntries` 一份，四处消费方（受理 / 预检 / 物化 / 重发）共用；收窄会让存量「多一层目录」的包当场报清单缺失，回归测试覆盖 |
| `plugin_file` 与整包不一致 | 单文件读按 `sha256` + `file_size` 复核；整包在物化时按 `sha512` 复核。两条复核都失败即 409，不返回字节 |
