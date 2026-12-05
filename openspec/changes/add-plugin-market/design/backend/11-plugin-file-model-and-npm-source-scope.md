# 11 · plugin_file 文件模型 + 收敛 npm 来源

> 状态：方案（未实施）
> 前置：`06-domain-state-machines.md`、`05-flow-review-and-file-browse.md`、`10-api-portal-openapi.md`
> 迁移脚本：`sql/V10002__plugin_file.sql`（评审通过后移入 `dshhub-app/src/main/resources/db/migration/`）

---

## 1. 决策摘要

| 编号 | 决策 | 理由 |
|---|---|---|
| F1 | 新增 `plugin_file`，与 `plugin_version.tarball_key` **双存** | 照抄技能侧 `skill_file` + `bundle.zip` 的既有模型：tarball 是权威分发字节，文件表是可重建索引 + 去重载体。不是替代关系 |
| F2 | 文件对象走**内容寻址** `plugin/files/{sha256:2}/{sha256}` | 插件包普遍几百文件、跨版本绝大多数不变；内容寻址让"重发/晋升/多版本"零重复存储。技能侧按 `skills/{skillId}/{versionId}/{path}` 存、只在晋升时复用 key，插件包更大，值得走内容寻址 |
| F3 | 入库后**必须能复现** `plugin_version.sha512` | `NpmTarballNormalizer` 是确定性打包器（条目按路径排序、mtime=0、uid/gid=0、权限 0644）。zip/folder/git 三种来源的发布字节本来就是它的产物，所以重建字节级相同。**这条不成立，整个方案就作废** |
| F4 | 保留枚举值 `PluginSubmitSource.NPM` 与 `PluginSourceType.NPM`，只在**入口**拒绝 | 存量 `plugin_submission.source='npm'` 的行必须可读；`fromDbValue` 找不到会抛 `IllegalArgumentException`。同时几十个测试用 NPM 作 fixture 表达"经私服分发" |
| F5 | 不改任何 `CHECK` 约束里的 `'npm'` 取值 | 同上。删值 = 存量行违规 |
| F6 | 审核页浏览数据源**不动**（仍读 `staged_tarball_key`） | D10 与 §16 S1–S13 已写死；动它要重验安全断言，收益不值。文件表改为**可选**的第二数据源，留到阶段二 |

---

## 2. 范围变更：本期去掉 npm 上游来源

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
| 提交时 `resolveLatest` 冻结版本 | `PluginSubmitService:301-313` | 删除 npm 分支 |
| 物化期下载上游 tarball | `PluginPackageMaterializer.materializeNpm` | 整个方法删除 |
| 上游元数据读取 | `NpmRegistryPort.resolveLatest` / `resolveMetadata` / `downloadTarball` | 接口方法删除（无调用方后） |
| 匿名可达性探测 | `NpmRegistryPort.probeAnonymousRead` | 删除（当前无调用方） |
| 冻结版本载荷 | `PluginSubmitPayload.npm(...)` | 方法删除；`RESOLVED_VERSION` 等常量保留，供存量 payload 读取 |
| 提交能力下发 | `plugin /submit-capabilities` 的 npm 可用性 | 不再下发 npm 渠道 |
| 前端提交入口 | `plugin-submission-service.ts` 的 `'npm'` 类型 + 提交页 tab | 删除；`PluginSubmissionSourceType` 收为 `'git' \| 'zip' \| 'folder'` |
| 四语言文案 | `plugin.submit.source.npm.*` | 删除 |

保留 `NpmRegistryPort.publish` —— 代发唯一仍需的 npm 能力。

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

## 3. plugin_file 表结构

