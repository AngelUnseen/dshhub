# Proposal: 移除插件提交能力开关，对齐技能侧

## Why

插件市场 P0 分期引入了「提交能力开关」：服务端 `GET /api/v1|web/plugins/publish-capabilities`
下发 `available` / `reasonCode`，前端三处入口与提交页空间选择器据此置灰；团队空间默认
`DSHHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED=false`，直连提交返回 403 `PLUGIN_AUTH_REVIEW_NOT_READY`。

技能侧没有等价机制：技能市场发布按钮只由登录态决定，团队空间提交被接受并进入 `PENDING_REVIEW`。
两套资产的行为不一致，且前端实际调用的是已经不存在的旧路径 `/plugins/submit-capabilities`，
导致按钮长期处于置灰/加载态。用户确认按技能侧口径统一。

## What Changes

- 删除 `GET /api/v1/plugins/publish-capabilities` 与 `GET /api/web/plugins/publish-capabilities`；
  删除 `PluginSubmitCapabilitiesResponse`、`PluginSubmitCapabilityRules`、`PluginSubmitCapabilityConfig`
  及 `dshhub.plugin.publish.enabled` / `dshhub.plugin.publish.team-space-enabled` 配置。
- 空间响应 `NamespaceResponse` / `MyNamespaceResponse` 删除只读字段 `pluginSubmitEnabled`；
  错误码白名单删除 `PLUGIN_AUTH_PUBLISH_DISABLED` / `PLUGIN_AUTH_REVIEW_NOT_READY`。
- `PluginPublishAccessGuard` 不再做能力判定：只校验可信身份是空间成员、空间未冻结/归档，
  与技能侧 `SkillPublishService.assertNamespaceWritable` 同口径。团队空间提交落 `DRAFT`，
  由扫描与人工审核决定能否上架。
- 前端 `PluginSubmitButton` 改为普通链接，不再查询能力表；插件市场页顶部与空态入口只按登录态显示；
  提交页空间列表改用 `useMyNamespaces()`，与技能发布页同源。
- 删除前端能力映射、四语言 `plugin.submit.capability.disabled.*` 文案与相关测试。

## Breaking Changes

- 公开 API：两条能力查询端点下线；空间响应少一个只读字段；两个错误码不再下发。
- 配置：两个环境变量可保留在部署环境中但不再生效，无需改代码即可忽略。
- 行为：团队空间从「403 拒绝」变为「接受提交并进入审核流程」。

## Acceptance

- 未登录用户看不到插件市场页提交入口；登录后可见。
- 登录用户从市场页、我的插件页、空间插件 tab 均可进入提交页，按钮不再有 disabled 态。
- 提交页空间下拉展示当前用户的成员空间；深链指向非成员空间仍显示空间不可用。
- 多人团队空间提交被接受（202 `DRAFT`），不返回能力类 403；冻结/归档空间仍返回 400；
  非成员仍返回 403。
- 前端生成类型与后端 OpenAPI 一致，源码与测试中不再出现能力接口/开关引用。
