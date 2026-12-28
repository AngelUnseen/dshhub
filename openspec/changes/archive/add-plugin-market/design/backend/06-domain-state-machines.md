# §5　版本状态机、提交状态机、不可达边与不变量

> **2026-12-10 口径更新（优先于本文）**：审核触发条件已按技能侧对齐——由**可见范围**决定
> （`PUBLIC` / `NAMESPACE_ONLY` 送审，`PRIVATE` 免审并停在 `UPLOADED` 等作者确认），
> 不再按空间类型与成员数判定。本文中所有"空间需审核 / 空间免审"的表述按此理解；
> 完整的 7 项差异、保留差异与数据迁移见 [`../18-plugin-review-alignment.md`](../18-plugin-review-alignment.md)。

> 所属：后端　｜　覆盖章节：§5
> 章节号全局唯一、不随文件移动；跨文件引用写 `§N.M`，不要写文件名。索引见 [`../README.md`](../README.md)。

## 5. 状态机

### 5.1 `plugin`（目录实体）

**容器状态只有两个值：`ACTIVE` / `ARCHIVED`**（与技能侧 `SkillStatus` 同构）。"已上架 / 待上架 / 已隐藏"都不再是 `status` 的取值，而是由 `status` + `hidden` + `latest_version_id` 三个字段**派生**出来的展示态。

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: 目录行创建（扫描通过、版本落库）
    ACTIVE --> ARCHIVED: 归档（唯一终态）
    ARCHIVED --> ACTIVE: 取消归档（不自动解除隐藏）
```

| 字段 | 语义 |
|---|---|
| `status` | 容器是否还在用。`ACTIVE` 在用；`ARCHIVED` 归档。**不表达"有没有上架"** |
| `hidden` | 是否对外隐藏（下架与治理隐藏合并成这一个布尔）。与 `status` **正交**：归档的插件可以同时是 hidden，取消归档也不会自动 `show()` |
| `latest_version_id` | 已上架版本的指针。非空即有可安装版本；**归档不清指针**，所以取消归档后无需重建 |

**派生展示态**（前端 `pluginLifecycle()` 与后端 `Plugin#isPublished()` 同一定义）：

| 展示态 | 判定 | 说明 |
|---|---|---|
| 已上架 `PUBLISHED` | `status=ACTIVE && !hidden && latest_version_id IS NOT NULL` | 唯一进索引、可安装的组合 |
| 待上架 `PENDING` | `status=ACTIVE && !hidden && latest_version_id IS NULL` | 首次提交待审 / 待代发 / 版本被撤空；只在作者与空间成员可见 |
| 已隐藏 `HIDDEN` | `status=ACTIVE && hidden` | 下架或治理隐藏，`latest_version_id` 保留 |
| 已归档 `ARCHIVED` | `status=ARCHIVED` | 终态，禁止新版本与分发 |

> **落地回写（2026-12-12）**：本节下方两段是**切换前**的设计记录（"目录行在扫描通过时才创建、
> 没有 DRAFT、没有提交单"）。落地形态是**版本自有生命周期**：`plugin_version` 从受理起就有 `DRAFT`
> 行，状态机为 `DRAFT → SCANNING → SCAN_FAILED/UPLOADED → PENDING_REVIEW → PUBLISHING →
> PUBLISH_FAILED/PUBLISHED → REJECTED/YANKED`，`plugin_submission` 表与 `PluginSubmitStateService`
> 均已删除。权威定义见 `PluginVersionStatus` 与 `V10001__plugin_market.sql` 的
> `ck_plugin_version_status`；本节涉及的三处旧迁移名（`V10003__plugin_status_drop_draft` /
> `V10004__plugin_archive_replaces_removed` / `V10005__plugin_version_status_align_skill`）
> 都是开发期草稿，最终收进同一个 `V10001`，库层不再有"删状态值/改状态值"的语句。
>
> **没有 `DRAFT`**：目录行在扫描通过、版本落库时才创建（`PluginSubmitStateService#ensurePlugin`），创建后同一事务内即可上架或停在待上架。草稿态既不可观测、也没有任何出边，已在 `V10003__plugin_status_drop_draft.sql` 中删除。
>
> **没有 `PENDING` / `PUBLISHED` / `HIDDEN` / `BLOCKED` / `REMOVED` 五个状态取值**：前三个被派生态取代（`V10004__plugin_archive_replaces_removed.sql` 里 `PENDING`/`PUBLISHED` → `ACTIVE`、`HIDDEN` → `ACTIVE` + `hidden=TRUE`；`ck_plugin_status` 收窄为 `IN ('ACTIVE','ARCHIVED')`）。
>
> **没有黑名单、没有软删除**：让这个包名不能再被用、让这个名字不能再被抢，靠的是**归档**：`status=ARCHIVED` 统一承担"不再对外 + 禁止新版本"，`package_name` 与 `(namespace_id, slug)` 继续占用（`uq_plugin_package_name` / `uq_plugin_namespace_slug` 是全量唯一索引）。同名包再次提交时同步校验返回 409 `PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED`，引导联系管理员取消归档。包名释放只有一条路径：**彻底删除**（`DELETE /api/v1/plugins/{ns}/{slug}`，`SUPER_ADMIN`；门户侧 `DELETE /api/web/plugins/{ns}/{slug}`，所有者本人）——插件行、版本、提交、报告与 tarball 一起删除，包名随之释放；审计记录保留在 `audit_log`。
>
> **归档的不变量**：归档只改 `status` 与 `updated_at/updated_by`（动作时刻与操作人），理由只进审计（`audit_log`）而不落业务行（`archived_at/archived_by/archive_reason` 三列已随 `V10003` 删除）。归档是幂等的（重复调用只写一次审计）。