DDL 见 `sql/V10002__plugin_file.sql`，核心字段：

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | BIGSERIAL | |
| `version_id` | BIGINT NOT NULL → `plugin_version(id) ON DELETE CASCADE` | 挂版本。审核时 version 已存在（`markScanPassed` 里 `createVersion`），所以不挂 submission |
| `file_path` | VARCHAR(512) | 包内相对 POSIX 路径，**不含 `package/` 前缀** |
| `file_size` | BIGINT | |
| `content_type` | VARCHAR(128) | 可空 |
| `sha256` | VARCHAR(64) | 内容摘要，内容寻址的第一等输入 |
| `storage_key` | VARCHAR(512) | `plugin/files/{sha256:2}/{sha256}` |
| `created_at` | TIMESTAMPTZ | |

约束与索引：
- `UNIQUE (version_id, file_path)` —— 同版本不允许同路径两行
- `ck_plugin_file_path` —— DB 层兜底拒绝空串、`..`、绝对路径、反斜杠、NUL（读取层已挡一次，这是第二道）
- `idx_plugin_file_version (version_id, file_path)` —— 重建按路径取
- `idx_plugin_file_storage (storage_key)` —— 删除时引用计数反查

域实体 `PluginFile`（`dshhub-domain/.../domain/plugin/PluginFile.java`），与 `SkillFile` 同构，但路径字段是 `filePath`（与 `SkillFile` 一致，便于前端复用 `file-tree`）。

仓储 `PluginFileRepository`：

```java
List<PluginFile> findByVersionId(Long versionId);
List<PluginFile> findByVersionIdIn(List<Long> versionIds);
Optional<PluginFile> findByVersionIdAndFilePath(Long versionId, String filePath);
List<PluginFile> saveAll(Iterable<PluginFile> files);
void deleteByVersionId(Long versionId);
/** 删除引用计数：该 storage_key 是否还被 versionIds 之外的版本引用。 */
boolean existsByStorageKeyAndVersionIdNotIn(String storageKey, Collection<Long> versionIds);
```

---

## 4. 存储 key 与去重

```
plugin/files/{sha256:0-2}/{sha256}         例：plugin/files/9f/9f2c1b...e7
```

- 分 2 位前缀只为避免单前缀热点（S3 无目录语义，但 MinIO/Ceph 有分片收益）。
- 同内容只存一份：`materialize` 阶段先算全量 sha256 → 批量 `exists` → 只上传缺的。
- 删除时按 `existsByStorageKeyAndVersionIdNotIn` 判定：还有别的版本在用就不删对象。
- 与现有 key 不冲突：`plugin/staging/{id}/package.tgz`（暂存）、`dsh/index/`、`dsh/icons/`。

---

## 5. 写入链路

### 5.1 为什么上传放在 materialize、落库放在 markScanPassed

`materialize` 是异步 worker（`PluginSubmitWorker`），已经解出 `PackageArchive` 且不在 HTTP 事务里；`createVersion` 在扫描通过之后才发生，此时才知道 `version_id`。内容寻址的 key 只依赖 sha256，不需要 version_id，所以两段可以拆开：

```
PluginSubmitWorker.process(submission)
  │
  ├─ materializer.materialize(submission)          ← 异步，无 DB 事务
  │    ├─ 解包 / normalize → staged tarball（现有）
  │    └─ fileBlobStore.stage(archive)             ← 新增
  │         逐文件：sha256 → exists(plugin/files/{..}) ? 跳过 : putObject
  │         返回 List<StagedFileBlob>
  │
  ├─ 扫描（现有）
  │
  └─ state.markScanPassed(submission, staged, ...) ← 事务
        ├─ createVersion(...)                      现有
        └─ pluginFileRegistry.attach(version, staged.files)   ← 新增，只写 DB 行
```

这样：
- HTTP 提交链路完全不变（仍是 202 + 异步）。
- 上传失败 → materialize 整体失败 → 提交按现有重试语义处理，不会出现"DB 有行、对象没有"。
- 落库是纯 DB 批量 insert，事务短。

### 5.2 接口

