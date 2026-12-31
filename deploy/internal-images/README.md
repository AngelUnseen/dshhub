# DSHHub 内网镜像构建参数记录

本目录只包含内网构建用的 Dockerfile 变体，原始 `server/Dockerfile` 与 `web/Dockerfile` 未改动，CI 发布链路不受影响。

## 0. 压缩包内容与前置条件

| 文件 | 用途 |
|---|---|
| `Dockerfile.server` | server 镜像内网构建变体，运行层不再执行 apt |
| `Dockerfile.web` | web 镜像内网构建变体，Corepack/pnpm 走内网 npm 私服 |
| `Dockerfile.jre21-run` | 唯一需要派生的镜像：server 运行层基础镜像 |
| `README.md` | 本参数说明 |

这些 Dockerfile 的 `COPY` 路径以 **`server/` 或 `web/` 为构建上下文**。因此内网除了本目录，还需要具备仓库中的 `server/` 与 `web/` 源码目录；本压缩包本身不含源码。

前提：内网已有 Maven 私服、npm 私服、Harbor；目标架构与构建机一致；只使用 `docker build` 默认构建器（BuildKit），不要设置 `DOCKER_BUILDKIT=0`。

关于构建语法的两点说明：
- 本目录的 Dockerfile **不含** `FROM --platform=$BUILDPLATFORM`。该写法只服务于多架构交叉构建（构建机与目标架构不同时，让构建阶段跑在原生架构上）；架构一致时它是空操作，已移除以保持简洁。镜像按构建机当前架构产出。
- 但 `RUN --mount=type=secret` **必须保留**：`settings.xml` 与 `.npmrc` 凭据靠它注入且不进镜像层。这是 BuildKit 语法，默认 `docker build` 支持；一旦设置 `DOCKER_BUILDKIT=0` 就会构建失败。

## 1. 镜像清单与是否派生

| 阶段 | 上游镜像 | Harbor 目标 | 是否派生 |
|---|---|---|---|
| server 构建层 | `maven:3.9.13-eclipse-termurin-21-alpine` | `HARBOR_HOST/dshhub/maven:3.9.13-eclipse-termurin-21-alpine` | 否，只镜像 |
| server 运行层 | `eclipse-temurin:21-jre-noble` | `HARBOR_HOST/dshhub/jre21-run:21` | **是**，用 `Dockerfile.jre21-run` 派生 |
| web 构建层 | `node:22-alpine` | `HARBOR_HOST/dshhub/node:22-alpine` | 否，只镜像 |
| web 运行层 | `nginx:1.30.7-trixie` | `HARBOR_HOST/dshhub/nginx:1.30.7-trixie` | 否，只镜像 |

`eclipse-temurin:21-jdk-alpine` 不再需要。`jre21-run` 派生镜像固化了 `wget` 与 `uid=100/gid=101` 的 `app` 用户，用于保留存量存储卷权限。

## 2. 需要修改的参数（内网地址）

下表中的 `HARBOR_HOST`、`NEXUS_HOST`、`NPM_HOST` 都只是占位符，**必须替换为实际内网主机名**。

| 文件 | 参数 | Dockerfile 默认值 | 内网实际值 | 是否必须修改 | 说明 |
|---|---|---|---|---|---|
| `Dockerfile.server` | `BUILD_JDK_IMAGE` | `HARBOR_HOST/dshhub/maven:3.9.13-eclipse-termurin-21-alpine` | 实际 Harbor 中的 Maven-JDK21 镜像 | **必须改** | 构建层镜像；已含 Maven 3.9.13 与 JDK21 |
| `Dockerfile.server` | `RUNTIME_JRE_IMAGE` | `HARBOR_HOST/dshhub/jre21-run:21` | 实际 Harbor 中的派生镜像 | **必须改** | 运行层；不要改回公网 JRE 镜像 |
| `Dockerfile.server` | `MVN_CMD` | `mvn` | 保持 `mvn` | 否 | 构建层用镜像自带 mvn，不下载 wrapper |
| `Dockerfile.web` | `NODE_BUILD_IMAGE` | `HARBOR_HOST/dshhub/node:22-alpine` | 实际 Harbor 中的 Node 镜像 | **必须改** | web 构建层；无 apk/apt |
| `Dockerfile.web` | `NGINX_RUNTIME_IMAGE` | `HARBOR_HOST/dshhub/nginx:1.30.7-trixie` | 实际 Harbor 中的 Nginx 镜像 | **必须改** | 不要用 Alpine 变体替换，健康检查依赖 curl |
| `Dockerfile.web` | `COREPACK_NPM_REGISTRY` | `http://NPM_HOST/repository/npm-group` | 实际 npm 私服 group 地址 | **必须改** | Corepack 下载 pnpm@10.33.0 用；pnpm 拉包由 `.npmrc` 决定 |
| `Dockerfile.web` | `VITE_BASE_PATH` | `/__DSHHUB_WEB_BASE_PATH__/` | 子路径部署时改为 `/dshhub/` 等 | 按需 | 根路径部署保留默认；固定子路径时构建参数与入口脚本默认值必须一致 |
| `Dockerfile.jre21-run` | `FROM` | `eclipse-temurin:21-jre-noble` | 内网重建时改为 Harbor 中的 jre-noble | 按需 | 若派生镜像已在 Harbor，无需重建 |

