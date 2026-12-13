# 服务端构建边界

适用插件源码包的受理、构建、产物落库与重试。时序与判定表见[插件构建与发布](../../../docs/28-plugin-build-and-publish.md)，
部署与配置见[部署文档 §12](../../../docs/09-deployment.md)。本页只写工程约束。

## 硬性边界

- **后端进程内不得执行作者代码**：安装依赖、跑 `build`、跑 `pack` 只能发生在 builder 容器里。
  受理与代发之所以可以在进程内完成，是因为它们只解析字节与转发字节，不加载包内代码。
- 新增「需要读懂或运行包内容」的能力时，先判断它属于哪一侧：只读字节 → 可在进程内；
  需要执行 → 追加到 builder 的能力与协议里，不在后端引入 `ProcessBuilder`。
- builder 的输入输出只有字节：请求体是源码整包 gzip，响应体是产物整包 gzip。
  不传对象存储凭据、不传数据库连接、不传签名密钥；builder 不与后端共享网络。
- 构建类失败必须在**独立容器**里产生原因，不带容器绝对路径上屏：走 `PackageReasonRedactor`
  的脱敏（去路径、单条 200 字、整句 400 字），原因写进版本 `build_error`。

## 状态与事务

- 受理分三段事务：Tx1 建版本 + 写源码 + 建构建任务；Tx2 写产物；Tx3 尾段（审核或直发 + 置 `SCANNING`）。
  可恢复点是 `version.tarball_key != null`——有产物才允许进入 Tx3。
- 「要不要审核 / 是否直发」的判定放在构建成功之后。不要在 Tx1 里提前建审核任务：
  构建失败的版本会占着审核队列。
- 构建任务用**表 + 租约**（`plugin_build_task`，`for update skip locked`），不引入第二套队列基础设施。
  租约必须长于一次构建，否则会产出两份产物；`PluginBuildProperties` 启动时校验 `lease > timeout`。
- 构建失败不回退作者产物。回退会把「源码包缺入口」这类问题藏起来，回到卡住的老路上。

## 判定与上限

- 构建判定只有两个输入：`PackageOrigin` 与 lockfile。新增来源要显式声明它是不是产物，
  不要让「有没有 lockfile」替来源表态。
- 源码受理与产物复核是**两套上限**：解包先按宽上限（源码树天然更大），判定为 `NO_BUILD` 后
  再按产物上限复核。只留一套的结果必然是「误拒大仓库」或「放宽产物上限」。
- 上限值经响应下发，前端不硬编码；两套上限都来自配置，取较大者而不是让一套覆盖另一套。

## 哈希

- 源码用内容指纹（`path:sha256` 排序派生），产物用 `sha512`。两者不互相替代：
  构建每次重写整包字节，`sha512` 恒变，不能当「这是同一个包吗」的答案。
- 文件浏览的身份是内容指纹，`sha512` 只作兼容兜底。

## 验证锚点

- 判定（无开关，只看包内容）：`PluginBuildDecisionTest`
- builder 协议与隔离：`builder/tests/harness.mjs`
- 受理分支与任务创建：`PluginVersionAcceptServiceTest`
- 状态流转、重入跳过 Tx2、重试：`PluginVersionStateServiceTest`、`PluginBuildWorkerTest`
- 回归：`NO_BUILD` 路径的 `sha512`、文件数、时序逐字节不变，且不产生 `plugin_build_task`
