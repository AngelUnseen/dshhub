# 插件审核链路与技能侧对齐（2026-12-10 裁决）

本文件记录一次**产品裁决**：插件发布的审批链路与技能发布不一致，**以技能侧为准**。
它覆盖此前设计中"审核只按空间类型判定"的口径（`proposal.md`、`03-flow-submit.md`、
`06-domain-state-machines.md`、`17-plugin-visibility-alignment.md` 中相关段落），其余扫描闸门、
暂存包保留、代发与索引契约不变。

## 基准（技能侧，逐字）

| 环节 | 技能侧实现 |
|---|---|
| 是否审核 | `visibility != PRIVATE` 即送审；`PRIVATE` 免审（`SkillPublishService`） |
| 提审入参 | `version` + `targetVisibility`（`PUBLIC\|NAMESPACE_ONLY`），写入 `skill_version.requested_visibility` |
| 审核通过 | `PUBLISHED` + `published_at` + latest 指针 + `skill.visibility = requested_visibility`（`ReviewService`） |
| 私有确认 | `PRIVATE` + `UPLOADED` → `PUBLISHED`（`SkillReviewSubmitService#confirmPublish`） |
| 直发 | `SUPER_ADMIN` 提交即 `PUBLISHED`，不建审核任务（`autoPublish`） |
| 新发布 | 自动撤回同技能旧的 `PENDING_REVIEW` 版本并删除待审任务 |
| 互斥 | 存在待审的可见范围申请时，拒绝发布 / 提审 / 确认（`assertNoPendingVisibility`） |

## 对齐后的插件链路

1. **审核触发**：`PluginSubmitRouting.requiresReview(PluginVisibility)`，`PUBLIC` / `NAMESPACE_ONLY`
   送审，`PRIVATE` 免审。空间类型与成员数不再参与判定。
2. **私有版本**：扫描通过停在 `UPLOADED`（与技能侧 `confirm-publish` 之前的状态一致），
   不建代发任务、不写指针、不标脏索引。
3. **确认发布**：`PRIVATE` + `UPLOADED` → 上架一次。zip/folder/git 登记内部代发任务
   （`PUBLISHING` 由 worker 领走），npm 直接 `PUBLISHED` + latest 指针 + 索引重建。
   与"重试失败代发"彻底分开，后者仍走 `PluginPublishRetryService`。
4. **提审**：`POST .../submit-review` 必填 `targetVisibility`，写入
   `plugin_version.requested_visibility`；审核通过时写回 `plugin.visibility`。
5. **直发**：受理时若提交人持有 `SUPER_ADMIN`，在版本上落 `auto_publish=true`；
   扫描完成后跳过审核（仍保留扫描与代发闸门）。
6. **新发布覆盖**：受理前先撤回同插件 `PENDING_REVIEW` 版本（改回 `UPLOADED` 并删待审任务），
   再判同坐标是否可替换（见第 8 条）。顺序与技能侧 `SkillPublishService` 一致。
7. **互斥**：受理 / 提审 / 确认三处都先校验"无待审的范围申请"。
8. **同坐标替换**：已存在的 `name@version` 只有两种结果——`PUBLISHED` / `YANKED` / `PUBLISHING` /
   `PUBLISH_FAILED` 抛 409 冲突；`DRAFT` / `SCAN_FAILED` / `UPLOADED` / `REJECTED` 删除旧版本及其制品后
   按新提交受理（`PluginGovernanceService#deleteReplaceableVersionArtifacts`，可替换集合与技能侧
   `REPLACEABLE_VERSION_STATUSES` 逐字一致）。制品清理含待审任务、扫描报告行、暂存包与版本行
   （`plugin_publication_task` 由外键级联带走），并记 `PLUGIN_VERSION_REPLACED` 审计。

## 刻意保留的差异（不以技能侧为准）