```java
// app 层 @Service：管对象存储（项目风格是直接 @Service 类，不抽 interface）
@Service
public class PluginFileBlobStore {
    List<StagedFileBlob> stage(PackageArchive archive);      // 幂等；已存在即跳过
    void deleteIfUnreferenced(Collection<String> storageKeys, Collection<Long> versionIds);
}

public record StagedFileBlob(String filePath, long size, String contentType,
                             String sha256, String storageKey) {}

// app 层：只做"blob 描述 → 实体行"的组装（StagedFileBlob 是 app 类型，不下传 domain）
@Service
public class PluginFileRegistry {
    void attach(PluginVersion version, List<StagedFileBlob> blobs);
    List<PluginFile> filesOf(Long versionId);
}
```

### 5.3 attach 时的一致性校验（F3 的兑现点）

```java
// 用内存中的 archive 重打包一次，比对 version.sha512；打包走端口，不碰 commons-compress
AssembledTarball rebuilt = assembler.assemble(archive.toArchiveFiles());
if (!rebuilt.sha512().equals(version.getSha512())) {
    throw new PluginApiException("PLUGIN_CONFLICT_FILE_SET_MISMATCH",
        "plugin.error.fileSetMismatch", Map.of("expected", version.getSha512(),
                                               "actual", rebuilt.sha512()));
}
```

- 成本：一次确定性重打包（上限 200 MiB 解压，百毫秒级），发生在异步链路，可接受。
- 收益：`plugin_file` 一旦写入就**保证可重建**，后续所有重建路径都不必再怀疑数据完整性。
- 失败即整个扫描通过事务回滚，提交停在可重试态，不会产出"半套文件表"。

---

## 6. 重建链路

```java
// domain/plugin/service/PluginFileBundleService：只依赖仓储 + 对象存储 + 端口
public byte[] rebuild(PluginVersion version) {
    List<PluginFile> files = pluginFileRepository.findByVersionId(version.getId()).stream()
            .sorted(Comparator.comparing(PluginFile::getFilePath)).toList();
    if (files.isEmpty()) throw new DomainConflictException("PLUGIN_FILE_SET_MISSING");
    List<PackageArchiveFile> entries = files.stream()
            .map(f -> new PackageArchiveFile(f.getFilePath(), readVerified(f)))
            .toList();
    AssembledTarball rebuilt = tarballAssembler.assemble(entries);
    if (version.getSha512() != null && !version.getSha512().equals(rebuilt.sha512())) {
        throw new PluginApiException("PLUGIN_CONFLICT_FILE_SET_MISMATCH", ...);
    }
    return rebuilt.bytes();
}

private byte[] readVerified(PluginFile file) {
    byte[] bytes = objectStorageService.getObject(file.getStorageKey()).readAllBytes();
    if (!sha256Hex(bytes).equals(file.getSha256())) {          // 对象被篡改/串号
        throw new PluginApiException("PLUGIN_FILE_BLOB_CORRUPTED", ...);
    }
    return bytes;
}
```

两个消费方：

| 场景 | 现状 | 改为 |
|---|---|---|
| `PluginRereleaseAppService.repack` | 从 `tarballKey` 解包 → 改 `package.json.version` → normalize | 从 `plugin_file` 读 → 改 version → normalize。**不再需要解 tgz**，与 `SkillPublishService.rebuildEntriesForRerelease` 完全同构，可整体下沉到 domain |
| 暂存包被清理（`stagedPackagePurged`） | 直接 409，无法恢复 | 可先尝试 `rebuild`，成功则继续；失败才 409。**这是文件表带来的实际可用性提升** |

注意 `rebuild` 需要解包/打包能力。**不能**把 `TarGzPackageReader` / `NpmTarballNormalizer` 下沉到 domain —— `dshhub-infra/pom.xml` 对 `commons-compress` 有显式约束：

```xml
<!-- These libraries are infrastructure-only and must never leak into the domain API. -->
```

技能侧之所以能在 domain 里重建，是因为它用 JDK 自带的 `java.util.zip`，不碰 commons-compress。插件是 tar.gz，做不到。正确解法是**端口 + 适配器**：