| 事件 | 前置条件 | 副作用 | 审计 |
|---|---|---|---|
| 创建（版本落库时） | 无同名 `package_name`（含已归档行） | `status=ACTIVE`、`hidden=FALSE`、`latest_version_id=NULL` | `PLUGIN_CREATED` |
| 上架（写指针） | 存在可上架版本（审核通过 / 免审直上 / 代发成功 / 恢复版本） | `latest_version_id = 该版本`，扫描结论按该版本最新成功报告查询；`markDirty` | `PLUGIN_LISTED`（版本侧另有 `PLUGIN_VERSION_LISTED`） |
| 下架 / 隐藏 | 平台 `SUPER_ADMIN`（`POST /api/v1/admin/plugins/{pluginId}/hide`，按插件 ID 寻址，与 `/admin/skills/{skillId}/hide` 同构）；理由可选 | `hidden=TRUE` + `hidden_at/hidden_by`；`markDirty`，索引下一轮剔除；`latest_version_id` **不动**，不校验版本状态 | `HIDE_PLUGIN`（含 reason） |
| 恢复上架 | 平台 `SUPER_ADMIN`（`POST /api/v1/admin/plugins/{pluginId}/unhide`） | 只清 `hidden_at/hidden_by` 与 `hidden`；**不重算 `latest_version_id`、不重校验扫描裁决**——恢复不是重新发布；`markDirty` | `UNHIDE_PLUGIN` |
| **归档** | 所有者、空间 ADMIN/OWNER 或 `SUPER_ADMIN`；理由可选 | `status=ARCHIVED`；`markDirty`，索引与全部对外读路径（详情、安装文档、图标、`/dsh/*`）立即失效；**保留 tarball、扫描报告与 `latest_version_id`**；包名与 slug 继续占用。幂等 | `ARCHIVE_PLUGIN`（理由 + 影响版本清单） |
| 取消归档 | 同上；前置 `status='ARCHIVED'`；已 `ACTIVE` 时幂等且不写审计 | `status=ACTIVE`；**不自动 `show()`**，也不重建 `latest_version_id`——仍需一次「恢复上架」才对外可见，避免误点直接把内容推回市场 | `UNARCHIVE_PLUGIN`（理由 + `hidden` 现值） |
| 删除版本 | 所有者、空间 ADMIN/OWNER 或 `SUPER_ADMIN`；版本 ∈ {`SCAN_PASSED`, `REJECTED`}；非最后一版 | 先解除 `plugin_submission` / `plugin_scan_report` 对版本的引用，删审核任务，删版本行；tarball 在事务提交后删除；指针若指向该版本则回填剩余已上架版本 | `DELETE_PLUGIN_VERSION` |
| 撤回审核 | 提交人本人；版本 `PENDING_REVIEW` | 版本回 `SCAN_PASSED`，提交单 `CANCELED`（`REVIEW_WITHDRAWN`），删审核任务；制品仍在暂存区 | `REVIEW_WITHDRAW` |
| 提交版本审核 | 所有者、空间 ADMIN/OWNER 或 `SUPER_ADMIN`；版本 `SCAN_PASSED` 且提交单为 `CANCELED` | 提交单重开为 `PENDING_REVIEW`，版本 `PENDING_REVIEW`，重建审核任务并发布 `PluginReviewSubmittedEvent` | `SUBMIT_REVIEW` |
| 确认发布 | 同上；插件 `PRIVATE`；版本 ∈ {`APPROVED`, `SCAN_PASSED`} 且为上传型来源 | 手动重试入队：计数清零、清停机原因、`next_attempt_at=now`；不重走扫描与审核 | `CONFIRM_PUBLISH` |
| 重新发布版本 | 同上；源版本 `PUBLISHED` 且为上传型来源；目标版本号未被占用 | 复制已上架制品并改写包内版本号，生成一条新的 `RECEIVED` 提交单（走完整扫描 / 审核 / 代发），包名与版本唯一索引兜底 | `RERELEASE_PLUGIN_VERSION` |
| 彻底删除插件 | 门户：所有者本人或 `SKILL_ADMIN`/`SUPER_ADMIN`；管理端：`SUPER_ADMIN` | 删审核任务 → 删提交（级联删报告）→ 删插件行（级联删版本 / 标签 / 统计）→ `markDirty`；对象存储制品在提交后删除，失败落 `plugin_storage_delete_compensation` 由定时任务重试；包名与 slug 释放 | `DELETE_PLUGIN` |

