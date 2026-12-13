# 插件构建与发布

插件版本的入库到上架穿过四个执行者，职责边界是这套设计的核心：

| 执行者 | 在哪里跑 | 能接触什么 | 做什么 |
|---|---|---|---|
| 受理 | 后端进程内 | 已解包的字节 | 校验、判定要不要构建、写源码与三个事务段 |
| 构建 | 独立 builder 容器 | 作者代码（唯一一处） | 安装依赖、执行 `build`、`pack` 成整包 |
| 扫描 | 独立 scanner 容器 | 只读字节 | 安全扫描，不执行包内代码 |
| 代发 | 后端进程内 | 只发字节 | `PUT` 到 npm 私服，不执行包内代码 |

**构建是唯一执行作者代码的环节**，因此它必须在没有数据库、没有 Redis、没有对象存储凭据、
没有后端签名密钥的容器里跑。代发之所以可以在进程内完成，是因为它只把字节推给上游，不加载包内代码。

## 时序

```
POST /plugins/{ns}/publish
   │
   ├─ ① 受理（进程内，Tx1）
   │     解包 → 校验清单与入口 → 判定 BUILD / NO_BUILD / UNBUILDABLE
   │     BUILD：版本落 BUILDING，写 plugin_file（源码）+ 源码整包，建 plugin_build_task
   │     NO_BUILD：按产物上限复核，直接进入改造前的原有分支
   │
   ├─ ② 构建（builder 容器，异步）
   │     worker 认领任务（表 + 租约）→ 源码整包发给 builder
   │     builder：解包 → 删符号链接 → 安装依赖 → build → pack → 回传整包
   │
   ├─ ③ Tx2 写产物（可恢复点：version.tarball_key != null）
   │     recordArtifact：产物整包 + 文件数 + 总量 + 构建取证
   │
   ├─ ④ Tx3 尾段：判定分支（PRIVATE / 需审核 / 直发）
   │     建审核任务或直发；置 SCANNING
   │
   └─ ⑤ 扫描 → 直发（PUBLISHING）→ PUBLISHED / 失败终态
```

分支判定（要不要审核、是否直发）**后移到构建成功之后**：构建失败的版本不该占审核队列，
审核员看到的也必须是「能分发的东西」。

## 判定：什么时候构建

判定只看两条：`PackageOrigin` 与 lockfile。

| 来源 | 包内有 lockfile | 声明的入口都在包内 | 结论 |
|---|---|---|---|
| `REGISTRY` / `RERELEASE` | — | — | `NO_BUILD`（来源本身就是产物） |
| `UPLOAD` / `GIT` | 有 | 有无皆可 | `BUILD` |
| `UPLOAD` / `GIT` | 无 | 是 | `NO_BUILD`（作者交的就是产物） |
| `UPLOAD` / `GIT` | 无 | 否，但有 `scripts.build` | `BUILD` |
| `UPLOAD` / `GIT` | 无 | 否，且没有 `scripts.build` | `UNBUILDABLE`（400，说清缺哪个入口） |

lockfile 是「源码树」的信号：`npm pack` 与 `bun pm pack` 都把 lockfile 排除在产物之外，
而源码树必然带着它。所以「有 lockfile 就构建」等价于「源码树总是构建」——它同时覆盖了
仓库里提交的陈旧 `dist/`，又不会把已构建的产物包拖进构建。

`UNBUILDABLE` 在受理与预检阶段直接 400，错误码 `PLUGIN_PACKAGE_BUILD_REQUIRED`，
文案由服务端拼出具体原因（缺哪个入口、是谁声明的、「package.json 没有 build 脚本」）。
这条失败形态**没有开关**：判定只看包内容，`dshhub.plugin.build.enabled` 已删除。
曾经存在关闭开关就把所有 `BUILD` 降级为 `UNBUILDABLE` 的分支，结果是同一个源码包在
「开关没开」的实例上必然被拒，作者拿到的却是一句与服务端构建无关的提示。

builder 不可用（未启动 / 超时 / 构建失败）**不是**这一档：包照常受理，版本落 `BUILD_FAILED`，
可重试。把部署问题伪装成「你的包不合规」是这条闸门刻意避开的事。

pnpm / yarn 工程会被识别出来并判为 `BUILD`，由 builder 明确拒绝并给出
「detected a pnpm project; upload the built package instead」——比「缺主入口文件」准确得多。

