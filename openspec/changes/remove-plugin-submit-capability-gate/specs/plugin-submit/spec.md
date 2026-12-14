# Spec Delta: plugin-submit

## ADDED / CHANGED Requirements

### 入口展示

- 插件市场页 `/plugins` 的「我的插件」与「提交插件」入口，必须只在 `useAuth().isAuthenticated`
  为 true 时渲染；未登录时顶部与空态均不得出现提交入口。
- `PluginSubmitButton` 必须渲染为指向 `/dashboard/plugins/publish` 的链接，不得读取能力表，
  不得出现 `disabled` 态或能力说明文案；传入 `namespace` 时必须保留为 search 预填参数。

### 空间选择

- 提交页与右栏「发布设置」的空间列表必须来自 `useMyNamespaces()`，与技能发布页同源。
- 深链 `?namespace=<slug>` 指向当前用户非成员空间时，必须显示 `plugin.pages.spaceUnavailable`
  且不渲染提交表单。
- 空间加载失败时显示 `plugin.submit.namespace.loadFailed`；不再对空间做能力置灰。

### 服务端准入

- `preview` 与 `publish` 必须共用 `PluginPublishAccessGuard`，判定仅含：可信身份非空、
  目标是空间成员、空间非 `FROZEN`/`ARCHIVED`。
- 多人团队空间提交必须被接受并返回 202，`status` 为版本行受理结束时的真实状态
  （非直发由扫描接手为 `SCANNING`），不得回受理动作的代号 `DRAFT`，不得因分期开关返回 403。
- 冻结/归档空间必须返回 400（`error.namespace.frozen` / `error.namespace.archived`）；
  非成员必须返回 403 `plugin.error.noPermission`。

### 契约清理

- `GET /api/v1/plugins/publish-capabilities` 与 `GET /api/web/plugins/publish-capabilities` 必须不存在。
- `NamespaceResponse` / `MyNamespaceResponse` 不得包含 `pluginSubmitEnabled` 字段；
  `PLUGIN_AUTH_PUBLISH_DISABLED` / `PLUGIN_AUTH_REVIEW_NOT_READY` 不得出现在错误码白名单。
- 生成类型必须由运行中的后端 OpenAPI 生成，不得手改。

## Scenarios

### 未登录访问插件市场

- GIVEN 未登录用户打开 `/plugins`
- WHEN 页面渲染完成
- THEN 顶部与空态均无提交插件入口，市场列表匿名可读

### 团队空间提交

- GIVEN 用户是多人团队空间成员
- WHEN 通过提交页提交一个合法插件包
- THEN 服务端返回 202、`status` 为版本行受理结束时的真实状态（扫描已接手即 `SCANNING`），
  后续由扫描与人工审核决定上架，不返回能力类 403

### 特权直发

- GIVEN 提交者具备直发资格（`SUPER_ADMIN`）
- WHEN 通过提交页提交一个合法插件包
- THEN 服务端返回 202、`status` 为 `PUBLISHING`（需平台代发，ZIP/GIT）或 `PUBLISHED`（免代发，NPM），
  不得回 `DRAFT`——否则直发成功也会显示「本次版本为草稿」

### 非成员空间深链

- GIVEN 用户打开 `/dashboard/plugins/publish?namespace=<非成员空间>`
- WHEN 成员空间列表加载完成
- THEN 显示 `plugin.pages.spaceUnavailable`，提交按钮不存在，且不发出提交请求