注意 `Dockerfile.server` 与 `Dockerfile.web` 中的 `HARBOR_HOST/dshhub/...` 是占位字符串，直接构建会解析失败；请在构建前统一替换。

## 3. 需要准备的 secret（不入库）

| secret id | 来源文件 | 挂载位置 | 内容要求 |
|---|---|---|---|
| `maven_settings` | `/etc/dshhub/settings.xml` | `/root/.m2/settings.xml` | mirror 必须 `<mirrorOf>*</mirrorOf>` 指向 `http://NEXUS_HOST/repository/maven-public`，含私服凭据；否则插件仓库可能回公网 |
| `npmrc` | `/etc/dshhub/.npmrc` | `/root/.npmrc` | `registry=http://NPM_HOST/repository/npm-group`，含 token；pnpm 拉包与 Corepack 认证均可用 |
| `corepack_token` | 环境变量 `COREPACK_NPM_TOKEN` | 环境变量 | 仅当 `.npmrc` 不含 Corepack 所需凭据时追加，一般可省略 |

## 4. 构建与推送命令（仓库根目录执行）

```bash
# 1) 派生运行层基础镜像（需在可访问 apt 源的机器上完成，然后推到 Harbor）
docker build -f deploy/internal-images/Dockerfile.jre21-run \
  -t HARBOR_HOST/dshhub/jre21-run:21 deploy/internal-images
docker push HARBOR_HOST/dshhub/jre21-run:21

# 2) server 镜像
docker build -f deploy/internal-images/Dockerfile.server \
  --secret id=maven_settings,src=/etc/dshhub/settings.xml \
  --build-arg BUILD_JDK_IMAGE=HARBOR_HOST/dshhub/maven:3.9.13-eclipse-termurin-21-alpine \
  --build-arg RUNTIME_JRE_IMAGE=HARBOR_HOST/dshhub/jre21-run:21 \
  -t HARBOR_HOST/dshhub/server:vX.Y.Z server
docker push HARBOR_HOST/dshhub/server:vX.Y.Z

# 3) web 镜像
docker build -f deploy/internal-images/Dockerfile.web \
  --secret id=npmrc,src=/etc/dshhub/.npmrc \
  --build-arg COREPACK_NPM_REGISTRY=http://NPM_HOST/repository/npm-group \
  --build-arg NODE_BUILD_IMAGE=HARBOR_HOST/dshhub/node:22-alpine \
  --build-arg NGINX_RUNTIME_IMAGE=HARBOR_HOST/dshhub/nginx:1.30.7-trixie \
  --build-arg VITE_BASE_PATH=/dshhub/ \
  -t HARBOR_HOST/dshhub/web:vX.Y.Z web
docker push HARBOR_HOST/dshhub/web:vX.Y.Z
```

`MVN_CMD` 默认为 `mvn`，无需在命令中传。`VITE_BASE_PATH` 只在固定子路径部署时传；根路径部署删除该行。

## 5. 验证清单

1. `docker run --rm HARBOR_HOST/dshhub/maven:3.9.13-eclipse-termurin-21-alpine mvn -v` 确认 Maven/JDK21 可用。
2. server 构建日志中的依赖下载地址全部为内网 Nexus；不再出现 Maven wrapper 下载。
3. `docker history` 确认 `settings.xml`、`.npmrc` 没有进入镜像层。
4. server 镜像内 `id app` 为 `uid=100/gid=101`；容器启动后 `/actuator/health` 健康。
5. web 容器 `/nginx-health`、`/runtime-config.js` 正常；base path 与构建参数一致。
6. 镜像按 `vX.Y.Z` 或 `sha-<短提交>` 打标，并记录来源提交。

## 6. 已知边界

- 默认构建器只产当前架构镜像；riscv64 等多架构继续由 CI 发布。
- web 层没有 apt/apk，Dockerfile 未做系统包安装。
- 容器运行时若启用公网 OAuth（GitHub/GitLab/飞书/钉钉）或使用公网 SMTP/OSS，仍属于业务配置外网依赖；需在 `.env.release` 中改为内网地址或关闭，和镜像构建无关。