| 差异 | 理由 |
|---|---|
| 扫描在审核之前（技能是提审即建任务、扫描异步随后） | 插件审核人必须看到真实扫描报告；红线版本不得进入审核队列 |
| zip/folder/git 审核通过仍需代发才能 `PUBLISHED` | 制品不在私服上就不能安装；这是插件的来源特性，技能包不存在该步骤 |
| 提审/确认只接受 `UPLOADED`，不接受 `DRAFT` | 插件的 `DRAFT` 表示"尚未扫描"，与技能侧历史 `DRAFT` 不是同一件事 |
| 驳回必须填写理由 | 比技能侧更严格，不构成语义冲突 |
| 审核通过仍校验父插件状态与报告归属 | 插件版本挂在容器上，技能侧同名校验解决的是另一类冲突 |
| 冲突错误码沿用 `plugin.error.bumpVersion`（技能侧为 `error.skill.version.exists`） | 插件侧已有独立错误码体系与前端映射表 `plugin-error-codes.ts`；改码会同时打断前端一码一动作的映射，且语义完全等价（都是"版本号没升"） |
| 替换时额外记 `PLUGIN_VERSION_REPLACED` 审计 | 技能侧靠受理事件留痕；插件侧另有独立的版本删除动作，AGENTS.md 要求发布/删除链路保留审计轨迹 |

## 数据与迁移

`V10001__plugin_market.sql` 的 `plugin_version` 段含两列（原为独立的 `V10010`，已随迁移合并收进这一个文件）：

- `requested_visibility VARCHAR(20)`：与 `skill_version.requested_visibility`（V32）**逐字一致**，
  不因当前最长取值只有 `NAMESPACE_ONLY`（13 字符）而收窄；
- `auto_publish BOOLEAN NOT NULL DEFAULT FALSE`：受理时的 `SUPER_ADMIN` 直发标记。

历史上还有一个 `V10011` 回填迁移（判据曾是"TEAM 空间且成员 ≥2"的旧口径产物）：

1. 历史 `PENDING_REVIEW` 版本补记 `requested_visibility = plugin.visibility`。这些行当时请求的范围
   就是容器当次范围，属**等价事实而非推测**；不补会让它们走"审核通过不改范围"分支。
2. `visibility = PRIVATE` 且停在 `PENDING_REVIEW` 的版本改回 `UPLOADED`（清 `next_attempt_at`），
   对应 `review_task` 置 `SUPERSEDED`。不改的话作者点 `confirm-publish` 会因状态不是 `UPLOADED`
   而失败，同时审核队列里留一条永远不会被正确裁决的任务。

**合并后这条回填不再需要**：它的唯一作用对象是"已经被旧判据写坏的历史行"，而十六个迁移合并成
`V10001` 的前提就是库里没有历史行（本地库随容器重启清空，没有存量数据要迁移）。旧口径本身也早已
不在代码里——判据改为"可见范围单点决定是否送审"，空库从第一行版本起就写对。
保留这段记录只为说明当时为什么要回填，不再对应任何可执行语句。

不动其它状态的版本：`PUBLISHED` / `REJECTED` / `YANKED` 是既定事实，改写等于篡改历史结论。
迁移不写 `audit_event`：审计表要求真实操作者与请求上下文，迁移进程没有可信 actor，
伪造一条反而污染审计链，收敛事实以迁移文件本身为记录。收敛后不额外触发索引重建——
被改动的 `PRIVATE` 版本本来就不在索引候选集内（索引只收 `PUBLIC` + 公开空间）。

### 迁移在真实库的执行证据（2026-12-10，合并前的记录）

> 下面这段是**合并前**（`V10010` / `V10011` 各自独立存在时）在 dev 库上的执行记录，留作历史证据。
> 迁移合并进 `V10001` 后不再有 `10010` / `10011` 两个版本号，列定义仍逐字相同。

两侧都跑了，一条是「迁移能上去」，一条是「正文语义对」：