```java
// domain：只依赖纯数据类型
public interface PluginTarballAssembler {
    /** 按路径排序后确定性打包，返回字节与 sha512。 */
    AssembledTarball assemble(List<PackageArchiveFile> files);
}

public record PackageArchiveFile(String path, byte[] bytes) {}
public record AssembledTarball(byte[] bytes, String sha512, int entryCount, long uncompressedBytes) {}

// infra：实现端口，commons-compress 只留在这里
@Component
public class CommonsCompressTarballAssembler implements PluginTarballAssembler { ... }
```

`PackageArchiveFile` 是纯数据（路径 + 字节），放 domain 不引入任何第三方库。**infra 的 `PackageArchive` / `TarGzPackageReader` / `NpmTarballNormalizer` 保持原样**（读包产物），只在边界转换一次：`PackageArchive.File → PackageArchiveFile`，并在 `NpmTarballNormalizer` 上加一个以 `List<PackageArchiveFile>` 为入参的重载供适配器调用。这样现有 `PluginSubmitService` / `PluginPackageMaterializer` 一行都不用改。

**连带收益**：有了端口后，`PluginRereleaseAppService` 不再需要直接依赖 infra 类，整段重发逻辑可以下沉进 `PluginGovernanceService`，与 `SkillPublishService.rereleasePublishedVersion` 同构，应用层那个 177 行的服务可以删掉 —— 这正是"仿照技能侧"原本要达到的形状。

---

## 7. 删除链路

```
删版本（PluginGovernanceService.deleteVersion）
  ├─ pluginFileRepository.findByVersionId(versionId)
  ├─ 过滤：storageKey 满足 existsByStorageKeyAndVersionIdNotIn(key, List.of(versionId)) == false
  ├─ pluginFileRepository.deleteByVersionId(versionId)     ← DB 先删
  └─ afterCommit: objectStorageService.deleteObjects(可删 key)，失败走现有补偿表
```

`plugin_version` 的 `ON DELETE CASCADE` 只兜底 DB 行，**对象删除必须显式做**（CASCADE 删不掉对象存储）。删插件（`PluginDeleteAppService`）按同样规则批量扫一遍所有版本。

与现有 `detachVersion` 的关系：现有的解外键逻辑针对 `plugin_submit` / `plugin_scan_report`，与文件表无关；文件表用 CASCADE + 显式对象清理，不需要 detach。

---

## 8. 与审核浏览（D10）的关系

保持现状，**审核浏览仍读 `plugin_submission.staged_tarball_key`**：

- D10 的语义是"审的就是暂存包那份字节"，`PluginStagedFileIndexCache` 以 `submissionId + tarball sha512` 为键，单一数据源最容易证明"同一份字节"。
- 改读 `plugin_file` 会引入"文件表 vs 暂存包"两个可能不一致的数据源，S1–S13 要重验，本期不做。
- 阶段二可加：当 `submission` 已关联 `version_id` 且文件表完整时，浏览走文件表（省一次解包），仍以 sha512 相等为前提。

---

## 9. 改动文件清单

### 新增

| 文件 | 内容 |
|---|---|
| `db/migration/V10002__plugin_file.sql` | 见 `sql/V10002__plugin_file.sql` |
| `dshhub-domain/.../domain/plugin/PluginFile.java` | 实体 |
| `dshhub-domain/.../domain/plugin/PluginFileRepository.java` | 仓储契约 |
| `dshhub-domain/.../domain/plugin/archive/PackageArchiveFile.java` | 纯数据 record（路径 + 字节），无第三方依赖 |
| `dshhub-domain/.../domain/plugin/archive/PluginTarballAssembler.java` | 端口：确定性打包 + sha512 |
| `dshhub-domain/.../domain/plugin/service/PluginFileBundleService.java` | 重建 + 校验 |
| `dshhub-infra/.../infra/plugin/archive/CommonsCompressTarballAssembler.java` | 端口实现（commons-compress 只在此处） |
| `dshhub-infra/.../infra/jpa/JpaPluginFileRepository.java` | JPA 实现（`extends JpaRepository<PluginFile, Long>, PluginFileRepository`，与 `JpaPluginRepository` 同构） |
| `dshhub-app/.../service/plugin/PluginFileBlobStore.java` | 内容寻址上传 / 引用计数删除 |
| `dshhub-app/.../service/plugin/PluginFileRegistry.java` | 文件行写入 |

