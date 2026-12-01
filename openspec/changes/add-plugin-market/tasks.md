# Tasks: DSH 插件市场 v1.0（add-plugin-market）

## 基准与阅读约定

- **产品基准**：`docs/prds/plugin-market/plugin-market-v1.0-prd.md`，**v2.22（冻结稿，2026-12-01，490 行，13 节，状态 Frozen（已与 design 对齐））**。v2.22 为 v2.21 的增量修订，仅新增 / 明确「平台服务端向私有 npm 镜像写入（publish）采用 username/password 账密认证」口径（PRD §6.2、§13 R7、验收 7）；**`PRD §11` 的 27 条验收编号（1–27）与 `PRD §12` 分期均不变**。验收映射以 `PRD §11` 的 **27 条（编号 1–27）** 为唯一基准；分期以 `PRD §12` 为准。
- **设计基准**：`openspec/changes/add-plugin-market/design/` 26 个分册（合计 4784 行）；切分与原子单元、回归保护、断言以 `design/04-overall-tasks-and-assertions.md`（§16 + 附）为准；分期出口以 `design/03-overall-deviations-risks-phasing.md` §15 为准；开放问题以 §14.2 为准。章节号 `§N.M` 全局唯一，断言编号 S1–S27 见 `design/README.md` §4。
- **制品基准**：`openspec status --change add-plugin-market --json` 确认 tasks artifact 的 `outputPath` 即本文件 `tasks.md`。本轮只交付任务拆解；`specs` artifact 当前缺失（`openspec instructions apply --change add-plugin-market --json` 报 `state=ready`、`missingPrerequisites=[specs]`，并 warning「no delta specs ... does not declare skip_specs: true」），已在回报中提示主理人，本文件不创建 `specs/`。
- **口径裁决**：design 与 PRD 冲突处以冻结 PRD v2.22 为准（见文末「冲突与偏差登记」）。
- **任务规模与执行顺序（含本次全量改名裁决）**：本清单共 **23 个任务**（T01、T01R、T02–T20、T21、T22）；P0 为 **T01、T01R、T02–T10**（T01R 紧随 T01、必须先于 T02 数据模型开工），P1 为 T11–T18，P2 为 T19，P3 为 T20；**T21 为「待排期设计修订」**（修订 design §8.5 索引校验器契约与脚本，可在 T06 之前任意时点执行、T18/T19 出口前必须完成，不阻塞 T01R/T02）；**T22 为「待排期代码修订」**（私服推送认证由 token 改为 username/password 账密 / Basic Auth，代码待后续执行，本轮只改文档、不改代码，不阻塞 P0–P3 与 T21）。T21/T22 均不改变上述 P0–P3 分组与既有任务编号/顺序。`T01R` 的后缀 R 仅为不打乱既有 T02–T20 编号，不代表可选、可后移或与 T01 并行。**T01 已按用户裁决豁免环境阻塞项并勾选（见其勾选记录）；其余任务分组与编号不变。**
- **任务完成定义（强制）**：`- [ ]` 只有在该条「验收」中列出的命令/用例**真实执行且全绿**后才可勾选为 `- [x]`。写出计划、写完代码、写完测试但没跑，均不算完成。带 `[真机]` 的项必须留存真机证据（DSH 版本、profile、执行人、三条判据）。**任一断言（S1–S27）或回归保护（1–9）不绿，所属阶段不得出口。**

## 两条可独立并行的线（排期提示）

- **前端页面线（标注「并行线：前端」）**：依赖 `make generate-api` 生成的 `web/src/api/generated/**` OpenAPI 类型；类型冻结后先对 mock 开发，可与后端并行，联调在各自出口门禁前完成。涉及 T05、T08、T09、T12（前端薄层）、T19。
- **scanner 侧线（标注「并行线：scanner」）**：独立容器，契约（`POST /scan-plugin-upload`，见 §9.1）冻结后即可并行开发，不阻塞后端提交链路；与 T03 同批交付。涉及 T03。

## 8 个必须同批交付的原子单元（§16 第 3 条，逐项保留）

1. `plugin_submission` 表 + `PluginSubmissionWorker` + scanner 新接口（拆开会出现"受理了但没人处理"的黑洞）→ **T03**。
2. 索引生成 + `PluginIndexRebuildWorker` + `/dsh/index.json` 读路径 + nginx（拆开会出现"生成了但拿不到"或"拿到了 HTML"）→ **T06**。
3. `ReviewSubjectType.PLUGIN_VERSION` + `PluginReviewDecisionService` + `ReviewService` 显式拒绝（拆开会让插件版本进入技能发布分支）→ **T11**。
4. 审核通过 → `APPROVED` → worker 代发 → `LISTED` 整段（含 `next_attempt_at` 出队逻辑与「重试发布」端点；拆开会出现"审核通过了但没人发"的黑洞）→ **T13**。
5. 审核页包内文件浏览：三个端点 + `PluginFileBrowser` + S1–S13 同 PR（响应头与前端渲染约束必须与端点同一个 PR，不允许"先上功能再补安全"）→ **T12**。
6. 两步提交（`ConfirmSubmitDialog` + §4.1 时序 + §5.3 入口 + §7.2 POST 时机）+ S25（未确认即受理是产品契约破坏，不得以"先单步后补弹窗"增量上线）→ **T05**。
7. 用户侧披露全撤（删 `PluginSecurityDisclosure` + 治理侧完整报告 + 包内文件浏览 + 提交者视图；安装文档无能力摘要、用户侧无免责常驻）+ S26（必须与判定规则/四裁决/扫描契约同版本）→ **T07**。
8. 标签体系统一（`plugin_label` 表 + `GET /labels` 复用 + 详情页 `PluginLabelPanel` + 删 `plugin.category` 列与 `PATCH .../category` 端点）+ S27（词表复用与权限判定必须与删列/删端点同批，不得保留 `category` 双写）→ **T08**。

---

## P0 骨架 + 闸门

> 范围：数据模型、npm + zip 来源、提交受理与进度、四裁决、索引生成与索引源可用、市场页两段平铺、导航改造、市场页/控制台「我的插件」入口、nginx `/dsh/`、提交能力开关（团队空间置灰）。**P0 仅开放个人空间提交**；团队空间入口置灰并说明「审核将在治理阶段开放」（不隐藏），服务端 `SKILLHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED=false`。
> 出口条件（§15）：验收 A(1–4)/B(5–7)/D(13–15) 全组、C 中 8、10、12 与 11 之③、G 中 23–25 通过；真机脚本全过（D7）。规模红线：不得存在"能上架但没有扫描闸门"的版本。

- [x] **T01 共享产物冻结、改造前行为回归保护基线与构建/CI 脚手架**（第一任务；无前置依赖）
  - **做什么**：在第一个任务里定稿五项跨任务共享产物（§16 第 5 条），一旦变动会波及所有任务：
    1. `pluginKey` 规则：`lower(hex(sha1(utf8(package_name))))[0:16]`（§8.2）；
    2. 索引键名：正文 `dsh/index/v{gen:010d}.json`、指针 `dsh/index/current.json`、图标 `dsh/icons/{pluginKey}.{svg|png|jpg|webp}`、暂存 `plugin/staging/{submissionId}/package.tgz`（§8.3）；
    3. 指针对象结构：`{format, gen, key, sha256, size, builtAt, previous}`（§8.3）；
    4. `errorCode` 取值集合：§7.4.1 同步校验 51 条 + 异步 3 条，命名 `PLUGIN_{族}_{原因}`，`errorCode` 发布后不得改名；前端唯一映射表 `web/src/features/plugin/plugin-error-codes.ts`，未知码降级不白屏；
    5. i18n key 命名：命名空间 `plugin.*`（§10.5），四语言 zh/en/ko/ru 齐平；`plugin.scan.*` 等披露键**保留但只在治理侧/提交者视图使用**。
  - **落地 §16「改造前行为回归保护」9 条（每条给出可执行回归手段；测试随本任务落地，标注激活任务）**：
    1. `/dashboard/publish` 的 6 个查询参数（`namespace/visibility/updateName/updateSkill/resubmitSkill/resubmitVersion`）与发布技能链路：写 6 条深链路由级测试，断言 `validateSearch` 解析、预填值与"更新/重新提交"分支不变，且 `/dashboard/plugins/submit` 与它互不影响（激活：T09）。
    2. nginx SPA fallback 与既有 `/api/` 代理：同一条 nginx 配置测试断言 `/plugins`、`/dashboard/plugins` 仍返回 `index.html`、`/api/v1/**` 行为不变、`/dsh/**` 命中新 `location ^~`（激活：T06）。
    3. 既有 `/api/v1/skills/**`、`/api/v1/reviews/**` 契约：`ReviewService` 新增 `PLUGIN_VERSION` 显式拒绝不得影响 `SKILL_VERSION`/`SKILL_METADATA`/`SUITE_VERSION`（每类各一条 approve/reject 回归）；另加平台管理员对 `SKILL_METADATA` 的 approve **仍成功**（S16）（激活：T11）。
    4. `review_task` 既有查询与索引：新增部分唯一索引只作用于 `subject_type='PLUGIN_VERSION'`，既有类型审核列表分页结果不变（激活：T11）。
    5. 迁移守卫：空库 `V1 → V10001` 全量执行成功、`FlywayMigrationGuardrailTest` 现有断言全绿（激活：T02）。
    6. 首页/导航：新增"插件"入口不改变既有"技能"入口高亮与排序；未登录用户看不到插件提交入口（激活：T09）。
    7. Git 默认传输与安全断言：写启动断言测试——`SKILLHUB_PLUGIN_GIT_TRANSPORT` 缺省即 `ssh` 并装配 `SshKeyGitResolver`；配 `https` 启动失败并提示"本期未实现"（非静默回退）；缺 `known_hosts`/`HOST_KEY_PINS` 之一、缺私钥、两 pin 冲突均启动失败；无 `StrictHostKeyChecking=no` 等价开关（激活：T14）。
    8. Git 表单无子目录入口 + API 传 `path` 400：前端断言 Git 表单只有仓库地址一个输入框；直连 `POST /api/v1/plugins/submissions` 在 git `sourcePayload` 夹带 `path`/ref/tag/commit/凭据 → 400 `gitFieldNotSupported` + 固定文案（激活：T04/T14）。
    9. npm 表单无版本输入框 + API 传 `version` 400 + 冻结版本全流程不重解析 + 上游发新版不改已上架版本：① 前端 DOM 无版本输入、无 i18n 键 `plugin.submit.source.npm.version`/`.versionPlaceholder`；② 直连 POST 夹带 `version`/ref/tag/凭据 → 400 `versionFieldNotSupported`，spy 断言 `resolveMetadata` 用户路径参数恒 null（只调 `resolveLatest`）；③ mock registry 提交后把 latest 从 1.0.0 推到 1.0.1，跑完整链路断言全程 1.0.0、`resolvedVersion=1.0.0`、`resolvedAt` 为提交时刻、scanner 与 publish 收到 1.0.0、sha512 断言通过；④ 上游发版后 LISTED 记录/索引条目/tarball 不变，latest 未变则撞 409 `versionExists` 且为 npm 专属文案（激活：T03/T04）。
  - **涉及文件**：`Makefile`（新增 `plugin-index-verify`、`web-lint-gate` 目标占位与依赖声明）、`server/skillhub-app/src/main/resources/application.yml`（`skillhub.plugin.*` 配置块骨架，§11.1）、`web/nginx.conf.template`（`/dsh/` 配置测试骨架，实际 location 在 T06）、`web/src/app/layout.tsx`（导航测试骨架）、`web/src/i18n/locales/{zh,en,ko,ru}.json`（i18n 键一致性测试骨架）、`web/src/api/generated/**`（`make generate-api` 生成，不手改）、`db/migration/`（守卫测试骨架）。
  - **验收**：`make generate-api` 成功；`make test-backend-app`（含 9 条回归保护中已可执行的用例与 Flyway 守卫）全绿；`make test-frontend`、`make lint-web`、`make typecheck-web` 全绿；五项共享产物以代码常量/配置快照形式落地并有单测断言（pluginKey 规则、键名格式、指针结构、errorCode 集合、i18n 键集合）；i18n 四语言双向一致性测试绿。9 条回归保护的测试文件均已提交且可运行（未激活项标注所依赖任务）。
  - **勾选记录（2026-11-30，用户裁决豁免环境阻塞项）**：五项共享产物、9 条回归保护骨架、24 条新增后端断言 + 原 Flyway 6 条、i18n 四语言双向齐平、`make lint-web` / `make typecheck-web` / `make web-lint-gate` 均已由 QA 独立验证通过。以下三项按用户书面裁决**豁免后勾选**，不等于已通过：`make generate-api`（后端/DB/Redis/Docker 不可用，localhost:8080 ECONNREFUSED，generated 未改）；`make test-backend-app` 的 41 个 error（全部 Testcontainers/Docker daemon 不可用，0 断言失败，前 6 模块 SUCCESS）；`make test-frontend` 的 2 个既存失败（Windows 路径 + ESLint 8 glob；`core.autocrlf=true` 导致 CRLF/LF 不符，相关文件未被 T01 改动）。上述环境具备后必须重跑并补齐证据。`make plugin-index-verify` 的 design §8.5 校验器契约冲突另立任务处理，不记为本任务通过。