> **归档为什么不释放包名**：归档保留全部历史（版本、报告、tarball 仍可回溯），代价是这个名字归原主；需要腾出包名时走彻底删除，由 `SUPER_ADMIN` 或所有者显式发起并留审计，责任明确。
>
> **审计动作码命名**：已实现的动作码统一为 `动作_资源`（`ARCHIVE_PLUGIN` / `UNARCHIVE_PLUGIN` / `HIDE_PLUGIN` / `UNHIDE_PLUGIN` / `YANK_PLUGIN_VERSION`），与技能侧 `HIDE_SKILL` / `ARCHIVE_SKILL` / `YANK_SKILL_VERSION` 同一规范。本表中尚未实现的设计期占位码仍写作 `PLUGIN_*`，实现时应一并改为同一规范，避免审计表出现第三套命名。
>
> **取消归档不自动上架**：恢复类动作必须显式、可审计，不能一步到位对外。管理员看到的仍然是「已隐藏」，必须再点一次「恢复上架」才回到市场——这样"误点取消归档"不会变成"悄悄重新上架"。

### 5.2 `plugin_version`

```mermaid
stateDiagram-v2
    [*] --> SCAN_PASSED: 扫描通过（review/clear）
    SCAN_PASSED --> PENDING_REVIEW: 空间需审核（建 review_task）
    SCAN_PASSED --> PUBLISHING: 空间免审 + zip/folder
    SCAN_PASSED --> PUBLISHED: 空间免审 + npm/git（已有可分发位置，无需代发）
    PENDING_REVIEW --> APPROVED: 审核通过（结论落库即生效）
    PENDING_REVIEW --> REJECTED: 审核拒绝（终态，制品从未推送）
    APPROVED --> PUBLISHING: worker 领取代发（仅 zip/folder）
    APPROVED --> PUBLISHED: npm/git（审核通过即上架，APPROVED 不落库）
    PUBLISHING --> PUBLISHING: 可重试失败（自环，publish_attempt+1）
    PUBLISHING --> APPROVED: 重试耗尽/不可重试（需审核空间：停在"已通过待上架"）
    PUBLISHING --> SCAN_PASSED: 重试耗尽/不可重试（免审空间：回待上架态）
    PUBLISHING --> PUBLISHED: 代发成功
    PUBLISHED --> YANKED: 撤版
    PUBLISHED --> HIDDEN_BY_PARENT: 插件级下架
    REJECTED --> [*]
```

