# 插件包构建门禁

适用插件包的预览/受理门禁、产物落库与文件浏览。时序与判定表见[插件构建门禁与发布](../../../docs/28-plugin-build-and-publish.md)，
部署见[§12](../../../docs/09-deployment.md)。

## 硬性边界

- **后端进程内不得执行作者代码**：平台不做 `install` / `build` / `pack`，也不提供代构建端点。
  上传的字节必须已经是构建产物；源码树只有一条去处——400 `PLUGIN_PACKAGE_BUILD_REQUIRED`。
- 任何「需要执行包内容」的需求都意味着推翻这条边界，必须先走 OpenSpec 决策，
  不要在服务里引入 `ProcessBuilder`，也不要把「构建」翻译成「临时起个进程再说」。
- 门禁判据只有一份：`PluginBuildArtifactRule`（`package.json` 同层 lockfile、声明入口缺失）。
  预览与发布共用它，不要在 controller / service 里另写一条更宽松或更严格的检查。
- 门禁先于完整内容校验执行：源码包会同时触发若干「包被改坏了」的规则，而可执行的下一步是「先在本地构建」。
- 拒绝原因放 `details.reason`（英文串：缺哪个入口、谁声明的、包里有哪个 lockfile），
  文案走 `messages*.properties`；不在 Java 里拼中文，也不把文件系统路径带上界面。

## 存储口径

- 逐文件行（`plugin_file`）+ 每文件对象 + 整包对象存的是**同一份字节**：审核、扫描、分发看到的是同一个东西
- 不存在「源码树 vs 产物」两套字节，也没有 `tarball_key != null` 这类可恢复点
- 文件浏览的身份是内容指纹；`sha512` 只作整包完整性与代发复核

## 验证锚点

- 门禁判据：`PluginBuildArtifactRuleTest`
- 门禁接线（预览 / 发布）：`PluginPackagePreviewServiceTest`、`PluginPublishAppServiceTest`
- 落盘与哈希：`PluginVersionArtifactWriterTest`
- 受理回执状态：`PluginVersionAcceptServiceTest`