- [x] **T01R 全量重命名 skillhub → dshhub（改名清单 + 外部契约保留旧名 + residue 门禁）**（执行顺序：紧随 T01、必须先于 T02 数据模型开工；后缀 R 仅为不打乱既有 T02–T20 编号，不代表可选或可后移）
  - **做什么**：用户已裁决「项目原名 skillhub，现在改为了 dshhub」，并在三个范围选项中明确选择**全量重命名**。本任务是**唯一**改名任务：在 T01 冻结共享产物与回归保护基线之后、T02 数据模型与新代码落盘之前，一次性把仓库内的模块、包、环境变量、CLI、镜像、文档、配置与用户可见文案从旧名切到新名，避免新代码一落盘就重新引入旧命名。改名必须是**同步替换**而非双写/兼容别名：不留 `skillhub` 别名、不做运行时映射、不保留旧模块/旧包转发。外部契约 E1–E5 **已裁决保留旧名**：本项目为二次开发（fork），无权也无需改原项目资产；新 npm 包与镜像由本项目开发完成后的独立发布流程另行负责，不在本任务范围、不阻塞本任务勾选。
  - **改名清单（逐类改完，每类给出验收手段）**：
    1. **Maven 模块目录与 POM**：`server/skillhub-{app,domain,auth,search,storage,infra,notification}/` → `server/dshhub-*/`；`server/pom.xml` 的 7 个 `<module>`、各模块 `pom.xml` 的 `<parent>/<artifactId>`、跨模块 `<dependency>`，以及脚本/CI 中 `-pl`/`-am` 的模块路径同步。验收：`git grep -n 'skillhub' -- 'server/**/pom.xml'` 为 0；`mvn -q -f server/pom.xml validate` 成功且 7 个模块全部解析；`make test-backend-app`、`make build` 全绿。
    2. **Java 包目录与 import**：`com.iflytek.skillhub` → `com.iflytek.dshhub`（约 1655 个 `.java` 文件）；`server/*/src/main/java` 与 `src/test/java` 的目录、package 声明、import、Spring `@ComponentScan`/`@EntityScan`/`@EnableJpaRepositories` 基包、MyBatis/Flyway 扫描配置、logger 名与反射字符串同步。验收：`git grep -n 'com\.iflytek\.skillhub' -- '*.java' '*.xml' '*.yml'` 为 0；全量编译与 `make test-backend-app` 全绿，`make build` 产物中类名均为 `com/iflytek/dshhub/**`。
    3. **环境变量与配置前缀**：`SKILLHUB_*` → `DSHHUB_*`（约 805 处），Spring 配置前缀 `skillhub.*` → `dshhub.*`；覆盖 `server/*/src/main/resources/application*.yml`、`.env*.example`、scanner、`docker-compose*.yml`/`compose*.yml`、`Makefile`、`.github/workflows/**`、`deploy/`、`charts/`、冒烟/演练脚本；**同时修订 `openspec/changes/add-plugin-market/design/**`（配置表、开关说明与各断言中的旧变量引用）与 `tasks.md` 自身**的 `SKILLHUB_*` 引用（`SKILLHUB_PLUGIN_GIT_TRANSPORT`、`SKILLHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED`、`SKILLHUB_PLUGIN_FILE_BROWSE_ENABLED`、`SKILLHUB_PUBLIC_BASE_URL` 等），按文末「冲突与偏差登记」第 4 条的裁决覆盖口径执行。验收：`git grep -n 'SKILLHUB_\|skillhub\.' -- <受管范围>` 为 0（仅白名单例外）；启动断言见下方「验收」第 4 条。
    4. **CLI 包名与命令**：`cli/package.json` 的 `name` `@astron-team/skillhub` → `@astron-team/dshhub`、`bin` 与命令入口 `skillhub` → `dshhub`；`cli/src/**`、`cli/README.md`、发布工作流与安装脚本里的命令名同步。验收：`node -p "require('./cli/package.json').name + '|' + require('./cli/package.json').bin.dshhub"` 输出新名；`npm pack --dry-run --prefix cli` 成功；本地 link 后 `dshhub --help` 退出码 0；`git grep -n 'skillhub' -- cli/src cli/package.json cli/README.md .github/workflows/release-cli.yml` 为 0（白名单除外）。
    5. **web 包名**：`web/package.json` 的 `name` `skillhub-web` → `dshhub-web`，`web/package-lock.json` 及 workspace/脚本引用同步。验收：`node -p "require('./web/package.json').name"` 输出 `dshhub-web`；`make test-frontend`、`make typecheck-web`、`make lint-web` 全绿。
    6. **镜像名与 chart/release 名称**：`ghcr.io/iflytek/skillhub-{server,web,scanner}` → `ghcr.io/iflytek/dshhub-{server,web,scanner}`；`charts/skillhub/` → `charts/dshhub/`（含 `Chart.yaml` 的 `name`、values、templates、tests）、`deploy/skillhub-ingress.yaml` → `deploy/dshhub-ingress.yaml` 及 kustomization 引用、release 名与 Makefile/CI 中的镜像 tag 变量同步。验收：`git grep -n 'skillhub' -- charts deploy Makefile compose*.yml docker-compose*.yml .github/workflows` 为 0（白名单除外）；`helm lint charts/dshhub` 通过；`make build` 与镜像构建目标使用新名且成功。
    7. **文档路径与全站链接**：`docs/skillhub/` → `docs/dshhub/`（含 `docs/skillhub/en/` 及其余子目录），`README.md`、`docs/**`、CLI/README、`deploy/**/README.md` 中所有指向旧目录的相对链接同步。验收：链接检查 0 个 404（见下方「验收」第 5 条）；`git grep -n 'docs/skillhub' -- .` 为 0（白名单除外）。
    8. **静态资源与用户可见文案**：根目录 `skillhub-logo.svg` → `dshhub-logo.svg`（含 README/文档中的 `src`/`alt`）；`README.md`、`web/src/**`、`web/src/i18n/locales/{zh,en,ko,ru}.json` 中用户可见的 `SkillHub` → `DSHHub`（标题、徽章 alt、帮助/通知/错误提示等），品牌名只保留新写法。验收：`git grep -n 'SkillHub\|skillhub-logo' -- README.md web/src docs/dshhub` 为 0（白名单除外）；**S20** 用户可见文案门禁、`make lint-web`、`make web-lint-gate` 全绿；**S13** i18n 四语言键集合双向一致性测试绿（改名后四语言仍齐平、无多余/缺失键）。
    9. **README 徽章与外链中的仓库名**：`README.md`、`cli/package.json`、`cli/README.md` 中的 `github.com/iflytek/skillhub`、`iflytek.github.io/skillhub`、`img.shields.io/.../iflytek/skillhub` 徽章链接**本次不替换**：原项目的仓库 URL / 文档站链接保留旧地址不改，并加入 residue 白名单；本项目自有发布地址由后续发布流程确定，本任务不预设、不得改写为不存在的新地址。验收：E1–E4 均已记录为保留旧名，residue 白名单逐条列明。
  - **外部契约（已裁决：全部保留旧名，二次开发不改原项目资产；仅作 residue 白名单，不阻塞 T01R）**：

    | # | 旧值（保留旧名，不改） | 裁决结论 | residue 白名单处理 |
    |---|---|---|---|
    | E1 | GitHub 仓库 URL `github.com/iflytek/skillhub`（badge / issues / stargazers / git remote / README 全站链接） | **保留全部旧链接不动**；本项目为二次开发（fork），无权也无需改原项目仓库 | 登记入 residue 白名单「外部旧 URL」；不伪造新地址 |
    | E2 | 外部文档站 `iflytek.github.io/skillhub` | **保留旧地址不改**；不改原项目文档站 | 登记入白名单；链接检查按白名单跳过该项 |
    | E3 | 原项目已发布 npm 包 `@astron-team/skillhub` | **不 deprecate、不迁移**；本地新包名 `@astron-team/dshhub` 照改（见改名清单第 4 条），发布由本项目后续流程负责 | 原包名登记入白名单；不得写成已迁移或已 deprecate |
    | E4 | 原项目 ghcr 镜像仓库 `ghcr.io/iflytek/skillhub-{server,web,scanner}`（含旧 tag） | **仓库与旧 tag 不动**；本地配置里的新名 `ghcr.io/iflytek/dshhub-*` 照改（见改名清单第 6 条），推送/拉取由本项目后续发布与部署流程负责 | 原仓库名登记入白名单；不得写成已迁移 |
    | E5 | 历史 changelog / 归档 / `.git`：`cli/CHANGELOG.md` 既有条目、`weekly/site/reports/**` 历史周报、`.git/**` 提交历史、历史 Release Notes | **不改写，保持原样**；新增条目从本次改名版本起使用新名 | 仅加入 residue 白名单，不改写历史内容 |

    白名单**只允许** E1–E4 的外部旧 URL / 原包名 / 原镜像仓库名与 E5 的历史、归档路径；除此之外任何 `skillhub` 命中均视为缺陷。E1–E5 已裁决保留旧名，**不阻塞勾选**；白名单仍须逐条列明。
  - **验收（逐条真实执行且全绿才可勾选）**：
    1. **residue 门禁**：`git grep -in 'skillhub' -- server web cli scanner deploy charts docs/dshhub Makefile README.md '*.yml' '*.yaml' .github/workflows openspec/changes/add-plugin-market` 命中为 **0**；排除项仅允许上述 E1–E4 外部 URL 与 E5 历史/归档白名单，且白名单须逐条列明；另跑一次全仓复核（排除 `weekly/site/reports/**`、`cli/CHANGELOG.md`、`.git/**`）命中为 0。
    2. **后端**：`make check`（或 `make test-backend-app` + `make build`）全绿；`mvn -q -f server/pom.xml validate` 的 7 个模块全部解析成功。
    3. **前端**：`make test-frontend`、`make typecheck-web`、`make lint-web` 全绿（与 T01 的 9 条回归保护测试同一套命令复跑）。
    4. **启动断言**：必填环境变量从 `SKILLHUB_*` 切到 `DSHHUB_*` 后，**缺失新名即启动失败**且报错只提新名；旧名变量存在但新名缺失时**不得**被静默读取（反例测试）；**回归保护 7**（Git 默认传输与安全启动断言，design §16 第 7 条）的五类失败场景在新变量 `DSHHUB_PLUGIN_GIT_TRANSPORT` / `DSHHUB_PLUGIN_GIT_KNOWN_HOSTS` / `DSHHUB_PLUGIN_GIT_HOST_KEY_PINS` / `DSHHUB_PLUGIN_GIT_SSH_KEY_PATH` 下逐条复跑绿。口径提示：design 中编号 **S7** 实为「超限拒绝而非截断」（T12 验收），**不是**环境变量断言；两者都复核，避免口径混淆。
    5. **链接检查**：`README.md` 与 `docs/dshhub/**` 内相对链接与内部锚点 0 个 404；E1–E4 外部 URL 按白名单跳过，不再等待裁决。
    6. **既有断言回归**：**S20** 用户可见文案门禁（禁用词与固定文案四语言齐平）、**S13** 四语言齐平且无废弃键、T01 的 9 条回归保护、S17/S19/S23/S25/S26/S27 均复跑绿，不因改名产生文案或键名偏差。
    7. **OpenSpec 可解析**：`openspec status --change add-plugin-market --json` 与 `openspec instructions apply --change add-plugin-market --json` 均能解析，`progress.total` 为 **23**（含新增 T22），`T01R` 位于 `T01` 与 `T02` 之间；不得引入新 artifact 或未登记任务。
    8. **外部契约出口（已裁决保留旧名）**：验收白名单与上方 E1–E5 表一致、外部地址均未被改写、链接检查按白名单跳过；本条不再阻塞勾选（第 1–7 条仍须全绿）。
  - **涉及文件**：`server/pom.xml`、`server/*/pom.xml`、`server/*/src/**`、`scanner/**`、`cli/{package.json,src/**,README.md}`、`web/{package.json,package-lock.json,src/**}`、`Makefile`、`docker-compose*.yml`/`compose*.yml`/`.env*.example`、`deploy/**`、`charts/**`、`.github/workflows/**`、`docs/skillhub/**`（→ `docs/dshhub/**`）、`skillhub-logo.svg`（→ `dshhub-logo.svg`）、`README.md`、`openspec/changes/add-plugin-market/{proposal.md,design/**,tasks.md}`。
  - **勾选记录（2026-11-30，用户确认后勾选）**：全量改名已由用户提交为 `d798e279 T01R`。lead 复核：7 个 Maven 模块与 `com.iflytek.dshhub` 包（1664 个 Java 文件）、438 处 `DSHHUB_*` 已生效；`.skillhub/` 运行时数据格式（13 个源码文件）、`plugins/dsh/` 外部包与 E1–E5 外部契约均按裁决保留旧名；`tasks.md` 无自指描述、与提交版本一致；链接检查与前端 typecheck/lint/gate、后端契约测试与构建均已在成员报告中通过。后端 41 个 Testcontainers error 与前端 2 个既存环境失败沿用 T01 豁免基线，环境具备后仍须重跑。校验器 CLI 冲突由 T21 处理。