> `HIDDEN_BY_PARENT` 不是枚举值：插件下架时版本状态保持 `PUBLISHED`，由父容器的 `hidden` 参与索引过滤（`PluginVersion.isIndexable(parent)` 看的是 `parent.isPublished()`）。上图该节点仅表示"逻辑上不可见"。
>
> **枚举 7 个值，一个不增不减**（按"扫描 → 审核 → 代发 → 上架"重排，用户第二次裁决）：`SCAN_PASSED`（扫描通过、待审或待上架）、`PENDING_REVIEW`（等待审核，**制品只在暂存区**）、`APPROVED`（审核通过、待上架；免审空间不出现此态）、`PUBLISHING`（代发中、可重试；**只有 zip/folder 可达**）、`PUBLISHED`（已上架）、`REJECTED`（审核拒绝，终态）、`YANKED`（人工撤下）。
>
> **链路按来源分流（`PRD §6.2` v2.15 原文，用户裁决）：`PUBLISHING` 不是所有来源都会经过**——
> - **`submission_source ∈ {zip, folder}`**：这两种上传内容原本不在任何可分发的源上，平台必须先把它规范化成 npm 包、推送到内部源，才能进索引被 `dsh plugin add` 装到。所以它们走 `SCAN_PASSED`/`APPROVED` → `PUBLISHING` → `PUBLISHED`，失败落 `PUBLISH_FAILED`。
> - **`submission_source ∈ {npm, git}`**：npm 的包本来就在源上（提交时冻结的 `name@version` 可直接按 registry 地址分发），Git 按仓库地址 + 提交号分发。**两者都不需要代发**，所以 `SCAN_PASSED`/`APPROVED` → **直接 `PUBLISHED`**，**永不出现 `PUBLISHING`，也永不落 `PUBLISH_FAILED`**。
> - **状态枚举不增不减，只收窄可达性**：`PUBLISHING` / `PUBLISH_FAILED` 仍保留在枚举与 CHECK 约束里（DB 里有历史含义、运维查"为什么没上架"时要能区分"从没排过队"与"排过队但失败"），但生成路径只有上传型来源。**不要再为 npm/git 造「直上」专用的新状态值**——那会让"发布"这一件事有两个状态名，索引与审计要写两套判断。
> - **`APPROVED` 对 npm/git 是过路态、不落库**：审核通过时在同一事务内继续置 `PUBLISHED`（写 `published_at` + `markDirty` + `PLUGIN_VERSION_LISTED` 审计）。刻意不持久化 `APPROVED`，是为了不触发约束 `ck_plugin_version_publish_retry_coherence`（它要求 `status='APPROVED'` 时 `next_attempt_at IS NOT NULL`）——一个"待代发但永远不会被 worker 领走"的行会让队列谓词与告警长期误报。
>
> **无孤儿态自检**（每个态都有入边、每个终态可达）：`SCAN_PASSED` ← 起点 + `PUBLISHING` 免审失败回退；`PENDING_REVIEW` ← `SCAN_PASSED`；`APPROVED` ← `PENDING_REVIEW` 通过 + `PUBLISHING` 需审空间失败回退；`PUBLISHING` ← `SCAN_PASSED`（免审 zip/folder）/ `APPROVED`（zip/folder）/ 自身重试自环 / 手动重试；`PUBLISHED` ← `PUBLISHING` 成功（zip/folder）+ **`SCAN_PASSED` 免审直上（npm/git）+ `APPROVED` 审核通过直上（npm/git）**；`REJECTED` ← `PENDING_REVIEW` 拒绝（终态）；`YANKED` ← `PUBLISHED` 撤版。
>
> **旧的「已代发但未上架」态已删除，`PUBLISHED` 这个名字现在指「已发布、可安装」**：v2.2 曾用一个中间态表示"制品已推到私服、但本站还没上架"，这个语义在链路反转后不存在——代发成功即 `PUBLISHED`（`markDirty` 与代发在同一轮），代发失败就停在 `APPROVED`/`SCAN_PASSED`。删掉中间态还有一个好处：再也不会出现"私服上已经有、本站说没有"的窗口。
>
> **命名与技能侧 `SkillVersionStatus` 对齐（本次裁决）**：`PUBLISHED`（原 `LISTED`）与 `PENDING_REVIEW`（原 `REVIEW_PENDING`）都改成技能侧的写法。动机不是"看起来一致"——两个枚举会在同一段代码里同时出现（`PluginSubmitStateService`、`MyPluginAppService` 既比提交单状态又比版本状态），词序相反的拼写让 grep 无法区分。**只改取值名，不加不删状态**：`SCAN_PASSED` / `APPROVED` / `PUBLISHING` 是插件独有的真实链路（扫描在提交 worker 内同步完成、上传型来源要代发），技能侧没有；技能侧的 `DRAFT` / `SCANNING` / `SCAN_FAILED` / `UPLOADED` 在这里也没有——版本行是扫描通过后才创建的（`PluginSubmitStateService#markScanPassed`），扫描进度记在 `plugin_submission` 上。**这些是链路差异，不要为了对齐补上，会造出不可达的死状态**。存量值由 `V10005__plugin_version_status_align_skill.sql` 改写（含 `ck_plugin_version_status` / `ck_plugin_submission_status` 重建与 `idx_plugin_version_published` / `uq_plugin_submission_active` 谓词重建）。**审计事件名 `PLUGIN_LISTED` / `PLUGIN_VERSION_LISTED` 刻意保留不改**：它们是动作名（"被上架"这个事件），不是状态取值，而且已经写进 `audit_event` 行与前端埋点清单——改名会把同一段历史切成两套词汇，比不一致更难查。
>
> **`APPROVED` 的重试是"回到自己"而不是"回到审核"**：`PUBLISHING → APPROVED` 不是回滚审核结论，只是把"待代发"这件事重新挂回队列；`review_task` 已结案，不会重新出现在审核队列里（重复审同一份产物没有意义）。
>
> **闸门顺序（用户第二次裁决，覆盖 v2.2；审核条件已按技能侧对齐，见 `../18-plugin-review-alignment.md`）**：扫描 → **审核（按可见范围：PUBLIC / NAMESPACE_ONLY）** → 代发 → 上架。理由：审核不该发生在产物已经被推到可安装的位置之后。**这条顺序的代价换了个方向**——审核通过后代发可能长期失败（凭据/保留策略/网络），版本停在 `APPROVED` 上不了架；但它不再是"审核期包已可安装"（那个风险随 `PUBLISHED` 一起消失），而是"审核通过却上不了架"，见 §14.1 A11 与 §4.6 附表。**注意"代发"这一步只对 zip/folder 存在**（见上一条）：npm/git 的链路是"扫描 → 审核（如需）→ 上架"，A11 那条风险对它们**不成立**——这也正是 `PRD §13` R7/R9 只谈"上传型来源"的原因。
>
> **拒绝不需要撤包**：`REJECTED` 时制品从未离开暂存区，私服上本来就没有 `name@version`，因此不存在"撤销已发布制品"的动作。原因：**审核发生在代发之前**，没有可撤的制品。v2.2 的 `revoke_state` 五态、撤销 worker、人工清理出口等**已删除，勿恢复**。

