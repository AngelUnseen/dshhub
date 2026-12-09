# Design: 移除插件提交能力开关

## 决策

1. **服务端只守真实写权限**：`PluginPublishAccessGuard.requireWritableNamespace()` 保留
   「可信身份非空 → 成员 → 冻结/归档 400」三步，删除 `PluginSubmitCapabilityRules.evaluate()`
   与配置注入。判定口径与技能侧 `SkillPublishService` 的 `assertNamespaceWritable` 一致。
2. **团队空间走现有审核链**：不再前置拒绝；提交后版本落 `DRAFT`，由扫描与治理侧人工审核
   决定上架。不新增状态、不新增错误码。
3. **前端入口只认登录态**：`useAuth().isAuthenticated` 控制市场页顶部与空态入口；
   `PluginSubmitButton` 退化为普通 `Link`，保留 `namespace` search 参数供空间 tab 深链预填。
4. **空间列表同源**：提交页右栏与页面状态改用 `useMyNamespaces()`，与技能发布页
   `pages/dashboard/publish.tsx` 一致；深链 `namespace` 不在成员列表时显示 `plugin.pages.spaceUnavailable`。
5. **契约一次性清干净**：DTO、字段、错误码、配置、i18n、路由安全策略与生成类型同步删除，
   避免留下「已无调用方但仍是公开契约」的死字段。

## 取舍与风险

- **破坏性 API 变更**：删除两条公开端点与空间响应字段。仓库内唯一前端调用点已失效，
  外部集成方若依赖能力表需改为按登录态与提交结果处理。
- **全局止血能力消失**：技能侧没有全局发布开关；按「一致」要求一并移除。若运维需要止血，
  应在两处资产上统一设计，而不是只在插件侧保留一套。
- **团队空间体验变化**：入口不再置灰，用户可能提交后被审核拒绝。这是与技能侧一致的代价，
  错误提示由现有 `plugin.error.*` 与审核流程承担。
- **非 ACTIVE 状态放宽**：能力规则原本拒绝所有非 `ACTIVE` 空间；对齐技能侧后只拒绝
  `FROZEN` / `ARCHIVED`，其余状态交给发布流程判定。

## 验证

- `make build-backend-app`、`make test-backend-app`
- `make typecheck-web`、`make lint-web`、`make test-web`、`make web-lint-gate`
- `scripts/check-openapi-generated.sh`（会启动 Compose 依赖与本地后端，退出时 `docker compose down`）
- 源码 grep：能力接口/开关/字段/错误码在源码与测试中归零（历史 OpenSpec 文档保留）