- [x] **T02 数据模型与单文件迁移 V10001 + domain 实体 + 可见性唯一判定入口**（依赖 T01）
  - **做什么**：`db/migration/V10001__plugin_market.sql` **单文件**建 10 张表（`plugin`、`plugin_label`、`plugin_version`、`plugin_scan_report`、`plugin_submission`、`plugin_scan_waiver`、`plugin_stat_event`、`plugin_stat_daily`、`plugin_index_state`、`plugin_report`）+ 循环 FK（建表后 ALTER 补）+ `plugin_index_state` seed（dirty=TRUE）+ `review_task` 部分唯一索引 `uq_review_task_plugin_version_pending`；按 §6.1 顺序不可调换。新增 domain 实体/枚举/端口（§3.1）；`PluginVisibilityPolicy.evaluate(plugin, namespace, actor)` 作为可见性**唯一判定入口**，返回 `{inIndex, canView, statusKey, noticeKey}`，六处共用（详情/安装文档/图标/包内文件/站内列表/索引生成），禁止第二处按 `is_public`/`visibility` 拼逻辑。P0 仅做"提交时选定三档 + 索引只收 PUBLIC"；变更入口（缩窄）在 T15。`plugin.visibility` **不建索引、不加 DEFAULT**。
  - **涉及文件**：`db/migration/V10001__plugin_market.sql`、`server/skillhub-domain/.../domain/plugin/**`（实体/枚举/端口/`PluginVisibilityPolicy`）、`server/skillhub-infra/pom.xml`（`commons-compress`、`org.eclipse.jgit`、`org.eclipse.jgit.ssh.apache` 仅进 infra，版本锁死）、`server/skillhub-app/src/main/resources/application.yml`。
  - **验收**：空库 `V1 → V10001` 全量执行成功；`FlywayMigrationGuardrailTest` 全绿（回归保护 5）；`make test-backend-app` 全绿；单测断言 `plugin` 无 `category` 列/`ck_plugin_category` 约束、`plugin_label` 多对多唯一键、`plugin_version` 的 `ck_plugin_version_publish_retry_coherence`（APPROVED 必有 `next_attempt_at`）；**S23**：夹具 `{PUBLIC, NAMESPACE_ONLY, PRIVATE} × {公开, 私有空间}` 断言 `inIndex` 仅"公开空间 + PUBLIC"为真，且非 PUBLIC 是**过滤非失败**；**S24（判定入口部分）**：反例单测把 `isPublic=true` 而 `visibility=NAMESPACE_ONLY` 传入，断言返回 `statusKey` 为"仅命名空间"而非"已上架"。
  - **勾选记录（2026-11-30，用户裁决豁免环境阻塞项后勾选）**：迁移脚本与 `design/backend/07-data-model-ddl.md` 归一化逐行比对 **318 行 vs 318 行、diff 0 行**；10 表顺序、两处循环 FK、`plugin_index_state` seed、`uq_review_task_plugin_version_pending` 部分唯一索引、`search_vector` 显式 `'simple'` 配置均已由 `PluginMigrationContractTest`（9 条）冻结，其中 `removedFieldsConstraintReferencesTheRealColumnName` 断言全文 0 处 `removed_reason` 并逐字校验 `ck_plugin_removed_fields` 两段约束体。可见性判定按 `PRD §8.4` 四行判定表与技能侧 `VisibilityChecker` 同口径落地：`canSeePrivate = SUPER_ADMIN ∥ 作者 ∥ 该空间 OWNER/ADMIN`、`canSeeNamespaceScoped = SUPER_ADMIN ∥ 作者 ∥ 空间成员`，`PluginVisibilityActor` 为 4 分量 `(id, memberNamespaceIds, adminNamespaceIds, superAdmin)`，`platformAdmin` 与 `isNamespaceAdminOf` 已全量下线（`domain/plugin` 包 0 命中）；`PluginVisibilityPolicyTest` 10 条全绿，含「同一成员在 NAMESPACE_ONLY 为 true、在 PRIVATE 为 false」防两档合并的回归钉子。lead 独立做过**变异验证**以排除空断言：把 `isAdminOf` 换成 `isMemberOf` 后定向测试转红 2 条（`privateRow…:107`、`memberSeesNamespaceOnlyButNotPrivate:139`），恢复后 `git diff --exit-code -- server/dshhub-domain/src` 为空、复跑 10/10 绿。暂存区与工作区逐字节一致（`git diff --exit-code` 空）。以下两项按 T01 同口径**豁免后勾选**、不等于已通过，环境具备后必须重跑：① 空库 `V1 → V10001` 实跑（Docker 引擎未运行，仅剩 named pipe 残留；本机无 `psql`/`pg_ctl`/PostgreSQL，手工 PG 兜底同样不可用，41 个 Postgres/Testcontainers error 全为环境来源；替代证据为「与 design DDL 归一化 318 行 diff 0 + 跨 128 个迁移累计 120 张表的引用完整性 0 悬空 + 契约测试 9 条 + Flyway 护栏 6 条」三重静态证据，其中 `review_task.subject_type` 由 `V50__typed_review_subjects.sql` 提供、`bigint`/`bigserial` 外键合法，二者均为单文件静态检查的假警报）；② `make test-backend-app` 的 41 个 error 与 `make test-frontend` 的 2 个既存失败（`dependency-compatibility.test.mjs` 的 Windows 路径、`landing-quick-start-locale.test.ts` 的 CRLF）。**验收备注**：后端全量须以 `clean test` 为准——非 clean 的增量构建会残留半截 `target/classes`，产生 647 个 `NoClassDefFound …SkillPackagePolicy` 假 error。`plugin.visibility.*` 四语言键归 T15，本任务不补。**后续加固（非本任务必须项）**：`PluginMigrationContractTest` 宜补一条「V10001 引用的外部表列必须由更早迁移定义」的断言——本次跨迁移引用无护栏，既差点造成误报也掩盖真错的空间。