| 事件 | 前置条件 | 副作用 | 审计 |
|---|---|---|---|
| 落库为 SCAN_PASSED | 扫描 `review`/`clear`（**两个空间都一样**） | 版本行；**制品留在暂存区**；不进索引 | `PLUGIN_VERSION_CREATED` |
| 转 PENDING_REVIEW | 空间**需审核** | 建 `review_task(PLUGIN_VERSION)`；通知审核人；**私服无该版本** | `PLUGIN_VERSION_AWAITING_REVIEW` |
| 免审直接 PUBLISHING | 空间**免审** 且来源 `zip`/`folder` | 进代发队列 | `PLUGIN_VERSION_PUBLISH_SCHEDULED` |
| 免审直接 PUBLISHED（npm/git） | 空间**免审** 且来源 `npm`/`git` | 同一事务内置 `PUBLISHED` + `published_at=now` + `markDirty`；**不写 `next_attempt_at`、不进代发队列、不出现 `PUBLISHING`** | `PLUGIN_VERSION_LISTED`（detailJson 带 `sourceType`，用于区分"代发成功"与"本就无需代发"两类上架） |
| 审核通过 → APPROVED | 版本 `PENDING_REVIEW`、任务 pending，来源 `zip`/`folder` | `APPROVED` 且 **`next_attempt_at = now`**（不设这一列会被队列谓词过滤掉）；review_task 结案；worker 下一轮领走代发；**审核结论不回滚** | `PLUGIN_REVIEW_APPROVED` |
| 审核通过 → 直接 PUBLISHED（npm/git） | 版本 `PENDING_REVIEW`、任务 pending，来源 `npm`/`git` | review_task 结案；**同一事务内**置 `PUBLISHED` + `published_at=now` + `markDirty`；**`APPROVED` 不落库**、不排代发 | `PLUGIN_REVIEW_APPROVED` + `PLUGIN_VERSION_LISTED`（同一事务两条） |
| 审核拒绝 → REJECTED | 版本 `PENDING_REVIEW`、任务 pending | `REJECTED`（终态）；review_task 结案；暂存包按保留策略清理；**无撤包动作** | `PLUGIN_VERSION_REJECTED`（含 reviewer / comment） |
| 代发重试 | 私服 5xx / 连接失败 | `publish_attempt++`；`next_attempt_at=now+backoff`；自环等待 | `PLUGIN_PUBLISH_RETRY`（warning 级） |
| 代发成功 → PUBLISHED | 私服返回 2xx | `published_at=now`；`PUBLISHED`；`markDirty` | `PLUGIN_VERSION_LISTED` |
| 代发失败（需审核空间） | 4xx 不可重试，或 `publish_attempt >= maxAttempts` | 停在 `APPROVED`；`publish_error` 落脱敏原因；提交侧记 `PUBLISH_FAILED`；**审核结论保留** | `PLUGIN_PUBLISH_FAILED` |
| 代发失败（免审空间） | 同上 | 退回 `SCAN_PASSED`；提交侧记 `PUBLISH_FAILED` | `PLUGIN_PUBLISH_FAILED` |
| 手动重试发布 | 管理员（`SKILL_ADMIN`/`SUPER_ADMIN`）或作者，版本 ∈ {`APPROVED`, `SCAN_PASSED`} 且父插件未上架；幂等（重复调用不改首次审计） | `publish_attempt` 清零、`next_attempt_at=now`，回队列 | `PLUGIN_VERSION_PUBLISH_RETRIED` |
| 撤版 YANKED | 所有者 / 空间 ADMIN/OWNER / `SUPER_ADMIN`；平台治理入口 `POST /api/v1/admin/plugins/versions/{versionId}/yank`（`SKILL_ADMIN` / `SUPER_ADMIN`，与技能侧同构，逐版本悲观锁）；`status='PUBLISHED'`；理由可选（自由文本进审计） | 从索引移除（下一轮）；tarball 保留；若撤掉的是最后一个 `PUBLISHED` 版本 → `latest_version_id` 清空（派生展示态自动回落到「待上架」，**不允许"已上架但无可安装版本"**；容器 `status` 不变）、否则回填剩余最高 PUBLISHED 版本、`markDirty`；作者在「我的插件」看到「已无可安装版本」，恢复上架必须先有至少一个可上架版本；**撤版是单向终态**（与技能侧一致，不提供恢复），npm 同版本不可重发，误撤后只能发新版本号 | `YANK_PLUGIN_VERSION`（含 reason） |

**"已通过/待上架"三态（`SCAN_PASSED` 未审、`APPROVED` 待上架、`PUBLISHING` 上架中）的可见性**（产品裁决 + 新链路补充）：三者都**没有可安装制品**，对非成员一律按"未上架"处理——详情页 404、安装文档 404、不进索引；空间成员与作者在「我的插件」/空间插件 tab 可见，能看到当前阶段、失败原因（`publish_error`）、`publish_attempt` 与「重试发布」入口。**作者本人还能打开详情页**：同一个 `GET /plugins/{ns}/{slug}` 按 `resolutionMode=OWNER_PREVIEW` 返回草稿口径，阶段、失败原因与重试入口都在那一页上（`10-api-portal-openapi.md §7.2.3`）；空间成员只是列表可见、点进详情仍是 404。理由：非成员看到它没有任何可行动作，只会误以为市场里有个坏插件；而作者必须看得见"卡在哪一步"。**这三个态只对 `zip`/`folder` 存在**：npm/git 版本从扫描通过（或审核通过）那一刻起就是 `PUBLISHED`，不存在"已通过但没上架"的窗口，作者也不会看到"等待发布"。

### 5.3 `plugin_submission`

**入口前的用户确认（PRD §6.3 v2.19 ⑨）**：`RECEIVED` 只能由**确认弹窗点「确认发布」后发出的那一次** `POST /submissions` 受理产生。第一步「下一步：确认」只打开 `ConfirmSubmitDialog`，**不发请求、不建 submission、不产生任何状态或审计**；弹窗「返回编辑」放弃本次确认回到表单。本状态机不含"待确认"态——**未确认前系统里不存在该提交**，因此 `DRAFT` 也不对应任何库行（表单是纯前端状态）。两步时序见 §4.1，API 调用时机见 §7.2。