1. **Flyway 实际应用**：本地 dev 库（PostgreSQL 容器）由 `10009` 前进到 `10011`，
   `flyway_schema_history` 中 `10010` / `10011` 均 `success = t`；
   `plugin_version.requested_visibility` 落为 `varchar(20)`、`auto_publish` 落为
   `boolean not null default false`，与实体注解一致（运行时 `ddl-auto: validate` 未报错，说明映射吻合）。
2. **回填正文语义**：dev 库里没有历史脏数据（`plugin_version` 当时只有一条 `SCAN_FAILED`），
   因此造了一组"旧形状"夹具在**单事务内**跑正文再 `ROLLBACK`，全程不留痕（事后核对
   `plugin` / `namespace` 计数为 0）。断言到四件事：
   - `PUBLIC` + `PENDING_REVIEW` → `requested_visibility` 补成 `PUBLIC`，状态**不动**；
   - `PRIVATE` + `PENDING_REVIEW` → 状态回 `UPLOADED`，且该列**保持 NULL**
     （证明回填 1 的 `p.visibility <> 'PRIVATE'` 过滤生效，没有把非法值写进只允许两值的列）；
   - 对应 `review_task` 由 `PENDING` → `SUPERSEDED`；
   - 已裁决的 `APPROVED` 任务、以及 `SKILL_VERSION` 主题的陈旧 `PENDING` 任务**均未被顺手改写**。

## 错误码表对齐（2026-12-10，第三轮）

受理链路改完后暴露出前端码表的既有缺口：`web/src/features/plugin/plugin-error-codes.ts` 只登记了 51 条，
而服务端冻结契约 `PluginMarketContract` 有 58 条。缺的 7 条会让用户看到降级文案
「操作未完成，请稍后重试或联系管理员」，**丢掉 PRD §6.4 要求的那句下一步**：

| 缺失码 | 原先的表现 | 现在 |
|---|---|---|
| `PLUGIN_CONFLICT_BUMP_VERSION` | 版本号没升时只给通用错误，没有"改版本号"这一步。替换语义上线后每次重传已上架版本都会走到它，命中率变高 | 映射 `plugin.error.versionExists.title` + guidance `BUMP_VERSION`，并**渲染按来源分流的动作句** |
| `PLUGIN_PREVIEW_KEY_INVALID` / `_NOT_FOUND` / `_OWNERSHIP_MISMATCH` / `_EXPIRED` | 预检票据失效时只给通用错误，用户不知道该重新选包 | 各自一句专属文案，guidance `NONE` |
| `PLUGIN_PREVIEW_REFERENCED` / `_WARNINGS_UNCONFIRMED` | 同上（前者目前仅内部撤销入口可达，一并登记） | 同上 |

配套两件事，缺任一件这个缺陷就没真正修好：

1. **结果面板补「下一步」**（`plugin-submit-result.tsx`）：原来只渲染 `descriptor.i18nKey`，
   而 `pluginVersionExistsHintKey` 是**死代码**（只在测试里被调用）。现按 guidance 判定是否渲染第二行，
   动作句由新增的 `pluginBumpVersionHintKey(details.sourceType)` 三档给出：`git` → 去仓库升版本、
   `npm` → 去上游 npm 发、`zip`/`folder`/来源缺失 → 改包内 `package.json` 的 version。
   只读机器字段（`guidance` / `details.sourceType`），不解析文案。
2. **加一条防漂移护栏**（`plugin-error-codes-parity.test.ts`）：直接读 `PluginMarketContract.java`
   的字符串字面量，断言「服务端能抛的码 ⊆ 前端已登记」「前端不凭空多码」。这类缺陷不会让任何构建失败，
   只有差集断言能挡住；已做证伪（把 `PLUGIN_CONFLICT_BUMP_VERSION` 从码表删掉，
   护栏与计数两条断言同时变红，恢复后全绿）。