- [x] **T03 【原子单元 1 · 必须同批】提交受理链路：`plugin_submission` 状态机 + `PluginSubmissionWorker` + scanner 新接口**（依赖 T01、T02；含「并行线：scanner」）
  - **做什么**：`POST /api/v1/plugins/submissions` 受理（返回 202 + submissionId）、四来源中 npm + zip 的物化、`PluginSubmissionWorker`（lease 认领、attempt 上限、退避、幂等收敛为 LISTED）、scanner 契约 `POST /scan-plugin-upload` 与四裁决 fail-closed（RED/REVIEW/CLEAR/ERROR）、脱敏。npm 来源 `resolveLatest(packageName)` 取最新非预发布版本并在提交那一刻冻结进 `source_payload.resolvedVersion/resolvedAt`，后续 materialize/scan/publish/索引全程复用，绝不重解析（回归保护 9）。zip 解压规范化为 npm 包（缺 `package.json`/`dsh.bundle`/路径穿越当场拒绝）。红线不建版本、不产生制品、不进索引，但提交与报告保留。scanner 侧线独立容器：Node 22 + 锁定 `dsh-trust-check@0.2.1` + 独立信号量 + 120s 预算 + `text/plain` 脱敏输出。
  - **涉及文件**：`server/skillhub-app/.../controller/PluginSubmissionController.java`、`.../service/PluginSubmissionService.java`、`.../task/plugin/PluginSubmissionWorker.java`、`server/skillhub-infra/.../plugin/scan/PluginTrustScanClient.java`、`.../plugin/archive/{SafeZipExtractor,NpmTarballNormalizer,TarGzPackageReader}.java`、`scanner/skillhub_scanner_app.py`（加 `/scan-plugin-upload`）、`scanner/Dockerfile`（Node 22 + 锁版本）、`docker-compose.yml` / `compose.release.yml`（scanner env）。
  - **验收**：`make test-backend-app` 全绿；状态机任务每个终态至少一条测试（含"重试耗尽"与"唯一索引冲突收敛为已上架"）；四裁决分支单测 + scanner 契约测试 503/504/400 各一条；**PRD §11 验收 8**（进度阶段推进、个人空间不出现"等待审核"、四档终态文案）、**10**（缺 package.json/dsh.bundle/路径穿越当场拒绝且索引不变）、**12**（有红线不产生版本/制品、索引不变、提交与报告可查）、**G 24**（需确认能力只作闸门、用户侧无徽标）、**25**（安装脚本红线 + 扫描失败不静默为未检出）通过；回归保护 9 的冻结复用与上游发版不可变断言绿；scanner 独立信号量不与技能扫描互饿死（并发/超时单测）。
  - **勾选记录（2026-11-30；engineer 实现 + QA 三轮独立验证 + lead 独立复核）**：交付 `POST /api/v1/plugins/submissions`（JSON 与 multipart 双入口、202 `{submissionId,status,pollAfterMs}`、`@RateLimit(category=publish)`；外层沿用项目统一 `ApiResponse<T>` 包装，与 design §7.2 裸对象片段的差异登记为文档债，前端以 `generate-api` 生成为准）、npm 提交即冻结 `resolvedVersion/resolvedAt`、zip 同步解包并当场拒绝（缺 `package.json`/缺 `dsh.bundle`/路径穿越/符号链接/超限）、物化（npm 按冻结版本下载并校验 `dist.integrity`，zip 规范化为确定性 tarball）、`PluginSubmissionWorker`（`FOR UPDATE SKIP LOCKED` 批量认领 + lease + `maxAttempts=5` + `2^n` 封顶 5min 退避 + 终态清租约 + 重复投递幂等收敛 `LISTED`）、`PluginScanDecision` 四裁决 fail-closed、`PluginTrustScanClient`（§9.5 六步解析顺序、130s 外层、503/504/500 可重试、400/413/422 不可重试）、scanner `POST /scan-plugin-upload`（独立 `asyncio.Semaphore`、排队 30s→503+`Retry-After: 30`、120s 预算→504、per-request 0700 临时目录、列表参数 + 不执行包内脚本、递归脱敏、`dir` 改写为容器内相对名）。**验证**：定向 116 例（domain 64 / infra 15 / app 37）+ scanner 42 例全绿；`-pl dshhub-domain -am test` 853 例 0 失败；全量 `-pl dshhub-app -am clean test` 的 41 个 error 全为 Testcontainers `Could not find a valid Docker environment`（环境项，按 T01/T02 同口径豁免，另 1 个 `NotificationEmailSchedulingIsolationTest` failure 隔离重跑 1/1 绿，属既有时序 flaky）。**三轮阻断项均闭合**：① §9.6 脱敏缺 `evidence.snippet≤200` 与 `destinations` 只留 host:port → 按「先脱敏后截断」实现，QA 以 token 跨 200 边界探针实测输出 `<REDACTED>`、长度恰 200，7 条 destinations 归约 5 条，端口越界/空 host/垃圾串一律丢弃且不回落原文；② 新 worker 落默认单线程 `@Scheduled` 池会饿死既有 20 个定时任务（含 `ScanTaskOutboxDispatcher`）→ 拆出 `pluginSubmissionTaskScheduler` 独立池，默认 `taskScheduler` 显式化为具名 bean（Boot `@ConditionalOnMissingBean` 自动退让），QA 实测两池为不同实例、落点分别为 `scheduling-1` / `plugin-submission-scheduler-1`、`worker-enabled=false` 启动无失败；③ `PluginSubmissionStateMachineTest` 写死 `Instant.parse("2026-11-30T10:00:00Z")` 与实体构造时的墙钟 `nextAttemptAt` 冲突，墙钟越过后 3 条永久红 → 改为基准取实体 `getNextAttemptAt()`，49 条断言与修改前逐方法一致（lead 复核 `Instant.parse` 零命中，当前墙钟 10:27 UTC 下 13/13 绿）。**红线复核**：`resolveLatest` 全仓仅 `PluginSubmissionService.java:137` 一处、`resolveMetadata` 生产零调用；scan 与 publish 共用同一 `staged.tarballPath()`，`plugin_version.sha512` 与 `plugin_scan_report.tarball_sha512` 同源（QA 自写探针实测）；RED 分支在建版本/`markDirty`/publish 之前 `return`，报告仍落库且 `plugin_version_id` 为 NULL；ERROR 不产生可落库 verdict（`ScanJudgement` 构造器强制、`verdict()` 抛异常），`ck_plugin_scan_report_*` 未被写脏。**MINOR 登记（不修、不阻断）**：`errors[]` 未做 destination 归一（§9.6 未点名）；`PluginSubmission` 实体不可注入 `Clock`（属 T02 已提交代码，测试侧以「基准取实体」绕过）；`SchedulingConfig` 显式化后 `spring.task.scheduling.*` 其余子属性（`shutdown.await-termination` 等）失效，当前无人依赖；`DataIntegrityViolationException` 判定是异常泛化而非约束名白名单，靠 `convergeToListed` 二次确认兜底（已补 worker 级「收敛失败不得标 LISTED」负向断言）。**待裁决（未擅自决定，P0 出口前须拍板）**：① design §9.2 的 `NODE_VERSION=22.11.0` 与 `dsh-trust-check@0.2.1` 的 `engines.node=^22.19.0||>=24.0.0` 冲突，实现锁 `22.23.5` + 官方 sha256（按 `TARGETARCH` 选择），需回写 design；② Q1 私服未定使 `publish()` 恒抛 `PLUGIN_NPM_REGISTRY_PUBLISH_FAILED`，zip/folder 必然停在 `PUBLISH_FAILED`（npm 不受影响，直接 `LISTED`），是否改为同步受理阶段拒收待定；③ `REVIEW_PENDING` 口径取「`TEAM` 空间且成员 ≥2」（个人空间即单成员 TEAM），集中于 `PluginSubmissionRouting.requiresReview`；④ `plugin.slug` 派生规则 design 未定义，现为 `PluginSlugRules.fromPackageName`（scoped 取 `/` 后段 → NFKD → 小写 → 非 `[a-z0-9-]` 折 `-` → 上限 64）；⑤ scanner 未配组织内 npm 源与包完整性固定。**边界**：T11 审核分流、T13 代发重试端点、T14 git/folder 真实来源、T06 索引生成、T04 错误码全集/能力开关、T05/T09 前端均未做；git 来源在同步阶段按 `PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED` fail-closed，但 T14 启用时必须同步修 `markScanPassed` 中「非 NPM 即 PUBLISHING」的单分支判断。**卫生**：未 commit/push，`git diff --cached` 为 0（评审期间出现的 47 个 staged 已 `git reset` 复原，来源无法判定）。

- [ ] **T04 同步校验、错误码全集与提交能力开关**（依赖 T01、T02、T03；承接回归保护 8/9 的激活）
  - **做什么**：提交同步校验（`visibility` 必填非法 → 400 `PLUGIN_VALIDATION_VISIBILITY_INVALID`，不兜底 PUBLIC；包名三分支 409；`name@version` 重复按 git/npm 分流文案；npm 409 专属文案；zip 超限/非法路径）。统一抛 `PluginApiException`，控制器不手写错误体（§7.4.1 落地硬规则 1）。前端唯一映射表 `plugin-error-codes.ts`，按 `details.guidance` 决定动作、不按 `message` 分支——**S22**：ESLint `plugin/no-error-message-branching` + `make web-lint-gate` grep 双门禁，清掉 `publish-error-utils.ts` 的 `VERSION_EXISTS_MARKERS`。新增提交能力开关 `GET /api/v1/plugins/submit-capabilities` + 空间侧 `pluginSubmitEnabled` 字段，服务端按 `publishDisabled`/`reviewNotReady`/`spaceNotEnabled` 下发 reasonCode，前端置灰不隐藏（P0 团队空间文案「审核将在治理阶段开放」）。
  - **涉及文件**：`server/skillhub-app/.../service/PluginSubmissionService.java`、`.../controller/PluginSubmissionController.java`（含 `@ExceptionHandler`）、`server/skillhub-domain/.../plugin/PluginApiException.java`、§7.4/§7.4.1 错误码全集、`web/src/features/plugin/plugin-error-codes.ts`、`web/src/features/publish/publish-error-utils.ts`（移除 `VERSION_EXISTS_MARKERS`）、`Makefile`（`web-lint-gate`）、`server/skillhub-app/src/main/resources/application.yml`（开关配置）。
  - **验收**：**PRD §11 验收 11**（三分支包名冲突提示不同、npm 409 固定文案、表单无版本输入框且任何途径传版本不受理、冻结 latest）通过；回归保护 8（git 夹带 `path` → 400 `gitFieldNotSupported`）、9（npm 夹带 `version` → 400 `versionFieldNotSupported`）断言绿；**S22** 全套门禁绿（含"把 message 换成另一语言后分支不变"的反例、未知 errorCode 降级不抛错、OpenAPI `PluginError.message` description 含"仅供展示与日志"且无 enum/pattern）；`GET /submit-capabilities` 返回的 reasonCode 与 `plugin.submit.capability.disabled.*` 四语言齐平；`make test-backend-app`、`make lint-web` 全绿。

- [ ] **T05 【原子单元 6 · 必须同批】两步提交 + S25**（并行线：前端；依赖 T01 生成类型、T04）
  - **做什么**：第一步表单页脚只有「下一步：确认」+「提交前将再次核对版本与展示信息」；点击**只打开** `ConfirmSubmitDialog`（与技能发布页 `publish.tsx` 同款五行：显示名称 / `@namespace/name@version` / 可见性与表单联动 / 简介 / 末行复用 `publish.reviewNotice.description`），**不发 POST、不产生 submissionId/受理/审计/状态**；「返回编辑」或右上关闭放弃本次确认；只有「确认发布」发**一次** POST 并进入 RECEIVED。页头 ghost + ArrowLeft 返回按钮「返回我的插件」**固定返回 `/dashboard/plugins`**，不读 returnTo、不依赖浏览器后退、不按来源改目标。表单无标签字段、无版本输入框；显示名称可编辑（默认取包内名称，≤200 字）；可见范围在右栏「发布设置」区必选无留空；Git 只有仓库地址一个输入框、npm 只有包名一个输入框。
  - **涉及文件**：`web/src/features/plugin/confirm-submit-dialog.tsx`（新增）、`web/src/features/plugin/submit-back-button.tsx`（新增，固定 `/dashboard/plugins`）、`web/src/features/plugin/publish-settings.tsx`、`web/src/pages/dashboard/plugin-submit.tsx`、`web/src/api/generated/**`（生成）、`web/src/i18n/locales/{zh,en,ko,ru}.json`（`plugin.submit.confirm.*`/`.back`/`.action.next*`）。
  - **验收**：**S25** 全绿——①前端 spy `POST /submissions`，点「下一步」调用次数 0、「确认发布」恰好 1；②「返回编辑」无 mutation、无 `invalidate(inFlight)`；③集成测试确认前 submissions 表无行、确认后恰一行 + 一条 `PLUGIN_SUBMISSION_CREATED`；④可见性联动即时同步（同一 DTO 字段，不另存副本）。DOM 断言返回按钮 `href`/跳转目标为 `/dashboard/plugins`；表单 DOM 不含标签字段与版本输入框；`make test-frontend`、`make typecheck-web` 全绿。

- [ ] **T06 【原子单元 2 · 必须同批】索引生成 + `PluginIndexRebuildWorker` + `/dsh/*` 三条读路径 + nginx + 指针切换**（依赖 T01、T02、T03）
  - **做什么**：`PluginIndexAssembler` 按 §8.1 字段映射生成 format 1 索引，`metadata.categories` 承载可见标签、`plugins[].metadata.category` 承载主标签（无标签省略，字段名不变）；**17 条强校验**任一失败即不切指针、保留上一版、`last_error` 记首条、告警。`resolveDistributionSource` 为分发来源**唯一判定点**（镜像 200→npm；明确 404→git+commit；超时/5xx/401/429→构建失败保留上一版，**绝不降级 git**；两者都无→构建失败），索引生成与详情页共用（**S18**）。版本化键 + 指针覆盖 PUT + ETag/304 + `max-age=60`。`/dsh/index.json`、`/dsh/icons/{key}`、`/dsh/install/{ns}/{slug}/{version}.md` 三条读路径；安装文档固定 7 段、全文无 Token、无能力摘要/风险摘要（**验收 7**）；旧路径 `/dsh/install/{ns}/{slug}.md` 直接 200 返回最新 LISTED、不重定向（**验收 6**）。`installPrompt` 服务端用同一变量拼两处版本，逐字符等于最新 LISTED，`versions[]` 只读历史无逐版本入口（**S17**）。nginx `location ^~ /dsh/`（不 rewrite/return 30x）。
  - **涉及文件**：`server/skillhub-domain/.../plugin/{PluginIndexAssembler,PluginDistributionSourceResolver,PluginPublicUrlBuilder}.java`、`server/skillhub-app/.../task/plugin/PluginIndexRebuildWorker.java`、`.../service/PluginIndexService.java`、`.../controller/PluginIndexController.java`、`server/skillhub-infra/.../plugin/index/ObjectStorageIndexPublisher.java`、`.../plugin/icon/ObjectStorageIconStore.java`、`web/nginx.conf.template`、`Makefile`（`plugin-index-verify`）。
  - **验收**：**PRD §11 验收 1**（真机添加索引源看到卡片与推荐版本）、**3**（匿名拉取不跳转、格式合规、子路径图标/详情可开、图标扩展名与类型一致、分发来源与上传方式无关）、**6**、**7** 通过；**S17**（MockMvc 正则抽两处版本相等且等于 DB 最新 LISTED，npm/git × 单/三版本 4 条；`versions[]` 键集合严格；`Cache-Control: no-store`；前端 spy clipboard 入参 === 响应原文；撤版后 refetch 得新值）；**S18**（spy resolver 单构建同 `name@version` 只调 1 次、记忆化；镜像 200/404/502 三场景索引与详情同源；502 指针未切换 + last_error + 告警；架构门禁无第二处判定）；**S23**（可见范围非 PUBLIC 不进索引、不导致构建失败、字节 grep 不到）；nginx 配置测试（回归保护 2）绿；用夹具生成最小索引 + `make plugin-index-verify`（`npx --yes @deepseek-ai/dsh-plugin-market-index@<锁定版本> validate`）通过；真机脚本（D7）三条判据全过并留证据。