```mermaid
stateDiagram-v2
    [*] --> RECEIVED: 确认发布 → 同步校验通过 (202)
    RECEIVED --> MATERIALIZING: worker claim
    MATERIALIZING --> VALIDATION_FAILED: 包名/版本与声明不符 / 来源不可达(非重试)
    MATERIALIZING --> RECEIVED: 可重试 (网络/5xx), 记 attempt + backoff
    MATERIALIZING --> SCANNING: 物化成功, 复核一致
    SCANNING --> SCAN_RED: 裁决 red (报告落库, 挂本提交)
    SCANNING --> SCAN_FAILED: 报告不可解析 / schemaVersion 未知
    SCANNING --> RECEIVED: 503 排队 / 504 超时 / 网络错误 (可重试)
    SCANNING --> PENDING_REVIEW: 裁决 review / clear，空间需审核
    SCANNING --> PUBLISHING: 裁决 review / clear，空间免审 + zip/folder
    SCANNING --> PUBLISHED: 裁决 review / clear，空间免审 + npm/git（无需代发）
    SCAN_RED --> CANCELED: 作者改包重提 / 超期归档
    PENDING_REVIEW --> PUBLISHING: 审核通过（zip/folder）
    PENDING_REVIEW --> PUBLISHED: 审核通过（npm/git，直接上架）
    PENDING_REVIEW --> REVIEW_REJECTED: 审核拒绝（制品从未推送）
    PUBLISHING --> PUBLISHING: 可重试失败 (自环, attempt + backoff)
    PUBLISHING --> PUBLISHED: 代发成功
    PUBLISHING --> PUBLISH_FAILED: 重试耗尽 / 不可重试
    PUBLISH_FAILED --> PUBLISHING: 重试发布（作者或管理员）
    PUBLISHED --> [*]
    SCAN_FAILED --> [*]
    REVIEW_REJECTED --> [*]
    PUBLISH_FAILED --> [*]
    VALIDATION_FAILED --> [*]
    CANCELED --> [*]
```

| 状态 | 含义 | 前端展示 | 终态 |
|---|---|---|---|
| `RECEIVED` | 已受理，等待/等待重试 | 「排队中」+ 已等待时长 | 否 |
| `MATERIALIZING` | 下载/解包/规范化 tarball | 「准备安装包」 | 否 |
| `SCANNING` | 静态扫描 | 「正在进行能力披露」 | 否 |
| `SCAN_RED` | 命中红线，报告已存档待裁决 | 「有红线」+ 证据 + 改包重提指引 | **否**（可被作者重提取代） |
| `PENDING_REVIEW` | 扫描通过、等人工审核（仅需审核空间） | 「等待审核」（`PRD §6.5` 原文）；副行**固定文案**「该版本尚未发布，通过后才会进入插件市场与索引」（`PRD §6.5` v2.15 原文） | 否 |
| `PUBLISHING` | 代发私服（**仅 zip/folder**，可自环重试） | 「上架中」（`PRD §6.5` 原文；**不写"内部源"、不解释来源差异**） | 否 |
| `PUBLISHED` | 流程成功结束、已上架 | 按 `PRD §8.4` 四行判定表：公开空间 + `PUBLIC` →「已上架」；公开空间 + `NAMESPACE_ONLY` →「仅命名空间」；任一空间 + `PRIVATE` →「私有」；私有空间 + `PUBLIC`/`NAMESPACE_ONLY` →「已通过（仅空间内可见）」。**不得只按"空间是否公开"猜**（判定入口唯一，见 §8.1 `PluginVisibilityPolicy`） | 是 |
| `SCAN_FAILED` | 扫描失败且重试耗尽 | 「扫描未完成，可重试」 | 是 |
| `REVIEW_REJECTED` | 审核拒绝（制品从未进入私服） | 「未通过」+ 理由 | 是 |
| `PUBLISH_FAILED` | 发布失败（**仅 zip/folder**，重试耗尽/不可重试） | 「发布失败」+ 脱敏原因 + 「重试发布」 | 是（可经重试回到 `PUBLISHING`，不重走扫描与审核） |
| `VALIDATION_FAILED` | 异步复核不通过 | 「包信息与声明不一致」 | 是 |
| `CANCELED` | 红线超期归档或被重新提交取代 | — | 是 |

