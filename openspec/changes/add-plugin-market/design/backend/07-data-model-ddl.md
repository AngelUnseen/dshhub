# §6.1–§6.2　Flyway 文件命名与顺序、数据库最终形态

> 所属：后端　｜　覆盖章节：§6.1–§6.2
> 章节号全局唯一、不随文件移动；跨文件引用写 `§N.M`，不要写文件名。索引见 [`../README.md`](../README.md)。

## 6. 数据模型详细设计

### 6.1 Flyway 文件命名与顺序

编号选择（**必须写清理由，不得凭猜**）：

- 低段：`db/migration/` 现有 127 个文件，低段实际到 **V126**（`V126__github_repository_snapshots.sql`），不是 V103——`V104__github_sync_worker_presence.sql` 已存在。低段被 `FlywayMigrationGuardrailTest.versionedMigrations_mustRemainContiguous` 要求从 V1 连续，没有任何空号可用。
- 高位段：守卫的 `FORK_VERSION_FLOOR = 10000`，高位段只要求"无重复"（`highBand.distinct().count() == size`），**允许跳号**。已占用 `V10000`（`remove-github-sync`）。
- 因此本变更只占一个号：**`V10001`**。不预留号段：仓库内没有任何号段预留约定，预留只在多个 fork 变更并行改迁移时才成立，本变更独占推进，空 100 个号只增加解释成本。若将来出现并行变更，各自取下一个可用高位号即可（高位段不要求连续）。

文件粒度：**单文件，且始终只有这一个**。11 张新表 + `security_audit` / `scan_task_outbox` 的归属扩展 + `plugin_index_state` seed + `review_task` 索引全部在一个文件内完成。理由是 Flyway 按文件提交事务：拆成多个文件时第 N 个失败会留下前 N-1 个已提交的半套 schema，必须 `flyway repair` 手工收敛；单文件让全新域的空库迁移要么全有、要么全无。

| 顺序 | 文件 | 内容 | 依赖 |
|---|---|---|---|
| 1 | `V10001__plugin_market.sql` | 11 张插件表（`plugin` / `plugin_label` / `plugin_version` / `plugin_file` / `plugin_avatar_upload` / `plugin_publication_task` / `plugin_stat_event` / `plugin_stat_daily` / `plugin_index_state` / `plugin_report` / `plugin_storage_delete_compensation`）+ `plugin_index_state` seed + `review_task` 插件审核列与部分唯一索引 + 扫描运行时统一（`security_audit` / `scan_task_outbox` 的 `subject_type`） | `namespace`、`user_account`、`label_definition`、`review_task`、`security_audit`、`scan_task_outbox` |

文件内顺序不可调换：`plugin` 先于 `plugin_label` / `plugin_version`；`plugin_version` 先于 `plugin_file` / `plugin_avatar_upload` / `plugin_publication_task` / `plugin_stat_event`；`review_task` 与扫描运行时段落放在所有插件表之后。空库从 V1 全量执行到 `V10001` 必须成功；`dirty` seed 值取 `TRUE`，让首次启动就生成一份合法的空索引。

**没有循环外键**：`plugin.latest_version_id` 刻意不加外键（否则与 `plugin_version.plugin_id` 成环并阻塞插入顺序），因此本文件内的外键都是内联声明的，不需要建表后再 `ALTER` 补。

> **开发期的十六个迁移已合并（2026-12-12）**：`V10002`–`V10016` 曾按改稿顺序追加（提交单影子运行时、预检暂存表、逐文件存储、预检存储下线、扫描运行时统一、扫描镜像退役），但它们对应的是一个需求内部的**形状变化**，从未在任何长期环境里存在过。合并后 `V10001` 直接写最终形态：`plugin_submission` / `plugin_scan_report` / `plugin_scan_waiver` / `plugin_preview` 四张过渡表与 `plugin_version.staged_tarball_key`、七个 `scan_*` 派生列**从未落地**。数据库层的等价性用 `PluginVersionRuntimeMigrationTest`（真实 PostgreSQL 上跑完 V1→V10001 后断言形状）与列/约束/索引/注释四项 diff 验证。

### 6.2 数据库最终形态

**DDL 的权威定义就是迁移文件本身**，本文不再复制一份：

`server/dshhub-app/src/main/resources/db/migration/V10001__plugin_market.sql`

不复制的原因很实际——设计稿里贴一份完整 DDL，落地时改列、改约束、改注释必然只改一处，另一处就变成"看着像真的"的假文档（本文件此前的副本已经与实现漂移了四处：内容寻址键、`PluginFileBlobStore`、`PluginTarballAssembler`、`staged_tarball_key` 数据源）。列语义、约束理由、索引取舍都写在迁移文件的分段注释里，与 DDL 同处一屏。