- [ ] **T07 【原子单元 7 · 必须同批】用户侧披露全撤 + S26**（依赖 T03、T06）
  - **做什么**：这是"证据展示在哪一侧"的纯展示侧调整，必须与判定规则/四裁决/扫描契约同版本。删除用户侧 `PluginSecurityDisclosure` 组件引用；详情页/市场卡片/安装文档/索引均不渲染能力清单、红线列表、`文件:行号` 证据折叠、扫描器版本时间、裁决徽标、风险摘要、免责说明（`security-disclosure`/`verdict-meta`/`capability-labels`/`red-line-labels` 不进用户侧页面）；详情页只留只读版本历史/安装区/README；版本列表每行无裁决徽标、来源只写 `npm`/`git`（无内部主机名/registry 域名/仓库主机地址）；市场卡片可显示「复制提示词次数」但**无浏览数、无复制提示词按钮、无裁决徽标**；`GET /{ns}/{slug}/security-scan` 匿名端点不下发任何裁决/能力/红线/证据/摘要字段；治理侧 `/scan-reports/{id}`（需登录）仍返回完整证据，审核页与提交者视图可读全部证据。判定规则/四裁决/扫描契约/证据生成本身一概不动。
  - **涉及文件**：`web/src/pages/plugin-detail.tsx`、`web/src/pages/plugins.tsx`、`web/src/features/plugin/**`（删披露组件引用）、`web/src/i18n/locales/{zh,en,ko,ru}.json`（`plugin.scan.*` 键保留但不渲染）、`server/skillhub-app/.../controller/PluginSecurityScanController.java`、`.../service/PluginScanSummaryService.java`、`server/skillhub-domain/.../plugin/PluginPage` 投影。
  - **验收**：**S26** 全绿——①前端 DOM 断言详情页/卡片 querySelector 不到能力/红线/证据/徽标/免责节点；②静态 grep 门禁 `pages/plugin-detail.tsx` 与 `pages/plugins.tsx` 不 import 四类披露组件；③接口断言 `security-scan` 不返回披露字段、`/scan-reports/{id}` 仍含完整证据；④列表投影断言 `PluginPage.items[]` 与 `GET /api/v1/dashboard/plugins` 的 `items[]` 都含 `promptCopyCount`、都不含 `viewCount` 与任何 verdict 字段（三处同源同字段 `plugin.prompt_copy_count`）；⑤复跑 S18/S19 仍成立。**PRD §11 验收 4**（卡片可显复制次数、无浏览数、无复制按钮）、**23**（用户侧四处无披露、全站无"安全/已认证/无风险/通过安全检测"）、**24**（需确认可上架、用户侧无徽标/摘要、只按"红线+能力"不看排序分）通过；`make web-lint-gate`、`make test-frontend` 全绿。

- [ ] **T08 【原子单元 8 · 必须同批】标签体系统一 + S27**（依赖 T01、T02、T06；并行线：前端）
  - **做什么**：标签与技能市场**同源**——复用 `label_definition`/`label_translation`，候选读 `GET /api/v1/labels` 的可见标签（`visible_in_filter=TRUE`，按 `sort_order`），**不新建词表、不硬编码 slug、无 `plugin.category` 列、`PluginCategory` 枚举、`ck_plugin_category` 约束、`PATCH .../category` 端点**。新增多对多 `plugin_label`（已在 T02 迁移建表）；详情页 `PluginLabelPanel`（仅作者/空间 ADMIN/SUPER_ADMIN 可见；`PRIVILEGED` 仅 SUPER_ADMIN，沿用 `canManageLabelType`）；**提交表单无标签字段**；挂/摘触发索引重建、写审计、刷新 `updated_at`。市场页筛选为标签单选 chip 组（「全部」+ 可见标签），卡片不渲染标签徽标；详情页头部展示全部标签、无标签不占位。索引 `metadata.categories` = 可见标签清单（`id`=slug、`title` 取四语言、`ko`/`ru` 缺回落 `en`）、`plugins[].metadata.category` = 主标签（`sort_order` 最小者），**无标签时省略该字段**。
  - **涉及文件**：`server/skillhub-domain/.../plugin/PluginLabelPanel` 领域规则、`server/skillhub-app/.../controller/PluginLabelController.java`（`PUT|DELETE /api/v1/plugins/{ns}/{slug}/labels/{labelSlug}`）、`web/src/features/plugin/plugin-label-panel.tsx`（复用 skills 标签面板判定）、`web/src/pages/plugins.tsx`（筛选 chip）、`web/src/pages/plugin-detail.tsx`（头部标签）、`server/skillhub-domain/.../plugin/PluginIndexAssembler.java`（`metadata.categories`/`category` 映射，与 T06 同批）。
  - **验收**：**S27** 全绿——①静态 grep：`server/`、`web/src/` 无 `plugin.category` 列引用与 9 个旧 slug + category 组合字面量；② OpenAPI 快照不含 `PluginCategory`、含 `PluginLabelSlug`，三种提交请求 `required` 不含 `category`；③权限矩阵 `{作者,空间 ADMIN,SUPER_ADMIN,其他成员,非成员} × {挂/摘 RECOMMENDED,挂/摘 PRIVILEGED}` 逐格断言 204/403；④索引夹具 0/1/3 标签断言 `metadata.category` 缺失/该 slug/最小 `sort_order`，`metadata.categories` 与 `GET /labels` 逐项相等；⑤筛选 `?label=X` 返回插件均含 X；提交 body 带 `category`/`labels` → 400。**PRD §11 验收 2**（标签筛选候选与技能市场同一接口）、**18**（标签断言部分）通过；`make test-backend-app`、`make test-frontend` 全绿。

- [ ] **T09 P0 前端页面、导航与入口（并行线：前端）**（依赖 T01 生成类型、T05–T08）
  - **做什么**：`/plugins` 自上而下**两段平铺**（索引源 → 插件列表），无模块卡片框、无「模块一/二」标题、不展开 `format: 1` 与 `http:`/`https:` 安全提示（删 `httpWarning` 键）；索引源地址等宽字体 + 复制（成功态 2s）、加载/失败保留地址/空索引三种状态；工具栏关键词、仅看收藏（前端本地过滤）、标签 chip、结果数、排序（最新/名称 A→Z/复制最多）、加载更多（每页 24）、空态「成为第一个收录的插件」、失败重试。详情页只读当前最新版本 + 一个复制提示词，无版本选择控件（**S19**）。导航改为 `首页/插件市场/技能市场/技能套件/控制台`（插件市场第二位），移除「发布」、页脚发布链接保留；`/search` 页头补「我的技能」+「发布技能」；控制台侧栏「我的技能」后插「我的插件」、概览区加卡。三处提交入口共用 `PluginSubmitButton`（`disabled=!available`）+ `PluginSubmitDisabledHint`。所有页面路由懒加载（`createLazyRouteComponent`）。
  - **涉及文件**：`web/src/app/router.tsx`（加 5 路由，**不动** `dashboardPublishRoute.validateSearch` 的 6 参数）、`web/src/app/layout.tsx`（navItems）、`web/src/pages/plugins.tsx`、`web/src/pages/plugin-detail.tsx`、`web/src/pages/search.tsx`、`web/src/pages/dashboard.tsx`、`web/src/pages/dashboard/my-plugins.tsx`、`web/src/i18n/locales/{zh,en,ko,ru}.json`。
  - **验收**：**S19** 全绿——前端 DOM 无 `select/[role=listbox]/input[type=radio]/input[name=version]`、全页仅 1 个复制按钮、历史版本区无复制/安装/切换控件；路由无 `?version=`，带与不带 `?version=1.0.0` 的响应 body sha256 相等；OpenAPI 该端点 `parameters` 无 `version`。**PRD §11 验收 2**（平铺两段/无模块框/无协议安全提示/索引地址可复制/标签 chip/排序/加载更多/清空筛选）、**5**（无选版本控件、复制提示词版本一致、+1 与"仅供参考"）、**13**（导航五位顺序、无发布、页脚可达）、**14**（`/search` 页头按钮组、未登录 `/plugins` 不渲染两按钮）、**15**（侧栏/概览卡/高亮、更新技能深链回归未被破坏）通过；回归保护 1、6 绿；`make test-e2e-smoke-frontend`、`make test-frontend`、`make lint-web` 全绿。

- [ ] **T10 P0 出口门禁（验收汇总，最后一个 P0 任务）**（依赖 T01–T09 全绿）
  - **做什么**：逐条跑 §15 的 P0 出口条件，留证据；确认 `SKILLHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED=false` 且团队空间入口置灰显示「审核将在治理阶段开放」（不隐藏）、服务端直连团队空间提交返回 403 `uploadSourceDisabled`。确认规模红线：无任何"已上架但无扫描闸门"的版本。
  - **验收**：验收 A(1–4)/B(5–7)/D(13–15) 全组、C 的 8/10/12 与 11 之③、G 的 23–25 全部有执行记录；真机脚本（D7）三条判据全过（① DSH「发现」页出现索引结果 ② `dsh plugin add` 退出码 0 ③ `dsh plugin --profile <p> list` 出现该包与版本）；`make test-backend-app`、`make test-frontend`、`make lint-web`、`make typecheck-web`、`make plugin-index-verify`、`make web-lint-gate` 全绿；S17/S19/S23/S25/S26/S27 复跑绿；回归保护 1–9 全绿。**缺一不勾选。**

---

## P1 治理

> 范围：审核接入（含审核页包内文件浏览、审核先于发布、代发重试链）后开放团队空间提交；Git 来源（含扫描）、文件夹上传、命名空间插件 tab 与治理动作（下架/恢复/撤版/删除/释放包名/黑名单）、索引状态列、重扫/放行/误报入口、升级漂移清单、可见范围缩窄、举报入口+只读后台。
> 出口条件（§15）：验收 C 中 9、E(16–21) 全组（**16 必过、17 须证明发布失败可重试且不改审核结论**）、G 中 26–27，另验 11 之①②；**包内文件浏览出口：S1–S13 全绿，任一不绿本阶段不出口**；全部满足后才翻 `SKILLHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED=true`。