> **这张表的「前端展示」列就是用户可见文案的唯一来源**（`plugin.submit.progress.stage.*` 与 `plugin.versionStatus.*` 的取值都从这里抄），实现时不得另造词。五条硬约束：
> 1. **成功终态只有四个文案，且必须按 `PRD §8.4` 四行判定表取**：公开空间 + `PUBLIC` →「已上架」（唯一进公共索引的一档）；公开空间 + `NAMESPACE_ONLY` →「仅命名空间」；任一空间 + `PRIVATE` →「私有」；私有空间 + `PUBLIC`/`NAMESPACE_ONLY` →「已通过（仅空间内可见）」。`PUBLISHED` 的语义是"市场可见"，非 `PUBLIC` 或私有空间没有市场面，所以都不叫"已上架"。**不得只按"空间是否公开"猜**——`NAMESPACE_ONLY` / `PRIVATE` 在公开空间下同样是"上架但不进索引"，在公开空间里显示「已上架」是 §16 S24 点名的反例。不要在页面上另造状态名（技能侧的"发布技能"按钮文案属另一域，不受此约束）。
> 2. **进度链与徽标是两个表面，各归各位**：① **进度链阶段名**（提交后看进度的地方）= 排队中 / 准备安装包 / 正在进行能力披露 / **等待审核**（仅团队空间）→ **上架中**（仅 zip/folder）→ **已上架 / 仅命名空间 / 私有 / 已通过（仅空间内可见）**（终态四选一，按 §8.4 判定表取，不按"空间是否公开"猜）；② **审核页/详情页的暂存包标识** = `sha512` + 扫描指纹 + **固定文案**「该版本尚未发布，通过后才会进入插件市场与索引」（**不再有「已代发（审核中）」这类措辞**——那个标识存在的理由是"审核期已可安装"，链路反转后该理由消失）。
> 3. **任何用户可见表面（页面、进度、失败原因、风险提示、安装文档、通知、运营物料）都不得出现「代发」「内部源」「私服」这类平台内部动作或内部分发通道的说法**（`PRD §6.2` v2.15 原文："这是内部实现差异，不得出现在任何用户可见文案里"）。只写"发布 / 上架"。这条比措辞偏好更硬：**来源差异一旦泄漏到文案，用户就会开始问"为什么我的包要走内部源、别人的不用"，而答案（npm 包本来就在源上）恰好解释了平台的可信边界之外的东西**。内部术语（`plugin_version.status` 注释、worker 名、审计 detailJson、运维手册）不受此约束——那里本来就要区分"代发"与其他动作（§16 S20 有静态门禁）。
> 4. **来源决定进度链长度，且文案不解释差异**（`PRD §6.5` v2.15："不同来源耗时不同，文案不解释差异"）：zip/folder 在「等待审核」（需审核空间）之后多一段「上架中」；npm/git **直接到「已上架」**，前端进度链据此跳过该段，**不显示"无需发布"之类的解释性文案**。免审空间（私有）是「正在进行能力披露」后直接「上架中」（zip/folder）或「已上架」（npm/git），**中间不出现「等待审核」**。
> 5. 阶段顺序与 `PRD §6.5` 逐字一致（v2.15 定顺序、v2.18 补终态表述）：中间段就是「… → 等待审核 → 上架中」，**终态四选一**——已上架 / 仅命名空间 / 私有 / 已通过（仅空间内可见），按 §8.4 判定表取；`PRD §11` 验收第 8 项已按此展开，走查时照这串念（拿 `NAMESPACE_ONLY` 插件走，终态就该是「仅命名空间」）。`PRD §11` 第 17 项另有一条硬约束——**npm 与 Git 来源没有"发布失败"这一步，审核通过即上架**。

| 迁移 | 触发 | 前置条件 | 副作用 | 审计 |
|---|---|---|---|---|
| → `RECEIVED` | HTTP 受理 | 同步校验全通过 | 写 submission；`attempt_count=0` | `PLUGIN_SUBMISSION_CREATED` |
| → `MATERIALIZING` | worker `claim` | `next_attempt_at <= now` 且 lease 空闲/过期 | 写 `lease_until`、`lease_owner` | — |
| → `SCANNING` | 物化完成 | tarball `sha512` 已记录，包名/版本一致 | 写 `staged_tarball_key` | — |
| → `SCAN_RED` | 裁决 red | `redLines` 非空 | **写报告 `SUCCESS+RED`（`plugin_scan_report.plugin_submission_id`，`attempt_no`）**；不建版本、不写私服、不标脏索引 | `PLUGIN_SCAN_RED`（含 code 与 fingerprint） |
| → `PENDING_REVIEW` | 裁决 review/clear**且空间需审核** | 建版本（`SCAN_PASSED`）→ 立即转 `PENDING_REVIEW` | 建 `review_task(PLUGIN_VERSION)`；通知审核人；**制品留在暂存区，私服无该版本** | `PLUGIN_SCAN_PASSED` |
| → `PUBLISHING`（免审，zip/folder） | 裁决 review/clear**且空间免审** | 建版本（`SCAN_PASSED`）→ 立即代发 | 调 `NpmRegistryPort.publish` | `PLUGIN_SCAN_PASSED` |
| → `PUBLISHED`（免审直上，npm/git） | 裁决 review/clear**且空间免审** | 建版本（`SCAN_PASSED`）→ 同一事务置 `PUBLISHED` | `published_at=now`；`markDirty`；**不调 `NpmRegistryPort.publish`**（npm 的制品本就在源上、git 按地址+提交号分发） | `PLUGIN_SCAN_PASSED` + `PLUGIN_VERSION_LISTED` |
| → `PUBLISHING`（审核后，zip/folder） | 审核通过 | 版本 `PENDING_REVIEW`、任务 pending | 版本 → `APPROVED` → worker 领走；`review_task` 结案 | `PLUGIN_REVIEW_APPROVED` |
| → `PUBLISHED`（审核后直上，npm/git） | 审核通过 | 版本 `PENDING_REVIEW`、任务 pending | 版本 → `PUBLISHED`（**`APPROVED` 不落库**）；`review_task` 结案；`markDirty` | `PLUGIN_REVIEW_APPROVED` + `PLUGIN_VERSION_LISTED` |
| `PUBLISHING` 自环 | 私服 5xx / 连接失败 | `attempt_count < maxAttempts` | `attempt_count++`、`next_attempt_at = now + backoff(2^n, cap 5m)` | `PLUGIN_PUBLISH_RETRY`（warning 级） |
| → `PUBLISHED` | 代发 + 落库成功 | 私服返回 2xx | 版本 `PUBLISHED`；回填 `plugin_scan_report.plugin_version_id`；`published_at=now`；`markDirty` | `PLUGIN_VERSION_LISTED` |
| → `SCAN_FAILED` | 解析失败或重试耗尽 | `attempt_count >= maxAttempts` 或不可重试错误 | 写 `error_code` | `PLUGIN_SCAN_FAILED` |
| → `REVIEW_REJECTED` | 审核拒绝 | 版本 `PENDING_REVIEW`、任务 pending | 版本 `REJECTED`（终态）；**无撤包动作**——制品从未推送 | `PLUGIN_VERSION_REJECTED` |
| → `PUBLISH_FAILED` | 代发不可重试/耗尽 | 私服 4xx 或 `attempt_count >= maxAttempts` | 版本停在 `APPROVED`（需审核）/ `SCAN_PASSED`（免审）；`publish_error` 落脱敏原因；**审核结论不回滚** | `PLUGIN_PUBLISH_FAILED` |
| `PUBLISH_FAILED` → `PUBLISHING` | 作者或管理员点「重试发布」 | 版本 ∈ {`APPROVED`, `SCAN_PASSED`}，父插件未上架；幂等 | `attempt_count` 清零、`next_attempt_at=now`；**不重走扫描与审核** | `PLUGIN_VERSION_PUBLISH_RETRIED` |
| → `VALIDATION_FAILED` | 复核不一致 | — | 写 `error_code` | `PLUGIN_SUBMISSION_INVALID` |
| 可重试回退 | 5xx/超时/503 | `attempt_count < maxAttempts` | `attempt_count++`、退避 | `PLUGIN_SUBMISSION_RETRY`（warning 级） |
| → `CANCELED` | 重新提交取代或红线超期 | 非终态 | 释放 lease；红线场景保留报告 | `PLUGIN_SUBMISSION_CANCELED` |