## 文档同步

| 文档 | 处理 |
|---|---|
| `docs/prds/plugin-market/plugin-market-v1.0-prd.md` | 顶部加「勘误 E1（2026-12-10，覆盖全文，不升版本号）」：给出「个人空间免审 / 团队空间送审」→「按可见范围判定」的逐句替换表与受影响小节清单；§6.3 的发布策略段与阶段文案按新口径直接改写并标注裁决来源。冻结稿不逐句重写，避免与 §9 权限矩阵、§12 分期等正当使用「团队空间」的表述混淆。 |
| `proposal.md`、`design/backend/03-flow-submit.md`、`design/backend/06-domain-state-machines.md`、`design/17-plugin-visibility-alignment.md` | 按新判据更新，并在文首标注口径来源；保留历史决策记录不删除。 |
| `tasks.md` | 新增 T28 记录本次 7 项对齐、验收证据与未做项；T11/T13 的历史勾选记录原样保留。T11 勾选记录里「待裁决 ③ `PENDING_REVIEW` 口径取 TEAM 空间且成员 ≥2」由 T28 关闭。 |
| `web/src/i18n/locales/*.json` | 补四语言 `plugin.draft.stage.UPLOADED`（"扫描通过，待确认发布"）。原链路里 `UPLOADED` 不可达所以漏键无害；PRIVATE 版本现在停在该态，缺键会让详情页"在途版本"横幅显示原始 key。另补四语言 6 条 `plugin.error.preview*`（见「错误码表对齐」）。核查确认插件侧不存在其他「仅团队空间」「团队空间审核」一类判定文案（`team space` 只出现在命名空间加入 / 预览导航等空间属性场景）。`plugin-key-parity.test.ts` 9 例、`plugin-submit-i18n.test.ts` 4 例全绿。 |
| `web/src/api/generated/schema.d.ts` | **已重新生成**（`pnpm run generate-api` → 运行中的 `localhost:8080/v3/api-docs`）。本改动带来 `PluginSubmitReviewRequest.targetVisibility`（必填，pattern `PUBLIC\|NAMESPACE_ONLY`）。同时被带进来的是同 worktree 里他人未提交的 `GET .../versions/{version}/file`（文件浏览端点）——生成物是服务端的镜像，一并同步是正确结果，不是本次语义的一部分。文件为生成物，禁止手改。 |

## 已裁决（2026-12-10，第二轮）

两项原「待产品确认」已由用户拍板，不再悬置：

- **平台空间不做特殊处理**（用户：「和技能侧同构，插件侧不需要搞特殊」）。`GLOBAL` / `CATALOG` 空间中
  不持有 `SUPER_ADMIN` 的成员发布 `PUBLIC` / `NAMESPACE_ONLY` 版本**照常进审核队列**，不再有"平台空间免审"
  这类旁路。代码无需改动——判据已单点收敛在 `PluginSubmitRouting.requiresReview(visibility)`，空间类型
  从受理链路彻底移除；此裁决把"不做例外"写成明确约束，防止后续以"平台空间例外"为名重新引入分支。
- **同版本号重传改为技能侧的替换语义**（用户：「改成技能侧的替换未发布版本」）。落地见「对齐后的插件链路」
  第 8 条；受理顺序同步调整为技能侧的「先撤旧待审 → 再判同坐标」，该顺序由
  `PluginPublishAppServiceTest#withdrawHappensBeforeCoordinateCheck` 用 `InOrder` 钉住，
  并做过证伪（把两行调换后该断言报 `VerificationInOrderFailure`，恢复后 5/5 绿）。

遗留的**未改动**项仅一条：PRD 勘误 E1 采用"全文替换表 + 局部改写"而非逐句重写——冻结稿的 §9 权限矩阵
行名「审核插件版本（团队空间）」描述的是**审核人身份**（该空间的空间管理员），不是判定口径，故意保留原样。