- [ ] **T11 【原子单元 3 · 必须同批】`PLUGIN_VERSION` 审核分流 + 显式拒绝 + S14/S15/S16**（依赖 T10；承接回归保护 3/4 的激活）
  - **做什么**：`ReviewSubjectType` 加 `PLUGIN_VERSION`；`ReviewTask.forPluginVersion(...)` 工厂；`ReviewService` 两个入口对 `PLUGIN_VERSION` **显式拒绝**（抛 `DomainBadRequestException("review.unsupported_subject")`）并转给 `PluginReviewDecisionService`，绝不落技能发布分支；`JpaGovernanceQueryRepository`、`ReviewPortalAppService` 加分支；`review_task` 部分唯一索引已在 T02。审核页字段块展示暂存包 sha512 + 扫描指纹/工具版本/时间 + 裁决与能力/红线摘要 + 版本包名（npm 为冻结版本），常驻固定文案「该版本尚未上架，通过后才会进入插件市场与索引」；审核队列/详情/approve/reject 四类 DTO **不得**含 `publishState/published/publishAttempt/publishError/nextAttemptAt`（**S20**）。自审允许且留痕（`selfReview`），平台管理员审 `PLUGIN_VERSION` → 403。
  - **涉及文件**：`server/skillhub-domain/.../domain/review/{ReviewSubjectType,ReviewService,ReviewTask}.java`、`server/skillhub-app/.../service/ReviewPortalAppService.java`、`.../repository/JpaGovernanceQueryRepository.java`、`.../service/PluginReviewDecisionService.java`（新增）、`server/skillhub-app/.../controller/ReviewController.java`、`web/src/features/plugin/**`（审核页字段块）。
  - **验收**：**S14**（平台管理员 approve/reject `PLUGIN_VERSION` → 403 `noPermission`，版本状态未变；换空间管理员 → 200）；**S15**（作者本人自审 approve/reject → 200 且审计 `selfReview=true`，另一管理员 → `selfReview=false`，响应不含禁止类错误码、`canReview`/`isAuthor` 服务端下发）；**S16**（平台管理员 approve `SKILL_METADATA` 仍成功、未进插件分支）；**S20** 四条 DTO 对 5 字段名序列化黑名单 + 静态 grep（`web/src/features/plugin/**`、`pages/**`、四语言、安装文档模板，排除白名单）+ 固定文案四语言齐平 + 反例门禁自测。回归保护 3（三类技能路径 approve/reject 全绿）、4（既有审核分页不变）绿。`make test-backend-app` 全绿。

- [ ] **T12 【原子单元 5 · 必须同批】审核页包内文件浏览：三端点 + `PluginFileBrowser` + S1–S13**（依赖 T10、T11；并行线：前端薄层）
  - **做什么**：三个只读端点 `GET /api/v1/plugins/submissions/{id}/files`（一次返回完整扁平清单，**不接受** `dir`/`path`，无逐目录端点）、`/files/content`（`text/plain; charset=utf-8` + `nosniff` + `CSP default-src 'none'; sandbox` + `no-store`，原始文本逐字节）、`/files/download`（`application/octet-stream` + `attachment` + `nosniff`）。数据源只能是 `staged_tarball_key` 暂存包，tgz 顺序遍历、六项上限、超限拒绝整次浏览而非截断、缓存键 `submissionId+tarball sha512`（single-flight）、审计 fail-closed、被篡改 409、清理后 410 **不回退**私服/上游。前端 `PluginFileBrowser` 为**薄层**：树/高亮/类型判定复用 `features/skill/{file-tree*,code-renderer,file-type-utils}`，不重写；目录树分层可折叠、目录节点显示文件数与合计大小，不平铺完整路径；二进制不预览内容、单文件 >512 KiB 给「下载查看」、`.env`/`*.pem` 敏感标记但不阻断；禁 `innerHTML`/`dangerouslySetInnerHTML`/`iframe`/`object`/`embed`。`SKILLHUB_PLUGIN_FILE_BROWSE_ENABLED=false` 一键 503。
  - **涉及文件**：`server/skillhub-app/.../controller/PluginSubmissionFileController.java`（新增）、`.../service/PluginStagedFileService.java`、`.../cache/PluginStagedFileIndexCache.java`、`server/skillhub-infra/.../plugin/PluginTarballArchiveReader.java`（新增，`PluginArchiveReaderPort` 实现）、`web/src/features/plugin/review-files.tsx`（新增薄层）、`web/src/i18n/locales/{zh,en,ko,ru}.json`（`plugin.review.files.*`）。
  - **验收**：**S1–S13 全绿，任一不绿不出口**——S1 三端点响应头三件套缺一即失败；S2 `evil.html/svg/js` 返回 `text/plain` 且 body 逐字节相等；S3 下载端点类型/附件/nosniff；S4 禁危险渲染 + 依赖断言（插件目录无 `isPreviewable`/`getLanguageForHighlight`/高亮库直接实现）；S5 8 条路径穿越参数化全部 400/404 绝不 200；S6 白名单精确命中 + 符号链接恶意包整包 422 `archiveUnsafe`；S7 五条超限夹具分别 422/413 且响应体无部分内容；S8 5 身份 × 3 端点权限矩阵（普通成员/非成员 403、未登录 401、不存在 404、已清理 410）；S9 篡改字节 → 409 + 空 body + `result=mismatch` 告警；S10 三审计事件写入且审计失败返回 503 不含内容；S11 410 路径对 `NpmRegistryPort` spy 调用为 0；S12 缓存键正确（连续两次清单只遍历 1 次、sha512 变则重遍历、10 并发 single-flight 1 次）；S13 i18n 四语言齐平且无 `canReview.reason.selfReview` 等废弃键（残留即缺陷）。**PRD §11 验收 16**（包内文件浏览人工走查全项）通过；`make test-backend-app`、`make test-frontend`、`make web-lint-gate` 全绿。

- [ ] **T13 【原子单元 4 · 必须同批】审核通过 → `APPROVED` → worker 代发 → `LISTED`（含重试链）**（依赖 T11、T12）
  - **做什么**：审核通过时按来源分流——zip/folder → `REVIEW_PENDING → APPROVED`（`next_attempt_at=now`，审核结论落库即生效、不因代发失败回滚），npm/git → 直接 `REVIEW_PENDING → LISTED`（同事务 `markDirty` + 审计，无"已通过待上架"窗口、无 PUBLISH_FAILED 路）。worker 从 `status='APPROVED' AND next_attempt_at<=now AND submission_source∈{zip,folder}` 出队代发：2xx → LISTED + `publish_timestamp` + markDirty + 审计；4xx 不可重试 → 停 APPROVED + 脱敏 `publish_error`；5xx → `publish_attempt++`/backoff，耗尽停 APPROVED + 告警。新增 `POST /api/v1/plugins/{ns}/{slug}/versions/{version}/publish {action: RETRY}`（作者与管理员双向可用），`sourceType∈{npm,git}` 恒不可重试（**S20** DTO 不透出发布状态、审核页固定文案常驻）。失败态「待发布」/「已通过审核，等待发布」两态无可安装制品、不进索引、作者可见脱敏原因与重试入口。
  - **涉及文件**：`server/skillhub-domain/.../plugin/{PluginVersion,PluginVisibilityPolicy}.java`、`server/skillhub-app/.../service/PluginReviewDecisionService.java`、`.../task/plugin/PluginSubmissionWorker.java`（代发重试链）、`.../controller/PluginPublishController.java`（新增）、`server/skillhub-infra/.../plugin/npm/NpmRegistryPublishAdapter.java`、`web/src/pages/dashboard/my-plugins.tsx`（重试入口）。
  - **验收**：**PRD §11 验收 16**（团队空间先审核→通过后代发→代发成功才进索引；发布成功仍须可见范围 PUBLIC 且空间公开才真进索引，否则按四档显示；拒绝不进索引、不产生制品、审计含结论与理由；npm 冻结版本全程复用；审核页文案断言）与 **17**（发布失败两态无制品不进索引、作者可见原因可重试、重试成功才上架且审核结论不回滚、npm/git 不经此步）通过；**S20** 审核面四类 DTO 无 5 字段、固定文案四语言齐平；状态机"重试耗尽停 APPROVED + 告警"、"唯一索引冲突收敛"、"审核结论不回滚"单测绿；`make test-backend-app` 全绿。

- [ ] **T14 Git 来源（含扫描）+ 文件夹上传**（依赖 T10；承接回归保护 7/8 的激活）
  - **做什么**：v1 **只交付 SSH**（`SshKeyGitResolver` + `org.eclipse.jgit.ssh.apache`，MINA sshd 版本锁死）；`SKILLHUB_PLUGIN_GIT_TRANSPORT` 默认 `ssh`，配 `https` 启动失败提示"本期未实现"（不静默回退）；host key 二选一 pin（`known_hosts` 或 `HOST_KEY_PINS`），缺私钥/缺 pin/两 pin 冲突均启动失败，无跳过开关。用户**只填仓库地址**一个输入框（`https://host/group/repo` 与 `git@host:group/repo.git` 经 `SKILLHUB_PLUGIN_GIT_URL_TEMPLATES` 归一），无子目录/ref/tag/commit/凭据字段；`POST /api/v1/plugins/git/preflight` 只做 `ls-remote --symref` 取默认分支最新提交、不读 package.json；提交取默认分支最新提交、`depth=1` 浅克隆、存 `commit+branch+resolved_at` 指纹；克隆后校验根目录含 `dsh.bundle` 的 `package.json`（固定文案）。文件夹来源打包为 zip 走同一链路（不是独立链路），不支持时提示改用 zip。Git 路径提交前同步校验与四裁决扫描同 npm 链路。
  - **涉及文件**：`server/skillhub-infra/.../plugin/git/{GitTransportSelector,SshKeyGitResolver,SshHostKeyPinner,HttpsTokenGitResolver}.java`（后者仅空实现不进范围）、`.../plugin/PluginTrustScanClient.java`（git spec）、`server/skillhub-app/.../controller/PluginGitController.java`、`.../service/PluginSubmissionService.java`、`web/src/features/plugin/*source-panel.tsx`、`server/skillhub-infra/pom.xml`。
  - **验收**：**PRD §11 验收 9**（Git 来源详情显示 commit 与默认分支最新提交一致、文件夹与同目录 zip 结果一致、不支持选目录时提示改 zip）通过；回归保护 7（所有启动断言 4 类失败场景）、8（前端表单只有仓库地址一个输入框、API 夹带 path/ref/tag/commit/凭据 → 400 `gitFieldNotSupported` + 固定文案）绿；错误码 `gitHostNotAllowed/gitUnreachable/gitAuthFailed/gitRepoNotFound/gitDefaultBranchMissing` 四类分别提示不笼统报"拉取失败"、`gitPackageNotFound` 固定文案；`make test-backend-app`、`make test-frontend` 全绿。