## 存储口径

- `plugin_file` 存**作者提交的源码**：审核员看到的是作者写的东西，不是构建产物
- 产物**只存整包 tarball**（`version.tarball_key`），不展开成逐文件行
- 产物整包保留到代发成功为止；代发时需要重读并复核 `sha512`
- 从未发布版本的产物的保留期由 `dshhub.plugin.build.artifact-ttl` 控制

## 两套哈希

| 用途 | 算法 | 说明 |
|---|---|---|
| 文件浏览的身份 | 源码内容指纹 | `path:sha256` 排序派生，形如 `sha256:...` |
| 产物完整性 | `sha512` | 构建每次重写整包字节，`sha512` 必然变化 |

构建每次都会重写整包字节，所以产物 `sha512` 不是稳定的「这是同一个包吗」的答案。
文件浏览头部因此改用内容指纹（与技能侧同一口径），`sha512` 保留作兼容兜底。

## 状态机增量

在原有版本状态之上新增两态：`BUILDING`（构建中）、`BUILD_FAILED`（构建失败，终态但可重试）。

- `BUILDING` 计入「在途」，与 `SCANNING` / `PENDING_REVIEW` / `PUBLISHING` 同组
- `BUILD_FAILED` 可被新版本替换，但不计入可重试上架集合
- **构建失败不回退作者产物**：改造前的行为是「源码包缺入口也能一路受理」，那正是卡住的根因；
  回退等于把问题藏起来
- 自动重试耗尽后落 `BUILD_FAILED`；作者可在版本详情生命周期卡里点「重试构建」
  （`POST /plugins/{ns}/{slug}/versions/{version}/build/retry`，仅构建失败可重试，构建中幂等 200）

两个重试端点别混：`.../build/retry` 重跑构建（源码包专用，本功能新增），
`.../retry` 重发已有产物（代发失败专用，归生命周期侧，不带请求体）。前端分别对应
生命周期卡里的「重新构建」与「重试发布」两个按钮。

## 配置与部署

配置项见[部署文档 §12](./09-deployment.md) 与 `application.yml` 的 `dshhub.plugin.build` 段。
关键约束：`timeout` 必须大于 builder 内部硬超时、小于 `lease`，启动时校验。
配置里只有「怎么构建」（地址、超时、重试、租约、上限），**没有「要不要构建」的开关**：
源码树一律构建。代价是 builder 必须与后端一起上线——它掉线时表现为版本 `BUILD_FAILED`
（可重试），而不是把作者的包拒在提交页。

## builder 契约里的两条硬约束

这两条不是实现细节，是**任何真实仓库都会踩到**的边界，写在 `builder/README.md` 与
`builder/tests/harness.mjs` 里：

- **条目清单必须整份读到，读不全就拒绝（`too_many_entries`）**。清单与构建日志不能共用同一个
  尾部缓冲：日志留 8 KiB 够作者看失败原因，而清单是数据——真实仓库几百个文件就是十几 KiB。
  被截断的清单会从半个条目名开始，「单层包装目录」判定落空（`--strip-components=0`），
  解包少剥一层，安装步骤在错误目录里找不到 `package.json`，最后报一个与真实原因无关的
  `install_failed`；同时越界路径检查也只看得到尾部。
- **`TMPDIR` 指向本请求目录下的 `tmp/`**。根文件系统只读，而 bundler / tsc / esbuild 用
  `os.tmpdir()` 暂存是常态；指向共享 `/tmp` 会让两个构建的临时文件互相可见，所以按请求隔离。

## 验证锚点

- 判定：`PluginBuildDecisionTest`
- builder 本体：`builder/tests/harness.mjs`（`builder/tests/run.sh` 拉起容器跑）——
  含「几百个文件的仓库」与「清单读不全即拒绝」「经 `os.tmpdir()` 暂存」三条回归
- 受理/状态流转：`PluginVersionAcceptServiceTest`、`PluginVersionStateServiceTest`
- worker：`PluginBuildWorkerTest`
- 前端：`publish.test.tsx`（发布页构建提示）、`plugin-detail.test.tsx`（生命周期卡两态与重试）
- 端到端（本机 compose）：见 `.dev/e2e/run.sh`，`happy` / `nobuild` / `realpkg` /
  `pnpm` / `fail` / `slow` / `down` / `retry` 八个场景