表清单与职责：

| 表 | 职责 | 关键约束 |
|---|---|---|
| `plugin` | 目录实体（容器治理状态 + 派生上架态） | `uq_plugin_package_name` 全量唯一；`visibility` 无 DEFAULT（必选无留空） |
| `plugin_label` | 插件 ↔ 标签多对多，复用技能侧词表 | `uq_plugin_label (plugin_id, label_id)` |
| `plugin_version` | **唯一的**生命周期记录：受理/扫描/审核/代发/上架全程只有这一行 | `uq_plugin_version (plugin_id, version)`；`ck_plugin_version_publish_retry_coherence` 只让 `PUBLISHING` 带 `next_attempt_at` |
| `plugin_file` | 版本成员文件清单（浏览、重发重建、删除补偿的数据源） | `uq_plugin_file_path (version_id, file_path)` |
| `plugin_avatar_upload` | 头像私有暂存（24h 过期，受理时绑定版本） | `plugin_version_id` 为空的过期行才被清理任务回收 |
| `plugin_publication_task` | 代发耐久队列（审核通过与入队同事务） | `plugin_version_id` 唯一 |
| `plugin_stat_event` / `plugin_stat_daily` | 浏览 / 复制提示词计数 | `uq_plugin_stat_event` 去重；`event` 只允许两个取值 |
| `plugin_index_state` | 单行脏标记 + 世代号 | `id = 1` |
| `plugin_report` | 举报入口（只记录，无处置状态机） | `reason_code` 五档 |
| `plugin_storage_delete_compensation` | 硬删除后对象存储清理失败的重试队列 | 与 `skill_storage_delete_compensation` 同构 |

设计自检要点：

- **`plugin.visibility` 不建独立索引，也不加 DEFAULT**。不建索引的理由：索引生成只扫 `Plugin#isPublished()` 的候选集（`status='ACTIVE' AND hidden=FALSE AND latest_version_id IS NOT NULL`，已被部分索引 `idx_plugin_published` 收窄，插件总量 ≤ 数千），`visibility = 'PUBLIC'` 是候选集上的逐行等值过滤，选择性接近 1，单独建索引反而多一次回表。**不加 DEFAULT 的理由**见列注释：产品口径"必选无留空"，漏传必须被 `NOT NULL` 顶回 400，不能静默落成 `PUBLIC`。
- `search_vector` 必须用 `to_tsvector('simple', ...)` 这种**显式 regconfig** 形式才是 IMMUTABLE，生成列才被接受（与 `V2__phase2_skill_tables.sql:93-99` 一致）。单参数 `to_tsvector(x)` 会被 PostgreSQL 拒绝。
- `plugin.latest_version_id` **不加**外键：会与 `plugin_version.plugin_id` 形成循环依赖并阻塞插入顺序；改为应用层不变量 + 生成期断言（`latest_version_id` 必须属于本 `plugin_id`）。
- **扫描结论不在插件侧留副本**：`plugin_scan_report` / `plugin_scan_waiver` 与 `plugin_version` 上的七个 `scan_*` 列都没有建。结论统一写 `security_audit`（`subject_type = 'PLUGIN_VERSION'` + `version_id` + `fingerprint`），版本状态只表达进程位置——库里不再有"会失真的裁决缓存"，也就不存在把两份结论对齐的补偿逻辑。
- **承扫物与被发物是同一个整包**：`plugin_version.tarball_key` 指向 `plugin-packages/{versionId}/package.tgz`，受理时写入，扫描与代发都读它；`sha512` 由受理一次算出，`plugin_file.sha256` 是逐文件的二等证据。
- **`ck_plugin_version_publish_retry_coherence` 把"重试线索"与"版本状态"绑在一起**：只有 `PUBLISHING` 允许带 `next_attempt_at`，已上架或已撤下的行不允许残留待重试字段——否则运维看队列会以为还有活没干完。
- **代发是唯一的重试链**：`publish_attempt` / `next_attempt_at` / `publish_error` 三个字段加上 `plugin_publication_task` 就是代发的全部重试状态。
- **可见范围审核用插件自己的 payload 列**（`review_task.plugin_previous_visibility` / `plugin_requested_visibility`），不借用技能侧 `previous_visibility` / `requested_visibility`：两个领域的取值域相同但归属不同，混用会让"这条任务审的是什么"要看 `subject_type` 才知道。
- `plugin_avatar_upload.expires_at` 是 `TIMESTAMP`（无时区），与技能侧 `skill_avatar_upload` 同形；其余时间列一律 `TIMESTAMPTZ`。