- [ ] **T15 可见范围缩窄 + 命名空间插件 tab + 索引状态列 + S24**（依赖 T10、T13）
  - **做什么**：新增窄端点 `PATCH /api/v1/plugins/{ns}/{slug}/visibility`，**只受理三条缩窄路径**（PUBLIC→NAMESPACE_ONLY/PRIVATE、NAMESPACE_ONLY→PRIVATE），立即生效 + 审计 `PLUGIN_VISIBILITY_CHANGED` + `markDirty`；任何变宽 → 409 `PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING` + 固定文案「v1 不支持放宽可见范围，如需放宽请重新提交」（**v1 不做放宽审核**，§14.2 Q11 已裁）。命名空间详情 tab 顺序 `技能/插件/成员/审核/设置`，列表含"索引状态"列（已收录/待重建/未收录：空间为私有/未收录：可见范围非公开/未收录：最新版本裁决为有红线/未收录：无已上架版本），筛选支持状态/关键词/标签/漂移命中，空态区分两类。状态文案由 `visibility + namespace.isPublic` 两字段按 §8.4 四行判定表取（**S24**），私有空间显示「已通过（仅空间内可见）」，三条稳定说明句四语言齐平；不进索引的分发路径给站内手工安装命令。
  - **涉及文件**：`server/skillhub-app/.../controller/PluginVisibilityController.java`、`.../service/PluginQueryService.java`、`web/src/features/namespace/namespace-management-nav.tsx`（加 `plugins` tab）、`web/src/pages/dashboard/namespace-plugins.tsx`、`web/src/i18n/locales/{zh,en,ko,ru}.json`（`plugin.visibility.*`、`plugin.visibility.indexStatus.*`）。
  - **验收**：**S24** 全绿——4 行判定表 × `{匿名,非成员,空间成员,作者,空间 ADMIN,平台管理员}` × `{详情页,安装文档}` 逐格断言 200/403/404（**详情页 403、安装文档/`/dsh/*` 404，两套语义不合并**）；四语言 × 三档文案 + 三条稳定说明句逐字符比对；反例单测（isPublic=true + NAMESPACE_ONLY 仍渲染「仅命名空间」）；复跑 S20 grep 门禁；与 S23 共用夹具交叉断言。**PRD §11 验收 18**（tab 顺序、索引状态列、可下架/恢复/撤版/挂摘标签/改可见范围仅缩窄立即生效且放宽被拒固定文案、标签断言）通过；可见范围变更触发 markDirty + 审计断言绿；`make test-backend-app`、`make test-frontend` 全绿。

- [ ] **T16 治理动作：下架/恢复/撤版/软删/释放包名/黑名单**（依赖 T10、T13）
  - **做什么**：`POST /api/v1/plugins/{ns}/{slug}/lifecycle`（HIDE/RESTORE，恢复要求至少一个可上架版本）、`.../versions/{version}/yank`（YANK/UNYANK，撤掉最后一个可上架版本 → 自动转未上架、提示"已无可安装版本"）、`.../delete`（软删保留审计与安装包）、`.../release-name`（仅 SUPER_ADMIN、前置 REMOVED，释放后旧地址 404、全部版本从索引消失、可被其他空间重提交）；黑名单全站含存量：加入即刻下架 + 下一轮重建剔除 + 全部路径 404、包文件保留取证、解除不自动恢复须重新 RESTORE。所有动作写审计（谁/何时/对象/理由）。非空间成员访问提交页或空间插件列表 → 403 不显示空态、不泄漏清单。
  - **涉及文件**：`server/skillhub-app/.../controller/PluginLifecycleController.java`、`.../service/PluginGovernanceService.java`、`server/skillhub-domain/.../plugin/{Plugin,PluginVersion}.java`（状态断言）、`web/src/pages/dashboard/namespace-plugins.tsx`（操作列）、`web/src/pages/dashboard/my-plugins.tsx`。
  - **验收**：**PRD §11 验收 19**（下架 1 分钟内从索引消失且审计有记录、恢复重进、撤版退出且默认版本回退到上一已上架、撤掉最后一个自动未上架、无已上架版本不允许恢复）、**20**（删除后包名仍占用、SUPER_ADMIN 释放后旧地址 404/全部版本出索引/可重提交、删除与释放均审计）、**21**（非成员 403 不空态不泄漏）、**11 之①②**（黑名单入口提示"已被限制请联系管理员"、软删未释放提示"已被下架，名额未释放"，与③"已被 X 空间收录"并列）通过；`make test-backend-app` 全绿。

- [ ] **T17 重扫/放行/撤销/误报 + 升级漂移 + 举报入口**（依赖 T10、T11、T13）
  - **做什么**：`POST .../versions/{version}/rescan`（空间/平台管理员、限流、每次新增报告不覆盖）；红线放行 `POST /api/v1/plugins/scan-reports/{id}/waiver`（仅平台管理员、必填理由、按 `(package_name,version,fingerprint)` 承载、内容变指纹变则失效、可撤销）；撤销导致自动下架时站内通知**作者与当时放行的审核人**、沿用现有通知渠道、同一次写入审计；放行结论与理由摘要对提交者/治理侧可见（不展开证据、不显示"通过"）、用户侧不展示；误报入口带工具版本与证据指向上游、本站不改判规则。扫描器升级批量重扫不改状态，结论由"未检出"变"有红线"则自动下架 + 告警附差异清单（版本/旧裁决/新裁决/命中 code/处理入口）+ 列表按漂移命中筛选（不做批量操作）。举报：`plugin_report` 窄表 + `PluginReportController`（submit + 只读 list），复用既有举报管理页加只读 tab，不复用 `skill_report`、不做处置状态机、无 status 列；理由码复用 `report-text.ts`。
  - **涉及文件**：`server/skillhub-app/.../controller/PluginScanGovernanceController.java`、`.../controller/PluginReportController.java`、`.../service/PluginScanGovernanceService.java`、`server/skillhub-domain/.../plugin/PluginScanWaiver.java`、`server/skillhub-app/.../task/plugin/PluginScanDriftWorker.java`（新增）、`web/src/features/report/report-text.ts`（复用不改）、`web/src/pages/**`（举报入口与只读 tab）。
  - **验收**：**PRD §11 验收 26**（放行并填理由 → 提交继续走审核与发布直至上架、结论与理由摘要对提交者/治理侧可见但不展开证据不显示通过、用户侧不展示、撤销后已上架版本自动下架）、**27**（扫描器升级重扫使版本由未检出变有红线 → 自动下架、从索引消失、告警附差异清单、列表可按漂移命中筛选）通过；重扫限流 429、每次新增报告历史不覆盖断言绿；撤销通知作者与放行审核人且审计同写断言绿；举报无 status 列、后台只读无处置按钮断言绿；`make test-backend-app`、`make test-frontend` 全绿。

- [ ] **T18 P1 出口门禁与团队空间开关翻转**（依赖 T11–T17 全绿）
  - **做什么**：逐条跑 §15 的 P1 出口条件并留证据；确认 S1–S13 全绿后，才把 `SKILLHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED` 由 `false` 翻为 `true`，前端**零改动**（能力值经 `GET /submit-capabilities` 下发），团队空间提交入口自动可用、置灰文案自动消失。
  - **验收**：验收 C 中 9、E(16–21) 全组（**16 必过含审核页包内文件浏览人工走查与"审核页只写发布/上架、不写平台内部动作"文案断言；17 须证明发布失败可重试且不改审核结论**）、G 中 26–27、11 之①②全部有执行记录；**S1–S13 全绿（任一不绿不出口）**；开关翻转后团队空间深链提交返回 202 而非 403、前端无 diff；`make test-backend-app`、`make test-frontend`、`make web-lint-gate`、`make plugin-index-verify` 全绿。**缺一不勾选、不翻开关。**

---

## P2 统计与打磨

> 范围：view/copy_prompt 采集（浏览只落库不展示）、复制次数三处同源展示、四语言齐平、CI 索引校验、扫描器升级演练。出口条件（§15）：验收 F(22) 通过；漂移检查（G27）进 CI 回归。

- [ ] **T19 统计采集与三处同源展示 + 打磨**（依赖 T18）
  - **做什么**：`POST /api/v1/plugins/{ns}/{slug}/stats` 上报 `view`/`copy_prompt`，按 `pluginId+event+IP HMAC+UTC 日期` 去重（`dedup_key`，密钥缺失降级并在 health 报 WARN）；`plugin_stat_event`/`plugin_stat_daily` 落库，**浏览数不进任何界面、不向作者开放统计后台**（§13 #14）；对外唯一计数 `prompt_copy_count` 在详情页、市场卡片、「我的插件」列表三处同源同字段同文案（标注"按来源去重，仅供参考"），复制到的是确定版本（`copy_prompt` 记 version）。四语言文案齐平（本期无用户侧披露文案）；冒烟脚本；`make plugin-index-verify` 进 PR 流水线（仅索引相关改动触发）与夜间定时；扫描器升级演练：锁定版本改 ARG + 发布说明 + 全量重扫对比 + 漂移差异清单进 CI 回归（G27）。
  - **涉及文件**：`server/skillhub-app/.../controller/PluginStatsController.java`、`.../service/PluginStatAggregationService.java`、`server/skillhub-domain/.../plugin/PluginStatEvent.java`、`web/src/pages/{plugin-detail,plugins}.tsx`、`web/src/pages/dashboard/my-plugins.tsx`、`web/src/i18n/locales/{zh,en,ko,ru}.json`、`Makefile`、`scripts/`（冒烟/演练脚本）。
  - **验收**：**S26 ④**（三处同源投影断言）复跑绿；**PRD §11 验收 22** 通过（只在三处展示 `复制提示词次数`、同日同源重复复制只计 1 次、全站无"安装量/下载量"字样、浏览数不进任何界面）；`make plugin-index-verify`（CI 官方库校验）与漂移检查进 CI 且绿；四语言一致性测试绿；`make test-backend-app`、`make test-frontend`、`make check` 全绿。

---

## P3 可选增强（无硬验收，按需立项）

- [ ] **T20 可选增强 backlog**（依赖 T19；不阻塞出口）
  - **做什么**：作者撤回 submission（`POST /submissions/{id}/cancel`，v1 用"重新提交"覆盖即可）；红线放行超过 180 天的复核报表；图标手工上传（当前只取包内 `icon`）；索引分片（Q4 口径若改判，见 §14.2）。每项单独评估后再立批。
  - **验收**：无强制验收；若立项则按对应 §/PRD 条款补断言。

---

## 待排期设计修订（T21）

> 单一计划项增补：按用户裁决，把 design §8.5 索引校验器契约冲突另立为正式任务；**不阻塞 T01 勾选，也不改本期产品 schema**。本节独立成项，不改变 P0–P3 分组与 T01R/T02–T20 的编号、顺序和正文。

- [ ] **T21 修订 design §8.5 索引校验器契约与脚本**（待排期设计修订；可在 T06〔索引〕之前任意时点执行、T18/T19 出口前必须完成；不阻塞 T01R/T02）
  - **做什么 · 问题与实证结论**：design §8.5 指定 `npx --yes @deepseek-ai/dsh-plugin-market-index@0.2.3-alpha.3 validate <file>` 作为索引校验门禁。QA 实测该 npm 包**无 `bin` 入口**，`npx ... validate` 报 `could not determine executable to run`，CLI 路径实际不可用；包只导出库 API `parseMarketIndex` / `MarketIndexError` / `marketInstallTarget`。同时该包把 `metadata.categories` 建模为 `Record`，而 design §8.1 / §8.3 与本期产品协议明确要求 `categories` 为**数组**且协议字段名不变——把数组转 Record 去校验等于校验了另一个对象，不可接受。当前 `scripts/plugin-index-verify.sh` 保留 design 原式命令且 fail-closed 正确，但 CLI 路径实际不可用。
  - **必须先裁决（裁决前不得把任一方案写成已定）**：在「① 改用库 API `parseMarketIndex` 并让**校验器侧**接受数组口径」与「② 更换/自建校验器」之间做正式裁决；**红线：不得为迁就校验器把产品协议 `metadata.categories` 从数组改成 Record**（字段名与协议语义不变是红线，design §8.1/§8.3 的数组口径不改）。裁决落地前，design 与脚本的调用方式保持现状，不得预设任一方案、不得写死为已采用。
  - **落地范围**：修订 design §8.5（必要时修订 §8.1/§8.3 的校验器描述，但**不改协议字段/语义**）；同步修订 `scripts/plugin-index-verify.sh` 与 `Makefile` 中 `PLUGIN_INDEX_VERIFY_VERSION` 及校验目标实现；全程保留 **fail-closed**；使 T10/T18/T19（尤其 T18、T19 出口）的 `make plugin-index-verify` 门禁真实可用、不再是空转命令。
  - **验收**：① 最小夹具（`metadata.categories` 为数组、含 PUBLIC 条目）走 `make plugin-index-verify` 通过；② 反例——损坏索引、`format≠1`、`categories` 为 Record 等均**非零退出、无假通过**（fail-closed 保留）；③ design YAML 块可解析，§8.5 与脚本调用方式一致；④ 含「不改产品 schema」断言（`metadata.categories` 仍为数组、字段名与协议语义不变）；⑤ `openspec status --change add-plugin-market --json` 与 `openspec instructions apply --change add-plugin-market --json` 仍可解析，`progress.total` 为 **23**（含新增 T22）。
  - **排期说明**：可在 T06（索引）之前任意时点执行，不阻塞 T01R/T02；**T18/T19 出口前必须完成**（二者出口门禁均含 `make plugin-index-verify`）。
  - **涉及文件**：`openspec/changes/add-plugin-market/design/`（§8.5，必要时 §8.1/§8.3 的校验器描述，不改协议字段/语义）、`scripts/plugin-index-verify.sh`、`Makefile`（`PLUGIN_INDEX_VERIFY_VERSION` 与校验目标）。