补充规则：
- **重试计数只有一处**：退避与 `maxAttempts` 由提交的 `attempt_count` 维护；版本侧 `PUBLISHING` 只是镜像状态，不独立计数（`plugin_version.publish_attempt` 仅用于排障与"该版本被代发过几次"的追溯）。**代发是唯一的重试链**——撤包链路已随链路反转删除（§13 #16）。
- **`SCAN_RED` 不进活动唯一索引**：红线是"待裁决"而非"在途"，作者改包后应立即能重提，不被旧提交挡住（见 §6.2 的 `uq_plugin_submission_active`）。
- **`PENDING_REVIEW` 与 `PUBLISHING` 都在活动唯一索引内**：二者都属于在途，同 `name@version` 不允许再提交一次。
- **红线超期归档**：`SCAN_RED` 持续 30 天无新提交 → 转 `CANCELED`（报告与 tarball 保留）。
- **审核期不因时效重扫**：审核用提交时的报告，不做"报告超过 N 天自动重扫"。过时风险见 §14.1 A12，作者可重新提交以获取新报告。
- **审核期暂存包必须可读**：`PENDING_REVIEW` 状态期间 `staged_tarball_key` 不得被清理任务回收（清理任务只处理终态行），否则审核页只能看到 sha512 看不到内容，审核人被迫"盲批"（§14.1 A18）。可浏览窗口与清理时机见 §6.4。
- 重试上限：`maxAttempts = 5`（默认），耗尽后一律终态，**不无限重试**——否则一条坏包会永久占用 worker。

### 5.4 `plugin_index_state`

```mermaid
stateDiagram-v2
    [*] --> DIRTY: 首次部署 (seed 行)
    DIRTY --> BUILDING: worker claim (gen = gen + 1)
    BUILDING --> CLEAN: 校验通过 + 指针切换 + gen == built_gen
    BUILDING --> DIRTY: 强校验失败 (lease 释放, 保留上一版)
    BUILDING --> BUILDING: 构建期间再次标脏 (gen 前进, 立即再来一轮)
    CLEAN --> DIRTY: 任一影响索引的状态变化
    CLEAN --> CLEAN: 304 / 命中缓存
```

| 迁移 | 触发 | 前置条件 | 副作用 |
|---|---|---|---|
| → `BUILDING` | 定时器 | `dirty = true` 且 lease 空闲/过期 | `gen++`、写 lease |
| → `CLEAN` | 构建成功 | 强校验 0 错、指针切换成功 | `built_gen = gen`、`current_key`、`current_etag`、`last_built_at` |
| 保持 `DIRTY` | 校验失败 | — | `last_error`、释放 lease、告警 |
| 立即重跑 | 构建期间 `gen` 前进 | — | 不等待下一个 tick |

**索引状态与可见范围的关系（`PRD §3.4` v2.16）**：`plugin_index_state` 描述的是**整份索引**的构建状态（`DIRTY` / `BUILDING` / `CLEAN`），**不承载单个插件的"未收录原因"**，因此本节**不新增枚举值**。单个插件对外展示的「索引状态」列（`已收录` ／ `待重建` ／ `未收录：空间为私有` ／ **`未收录：可见范围非公开`** ／ `未收录：最新版本裁决为有红线` ／ `未收录：无已上架版本`，六值照抄 `PRD §3.4`）由 `PluginVisibilityPolicy.evaluate(plugin, namespace, actor)` 的 `inIndex` + 原因派生，**判定只此一处**（§8.1 收录前置条件）。可导致该列变化的两类动作——可见范围缩窄（§7.2 的 `PATCH .../visibility`）与空间公开性变更——都必须 `markDirty`，靠下一轮重建把条目加进或剔出索引。

---

