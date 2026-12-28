# 插件构建门禁与发布

平台**不构建**插件包：作者在本地跑完 `build` 与 `pack`，上传的字节就是最终分发的字节。
因此整条链路里没有任何环节执行作者代码——构建发生在作者机器上，扫描只读字节，代发只转发字节。

| 执行者 | 在哪里跑 | 能接触什么 | 做什么 |
|---|---|---|---|
| 受理 | 后端进程内 | 已解包的字节 | 构建门禁、内容校验、写逐文件行与整包 |
| 扫描 | 独立 scanner 容器 | 只读字节 | 安全扫描，不执行包内代码 |
| 代发 | 后端进程内 | 只发字节 | `PUT` 到 npm 私服，不执行包内代码 |

> 2026-12-14 之前存在独立的 builder 容器执行 `install` / `build` / `pack`，后端用 `plugin_build_task`
> 表 + 租约调度。该链路已整体下线，见文末「历史」。

## 时序

```
POST /plugins/{ns}/publish
   │
   ├─ ① 预览（进程内）
   │    解包 → 构建门禁 → 内容校验 → 回包名/版本/大小与 warnings
   │
   ├─ ② 受理（进程内，单事务）
   │    整包 + 逐文件对象落盘（同一份字节）→ 登记 plugin_file 行
   │    冻结元数据快照 → 触发扫描；直发分支同事务推进到 PUBLISHING / PUBLISHED
   │
   ├─ ③ 扫描（scanner 容器）
   │    只读字节；失败落 SCAN_FAILED，可重试
   │
   ├─ ④ 审核（可选，PRIVATE 空间跳过，平台代发需审核）
   │
   └─ ⑤ 代发（PUBLISHING）→ PUBLISHED / PUBLISH_FAILED
```

受理回执里的 `status` 是**读库拿到的真实状态**（`SCANNING` / `PUBLISHING` / `PUBLISHED`），
不是常量；前端按它对轮询与文案。

## 构建门禁：什么时候拒

判据只有两条，各自对应一种「这不是产物」：

| 判据 | 说明 | 结论 |
|---|---|---|
| 包内还有 lockfile | `npm pack` / `bun pm pack` 都不把 lockfile 打进产物，所以它只出现在源码树里 | 400 `PLUGIN_PACKAGE_BUILD_REQUIRED` |
| 声明的入口不在包内 | `exports` / `main` / `dsh.main` 指向的文件要等构建才产出 | 400 `PLUGIN_PACKAGE_BUILD_REQUIRED` |

- lockfile 只看 `package.json` 所在的那一层：`test/fixtures/` 里随包带的 lockfile 不代表这是一棵源码树。
- 门禁**先于内容校验**执行：源码包同时会撞上「入口缺失」等若干条规则，而那些说法指向「包被改坏了」，
  真正可执行的下一步却是「先在本地构建」。
- 判据只有一份实现：`PluginBuildArtifactRule`，预览与发布共用同一句文案与同一个错误码。
- 拒绝原因放在 `details.reason`（英文串，拼出缺哪个入口、是谁声明的、包里有哪个 lockfile），
  文案走 `messages*.properties` 本地化，不在 Java 里拼中文。

这条门禁**没有开关**，也不存在「构建服务不可用」这一档：没有构建服务。作者拿到的下一步永远是
「本地 `build` + `pack` 后重新上传」。

## 存储口径

- `plugin_file` 存**上传的字节**：审核员看到的、扫描的、分发的是同一份东西，不存在「源码树 vs 产物」两套字节
- 整包只存 tarball（`plugin-packages/{pluginId}/{versionId}/package.tgz`），不额外展开成第二套行；成员文件按 `plugins/{pluginId}/{versionId}/{path}` 落盘，与技能侧对齐（v1 存量键按 DB 行记录读取与删除，不迁移）
- 上架时把整包复制进 `dsh/icons` 等分发位置；代发时重读并复核 `sha512`
- 撤回 / 驳回 / 删除走既有生命周期与存储补偿逻辑

## 两套哈希

| 用途 | 算法 | 说明 |
|---|---|---|
| 文件浏览的身份 | 内容指纹 | `path:sha256` 排序派生，形如 `sha256:...` |
| 整包完整性 / 代发复核 | `sha512` | 兼容兜底，不作为「这是同一个包吗」的答案 |

## 历史

服务端构建（builder 容器 + `PluginBuildWorker` + `plugin_build_task` + `.../build/retry` 端点）在
`5114695e` 被移除，方向改为「作者本地构建 + 必须构建门禁」。
`openspec/changes/server-side-plugin-build/` 保留为当时的设计记录，不再作为实施依据；
builder 容器实现见提交 `19abf9c0`。

**构建对象的清理**（`V10006` + `V10007`）：`V10006` 把版本状态收窄回 10 个，
把 `BUILDING` / `BUILD_FAILED` 的滞留行归一化到 `DRAFT`；`V10007` 删掉 `plugin_version.build_error`
列与 `plugin_build_task` 表（含 `ix_plugin_build_task_dispatch`）。响应里的 `buildAttempt` /
`buildError` 两个字段同步从 `PluginLifecycleVersionResponse` 与投影中移除，不再有「恒为 null 的兼容位」。
生成类型 `web/src/api/generated/schema.d.ts` 已随契约重新生成：`.../build/retry` 的两个路径条目
与 `retryBuild` 操作一并消失。

## 验证锚点

- 门禁判据：`PluginBuildArtifactRuleTest`
- 门禁接线（预览 / 发布）：`PluginPackagePreviewServiceTest`、`PluginPublishAppServiceTest`
- 落盘与哈希：`PluginVersionArtifactWriterTest`
- 受理回执状态：`PluginVersionAcceptServiceTest`
- 前端：`plugin-submit-result.test.tsx`（受理回执文案）、`plugin-submit-field-contract.test.ts`