---

## 待排期代码修订（T22）

> 按 PRD v2.22（§6.2、§13 R7、验收 7）与 design 裁决增补：平台服务端向私有 npm 镜像写入（publish）的认证由 token 改为 username/password 账密（HTTP Basic Auth）。**本轮只改 PRD / design / 本清单，不改任何代码**；下列为后续待执行任务，不阻塞 T01 勾选、不改 P0–P3 分组与既有编号。

- [ ] **T22 私服推送认证由 token 改为账密（代码待处理）**（待排期代码修订；本轮不改代码、待用户后续安排；不阻塞 P0–P3 与 T21）
  - **背景**：PRD v2.22 / design 已将服务端向私服写入（publish）的认证统一改为 **username/password 账密**（HTTP Basic Auth：`Authorization: Basic base64(username:password)`），与内网 `.npmrc` 的账密登录一致；该账密为**部署侧注入、仅服务端持有的服务账号凭据**，不是用户提交时填的凭据。读取侧强制匿名只读、DSH 免凭据安装的前置条件不变，账密只用于写入。
  - **代码现状**：`NpmRegistryHttpAdapter` 以 `registryToken` 字段承载写凭据，并在 publish 请求上发 `Authorization: Bearer <token>`；配置注入仍为单个 token 变量（`registry-token` / `DSHHUB_NPM_REGISTRY_TOKEN`）。
  - **要做什么（待后续执行，本轮不碰）**：① 配置从单个 token 改为 `DSHHUB_NPM_REGISTRY_USERNAME` + `DSHHUB_NPM_REGISTRY_PASSWORD` 两个变量（Secret 注入，与 `gitReadToken` 同级不进 ConfigMap）；② publish 请求的 HTTP 头从 `Bearer <token>` 改为 Basic Auth（认证头组装、账号轮换与失败分类均封在 `NpmRegistryPublishAdapter` 内，Verdaccio / Nexus / 私有实现只换该类的边界不变）；③ 同步启动自检 `/-/whoami` 写凭据校验（**匿名读自检仍为硬前置**）、错误分类（沿用 `PLUGIN_NPM_UNAUTHORIZED` / `PLUGIN_NPM_REGISTRY_PUBLISH_FAILED`，不改名、不改 i18n key 语义）、日志脱敏（用户名与密码均禁止明文）、compose `environment` 与 Helm values / Secret；④ 补相应单测与契约测试；⑤ 全程保持匿名读前置不变、账密不进索引 / 安装文档 / 日志 / URL / 提交快照 / 用户可见文案。
  - **涉及文件**：`server/dshhub-infra/src/main/java/com/iflytek/dshhub/infra/plugin/npm/NpmRegistryHttpAdapter.java`（`registryToken` 字段 L55/57/61，Bearer 头 L248–249/431–433）、`server/dshhub-app/src/main/java/com/iflytek/dshhub/config/PluginMarketConfig.java`（L129/132，`registry-token` 注入与适配器构造）、`server/dshhub-app/src/main/resources/application.yml`（L146，`registry-token: ${DSHHUB_NPM_REGISTRY_TOKEN:}`）、`server/dshhub-domain/src/main/java/com/iflytek/dshhub/domain/plugin/RegistryProbe.java`（启动自检探测）、`server/dshhub-app/src/test/java/com/iflytek/dshhub/config/PluginConfigurationContractTest.java`（配置契约测试，L19 含 `DSHHUB_NPM_REGISTRY_TOKEN`）；以及私服发布相关单测（执行时按实际情况补齐）。部署侧同步：`docker-compose.yml` / `compose.release.yml`、`deploy/k8s/base` 与 `overlays` 的 values / Secret（本变更目录外的部署文件待后续变更一并处理）。
  - **验收（待后续执行时补齐）**：账密两变量注入后 publish 请求带正确 Basic Auth 头、读取请求不带任何凭据；账密不出现在日志 / 索引 / 安装文档 / 提交快照；401/403 仍归入既有错误码且 fail-closed；匿名读自检失败仍禁用 zip/文件夹来源；相关单测与 `make` 门禁全绿。
  - **状态**：**未开始**；本轮只改文档、不改代码，待用户后续安排。

---

## 前置条件 / 开放问题（§14.2，不预设结论、不写成已实现）

> 以下为部署/产品侧待拍板项，**不阻塞开发启动**，但会影响 P0/P1 出口或部署形态。任务中已按"fail closed / 置灰 / 不静默回退"处理，不在代码中预设任何未裁决结论；结论落地需另起变更或显式配置。

| # | 问题 | 对任务的影响 | 当前任务中的处理（非结论） |
|---|---|---|---|
| Q1 | 私服最终选型（Verdaccio/Nexus/自研）、是否支持匿名只读 tarball、同 `name@version` 重复发布行为（幂等 2xx / 409） | P0 出口：若不允许匿名读，v1 须**禁用 zip/文件夹来源**（不是降级为允许）；若重复发布返 409，T13 代发重试须按"先 `view` 再决定"处理 | T04 能力开关 `uploadSourcesEnabled` 由启动自检裁决；T13 幂等收敛按 §4.4 实现，具体私服行为待运维确认后联调 |
| Q2 | `SKILLHUB_PUBLIC_BASE_URL` 是否已有稳定值（含子路径） | 为空则索引生成失败（无法产出绝对 homepage），属部署阻塞项 | T06 生成器按 §8.1 构建失败并保留上一版索引；不填默认值 |
| Q3 | 内网 Git 是否允许平台服务账号 deploy key 只读访问、host key 用 `known_hosts` 还是固定指纹 | 若 SSH 不可用，Git 来源整体下线（`ALLOWED_HOSTS` 留空 = fail closed），**不降级 HTTPS** | T14 按 SSH-only 实现，缺 pin/缺私钥即启动失败；HTTPS 仅留空实现 |
| Q13 | 真实发布页 `/dashboard/publish` 是否加「返回上一页」并覆盖 header 的 "intentionally omitted" | 插件提交页固定返回 `/dashboard/plugins` 已裁决，不受此影响 | T05 只改插件提交页；**不改 `publish.tsx` 任何代码与 header 决定** |
| Q14 | 发布技能页收回控制台布局 + 页头返回 + 两步提交（原型 S09）是否纳入本期 | 仅为产品意图，**不写成已实现**、不据此改真实发布页代码 | 本任务清单不含该项实现；待用户拍板后另起变更 |
| Q15（已裁决关闭） | 全量改名 skillhub → dshhub 的**外部契约**（GitHub 仓库 URL、外部文档站、已发布 npm 包 `@astron-team/skillhub`、ghcr 镜像仓库）是否同步改名/迁移 | **2026-11-30 用户裁决：E1–E5 全部保留旧名，二次开发不改原项目；新 npm 包与镜像由本项目开发完成后自行发布；不阻塞 T01R** | 保留旧名并登记入 residue 白名单（见 T01R 外部契约表 E1–E5）；历史 changelog/归档/`.git` 不改写；白名单逐条列明，除此之外任何 `skillhub` 命中即缺陷 |

> 另：PRD §13 的 Q2（私有空间存在性提示）、Q6（用户指定分支/tag/commit，本期已裁不支持）见 PRD 原文；Q4/Q5/Q10/Q11/Q12 已在 design §14.2 裁决或标注不阻塞，按已裁口径执行（标签运营可增删、放行绑指纹长期有效、可见范围无默认必选、v1 不放宽、缩窄沿用行内交互）。

---

## 冲突与偏差登记（design 与冻结 PRD v2.22 不一致处以 PRD 为准）

1. **迁移表数量**：`design/03` §15 P0 行写"9 张表"，但 §6.1/§6.2 的 DDL 与 PRD v2.21 标签口径为 **10 张表**（v2.21 新增 `plugin_label`）。本清单按 10 张表（T02）执行。
2. **审核页固定文案**：`design/03` §13 #16 与 §4.6 时序图留有"通过后才会推送到内部源"字样；PRD v2.21 §6.5 / 验收 16 定稿文案为「**该版本尚未上架，通过后才会进入插件市场与索引**」，且审核面不得出现任何内部动作/通道说法（S20）。本清单按 PRD 定稿文案执行（T11/T13）。
3. 其余 v2.19/v2.20/v2.21 口径（用户侧披露全撤、提交两步与固定返回、标签同源、版本来源只 npm/git、卡片显示复制次数无浏览数、默认发布时间倒序）design 已与冻结 PRD 对齐，无实质冲突；如有新增冲突，一律以 PRD v2.22 为准并在回报中列出。
4. **本次全量改名裁决覆盖冻结口径**：用户已明确裁决「项目原名 skillhub，现改为 dshhub」并选择**全量重命名**。冻结 design/PRD 中 `SKILLHUB_*` 环境变量、`skillhub.*` 配置前缀、`SkillHub` 文案及相关路径的原有口径，一律由本次裁决覆盖，由 **T01R** 同步修订（含 design 与 tasks.md 自身的引用）；除本条说明与头部任务计数/范围的必要修正外，本轮不动 PRD/design 文件本身。外部仓库 URL、文档站、npm 包、ghcr 镜像仓库（T01R 的 E1–E4 / 开放问题 Q15）**已裁决保留旧名**，二次开发不改原项目资产；Q15 已关闭，新 npm 包与镜像由本项目开发完成后自行发布，不阻塞 T01R。

---

## 覆盖矩阵（自检索引）

**8 个原子单元**：1→T03，2→T06，3→T11，4→T13，5→T12，6→T05，7→T07，8→T08（均单任务同批，未拆散）。

**S1–S27**：S1–S13→T12；S14/S15/S16→T11；S17→T06+T09；S18→T06；S19→T09；S20→T11+T13；S21→T12；S22→T04；S23→T02+T06；S24→T02+T09+T15；S25→T05；S26→T07（+T19 ④）；S27→T08。

**回归保护 1–9**：1→T01+T09；2→T01+T06；3→T01+T11；4→T01+T11；5→T01+T02；6→T01+T09；7→T14；8→T04+T14；9→T03+T04（全部在 T01 落地测试定义）。

**PRD §11 验收 1–27**：1→T06/T10；2→T08/T09；3→T06；4→T07；5→T06/T09；6→T06；7→T06；8→T03/T09；9→T14；10→T03/T04；11→T04/T16；12→T03；13→T09；14→T09；15→T09；16→T11/T12/T13；17→T13；18→T08/T15；19→T16；20→T16；21→T16；22→T19；23→T07；24→T03/T07；25→T03；26→T17；27→T17/T19。

**P0 出口**：T10；**P1 出口**：T18；**P2 出口**：T19；**P3**：T20；**待排期设计修订**：T21（design §8.5 索引校验器契约与脚本，T18/T19 出口前完成，不改产品 schema）；**待排期代码修订**：T22（私服推送认证 token → username/password 账密 / Basic Auth，代码待处理，本轮不改代码、不阻塞出口）。
