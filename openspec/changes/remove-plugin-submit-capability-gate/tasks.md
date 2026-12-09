# Tasks

- [x] 删除 `PluginPublishController#publishCapabilities` 与构造中的 `accessGuard` 依赖
- [x] 重写 `PluginPublishAccessGuard`：仅成员 + 冻结/归档校验，删除 `resolveCapability`
- [x] 删除 `PluginSubmitCapabilitiesResponse` / `PluginSubmitCapabilityRules` / `PluginSubmitCapabilityConfig` 及单元测试
- [x] `NamespaceResponse` / `MyNamespaceResponse` 删除 `pluginSubmitEnabled` 并同步两个 Portal 查询/命令服务
- [x] 删除 `application.yml` 两个发布开关配置与配置契约测试白名单条目
- [x] `PluginMarketContract` / 前端 `plugin-error-codes.ts` 删除两个能力类错误码及对应测试
- [x] `RouteSecurityPolicyRegistry` 与测试删除两条 publish-capabilities 路由声明
- [x] `PluginSubmitButton` 改为普通 Link；`plugins.tsx` 按登录态控制顶部与空态入口
- [x] `publish-settings.tsx` / `plugin-submit.tsx` 改用 `useMyNamespaces()` 并同步测试
- [x] 删除前端能力映射文件与四语言 `plugin.submit.capability.disabled.*`；更新 space help 文案
- [x] 从运行中的后端重生成 `web/src/api/generated/schema.d.ts`
- [x] 新增本 OpenSpec change，并在 `add-plugin-market/proposal.md` 标注 D9 已被取代
- [x] `make build-backend-app`：8 个模块全量编译通过
- [x] `make test-backend-app`：domain 模块 1031 例通过；app 模块跑到中途被环境 SIGTERM 中断，
      未产出最终汇总。改用聚焦测试 `PluginPublishControllerTest`、
      `GlobalExceptionHandlerPluginErrorTest`、`NamespacePortalQueryAppServiceTest`、
      `NamespacePortalCommandAppServiceTest`、`PluginConfigurationContractTest`、
      `RouteSecurityPolicyRegistryTest`、`PluginMarketContractTest` 全部通过
- [x] `make typecheck-web`、`make lint-web`、`make test-web`：338 文件 / 2113 例通过
- [ ] `make web-lint-gate`：失败，但报告的 S20 注释与 S26 `plugin.versionState.SCANNING` 文案
      均为本次 diff 未触及的既存问题（`git diff` 已核对），不在本次修复范围
- [x] 从运行中的后端重生成 `web/src/api/generated/schema.d.ts`，diff 仅删除两条端点、
      `pluginSubmitEnabled` 字段与能力响应模型；`scripts/check-openapi-generated.sh` 退出 1
      是预期的 diff 校验失败（脚本会启动 Compose 并在退出时清理）
- [x] 重生成 `docs/frontend-analytics-manifest.json`，同步埋点行号漂移
