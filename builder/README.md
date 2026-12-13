# dshhub-builder

服务端构建插件包的独立服务。**整条产品链路里唯一执行作者代码的地方**：它跑
`install`（含依赖的 `postinstall`）和包内 `scripts.build`，然后把包管理器 `pack`
出来的 tarball 交回后端。

后端只通过 HTTP 调它，从不自己起子进程——见
`openspec/changes/server-side-plugin-build/design.md` §1。

## 契约

```
GET /health
  200 {"status":"ok","running":0}
  503 {"status":"busy","running":1}

POST /build
  Content-Type: application/gzip
  X-Dshhub-Version-Id: 12
  X-Dshhub-Package-Name: @scope/name     (仅用于日志，可选)
  X-Dshhub-Package-Version: 1.0.0        (仅用于日志，可选)
  body: 规范化后的源码 tarball（带 package/ 前缀）

  200 application/gzip
    X-Dshhub-Package-Manager: bun | npm
    X-Dshhub-Build-Duration-Ms: 84213
    X-Dshhub-Package-Name / X-Dshhub-Package-Version

  4xx/5xx application/json
    {"code":"build_failed","message":"build script exited with code 2","log":"<尾部 4KB>"}
```

请求体是裸 gzip 而不是 multipart：两端都在自己手里，省掉一个 multipart 解析器，
请求可以直接流到磁盘，不会为了解析把整包读进内存。

## 错误码

| code | HTTP | 语义 | 后端是否重试 |
|---|---|---|---|
| `busy` | 503 | 构建位已占满 | 是 |
| `registry_unreachable` | 502 | 依赖源不可达 | 是 |
| `build_timeout` | 504 | 超出时间预算 | 是 |
| `internal` | 500 | 构建器自身异常 | 是 |
| `input_too_large` | 413 | 源码包超上限 | 否 |
| `too_many_entries` | 413 | 条目清单超过可完整读取的上限（见下） | 否 |
| `unsafe_archive` | 422 | 归档含越界路径 | 否 |
| `unsupported_package_manager` | 400 | pnpm / yarn 工程 | 否 |
| `install_failed` | 422 | 依赖安装非零退出 | 否 |
| `build_script_missing` | 400 | 与受理判定不一致（防御） | 否 |
| `build_failed` | 422 | 构建脚本非零退出 | 否 |
| `pack_failed` | 422 | 打包失败 | 否 |
| `output_too_large` | 413 | 产物超发布包上限 | 否 |

## 容器内步骤

```
1. 收包 → /work/build-XXXX/source.tgz（超过上限即中断）
2. tar -tzf 先列条目：拒绝对路径与 .. 段；再解包到 src/，解完删除所有符号链接
   （清单必须**整份**读到；读不全就拒绝，不能拿截断后的尾部去判）
3. 检测包管理器：bun.lock|bun.lockb → bun；package-lock.json → npm；pnpm/yarn → 400
4. 安装：bun install --frozen-lockfile / npm ci（无 lockfile 时非 frozen）
5. 构建：package.json 有 scripts.build → bun run build / npm run build
6. 打包：bun pm pack --destination out / npm pack --pack-destination out
7. 回传 out/*.tgz 的字节；请求结束删除整个 /work/build-XXXX
```

第 6 步用包管理器自带的 `pack`，不自己实现 `files` / `.npmignore` 过滤——那套规则
决定产物内容，写错一次就是「被扫字节 ≠ 被发字节」。

第 2 步的清单与构建日志**不能共用同一个缓冲**。日志只留尾部 8 KiB（作者读失败原因够用），
但清单是**数据**：真实仓库动辄几百个文件，清单十几 KiB，被截断后会从半个条目名开始，
于是「单层包装目录」的判定落空（`--strip-components=0`），解出来的 `package/` 少剥一层，
安装步骤在错误的目录里找 `package.json`，报一个跟真实原因毫无关系的 `install_failed`。
因此清单走独立的 `captureLimit`，一旦发生截断就 `too_many_entries` 直接拒绝——
截断的清单还会让越界路径检查只看得到尾部，宁可拒绝也不要用没检查过的清单去解包。

构建脚本用 `os.tmpdir()` 暂存是常态（bundler、tsc、esbuild 都这样），而根文件系统是
只读的。`TMPDIR` / `TMP` / `TEMP` 因此指向**本请求目录下的 `tmp/`**（不是共享 `/tmp`）：
既让 `mkdtemp(os.tmpdir())` 能成功，又不让两个构建的临时文件互相可见。

## 运行约束

由 `docker-compose.yml` 的 `builder` 服务落实，不在进程内：

- 独立 network，不接入 postgres / redis / minio；出口只到 npm registry；
- `read_only: true` + `tmpfs /work`（构建产物与 `node_modules` 都在内存盘上）；
- 非 root（uid 1000）、`cap_drop: ALL`、`no-new-privileges`、`pids_limit`、`mem_limit`、`cpus`；
- 容器内硬超时 240s（`DSHHUB_BUILDER_BUILD_TIMEOUT_SECONDS`），后端读超时 260s 留余量；
- 一次只跑一个构建（`MAX_CONCURRENT=1`），并发度靠副本数而不是线程数。

## 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `DSHHUB_BUILDER_WORK_DIR` | `/work` | 临时目录父目录；每请求一个 `build-*` |
| `DSHHUB_BUILDER_BUILD_TIMEOUT_SECONDS` | `240` | 安装 + 构建 + 打包的总预算 |
| `DSHHUB_BUILDER_MAX_INPUT_BYTES` | `524288000` | 源码包上限（500 MiB） |
| `DSHHUB_BUILDER_MAX_OUTPUT_BYTES` | `209715200` | 产物上限（200 MiB，与发布包上限一致） |
| `DSHHUB_BUILDER_MAX_CONCURRENT` | `1` | 并发构建数 |
| `DSHHUB_BUILDER_MAX_LISTING_BYTES` | `4194304` | 条目清单上限（4 MiB ≈ 6 万个路径）；超出即 `too_many_entries` |
| `DSHHUB_BUILDER_REGISTRY` | 空 | 非空时同时设 `npm_config_registry` 与 `BUN_CONFIG_REGISTRY`（内网私服） |