### 修改

| 文件 | 改动 |
|---|---|
| `PluginPackageMaterializer` | `materializeNpm` 删除；`materialize` 末尾调 `fileBlobStore.stage` |
| `PluginSubmitService` | npm 提交分支删除；新增来源白名单校验 |
| `PluginSubmitStateService` | `createVersion` 后 `pluginFileRegistry.attach` + sha512 一致性校验 |
| `PluginGovernanceService` | `deleteVersion` 增加文件行删除 + 引用计数对象清理 |
| `PluginDeleteAppService` | 删插件批量清理 |
| `PluginRereleaseAppService` | `repack` 改为从文件表重建；**整段重发下沉进 `PluginGovernanceService`**（有了 `PluginTarballAssembler` 端口，domain 不再需要 infra 类），删除该应用服务 |
| `NpmRegistryPort` | 收敛为 `publish` |
| `PluginSourceType` / `PluginSubmitSource` | 不删值，`NPM` 标注 `@Deprecated` + 注释说明 legacy-only |
| 前端 `plugin-submission-service.ts` / 提交页 / 四语言 | 去 npm 渠道 |
| PRD §6.4、`03-overall-deviations`、`06-domain-state-machines`、`10-api-portal-openapi`、`tasks.md` | 去 npm 源 + 补 plugin_file |

---

## 10. 验收断言

| 编号 | 断言 |
|---|---|
| PF1 | 同一内容文件在两个版本中出现 → `storage_key` 相同，对象只存一份 |
| PF2 | `plugin_file` 写入后 `rebuild` 得到的 sha512 与 `plugin_version.sha512` 相等（zip/folder/git 三来源各一例） |
| PF3 | 篡改任一 blob → `rebuild` 抛 `PLUGIN_FILE_BLOB_CORRUPTED`，不产出错误制品 |
| PF4 | 删除一个仍被其他版本引用的 key 所在版本 → 对象保留 |
| PF5 | 删除最后一个引用 → 对象被清理；清理失败进补偿表 |
| PF6 | `POST submissions` 带 `source=npm` → 400 `plugin.error.sourceUnsupported` |
| PF7 | 存量 `source='npm'` 的提交单与版本可正常查询、可分发、不可重发 |
| PF8 | `git_commit` 列类型修正后，`hibernate schema-validation` 启动通过 |

---

## 11. 分阶段与风险

**阶段一（本方案范围）**：迁移脚本 + 实体/仓储 + materialize 上传 + attach 校验 + 重建 + 删除引用计数 + 收敛 npm 入口。

**阶段二（可选）**：审核浏览改数据源、孤儿 blob GC（DB 无引用的 `plugin/files/*`）、版本间文件 diff、按文件下载。

**风险**

| 风险 | 缓解 |
|---|---|
| 单包 2000 文件，逐文件 put 拖慢 materialize | 批量 exists + 并发上传（限 8 并发，与索引探测一致）；materialize 本就是异步 |
| 内容寻址下并发删除导致误删 | DB 先删、afterCommit 删对象、失败进补偿表；删除幂等 |
| `ALTER COLUMN git_commit TYPE` 锁表 | 插件市场表行数有限；若生产已有大量数据，改用 `ADD COLUMN + 回填 + RENAME` 三步 |
| `commons-compress` 泄漏进 domain | 已用端口隔离：domain 只拿 `PackageArchiveFile` 纯数据与 `PluginTarballAssembler` 接口；infra 的 pom 注释约束保持不变 |
| 端口化后 reader/normalizer 双份 | 只保留 infra 实现，删除 `PackageArchive` 的公共用法，统一走 `PackageArchiveFile`，编译期发现全部调用点 |
