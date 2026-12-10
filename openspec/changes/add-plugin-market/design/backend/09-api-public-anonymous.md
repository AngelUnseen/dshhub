# §7.1　匿名公开接口（索引、安装文档、市场页）

> 所属：后端　｜　覆盖章节：§7.1
> 章节号全局唯一、不随文件移动；跨文件引用写 `§N.M`，不要写文件名。索引见 [`../README.md`](../README.md)。

## 7. 接口契约

### 7.1 公开（匿名）

市场搜索响应包含 `items`、`total`、`page` 和 `size`。
市场摘要返回插件生命周期状态 `status` 和当前最新已上架版本 `publishedVersion`。
版本摘要包含 `id`、`version`、`status`、`publishTimestamp`；版本号只从 `publishedVersion.version` 读，
不再下发扁平的兼容字段 `latestVersion`（市场卡片与「我的插件」同口径，页面只有一处版本来源）。
没有已上架版本时 `publishedVersion` 为 `null`。

```yaml
openapi: 3.1.0
info: { title: DSHHub Plugin Market - Public, version: 1.0.0 }
paths:
  /api/v1/plugins:
    get:
      security: []
      description: '"仅看收藏"为前端本地过滤，不新增后端参数（PRD §4.2 v2.20 ④）；sortBy 取 copyCount 时按 plugin.prompt_copy_count 倒序（三处同源计数，PRD §10）'
      parameters:
        - { name: q, in: query, schema: { type: string, maxLength: 200 } }
        - { name: label, in: query, schema: { type: string, pattern: '^[a-z0-9][a-z0-9-]{0,63}$' }, description: '标签 slug，单选；取值域是 GET /api/v1/labels 的可见标签（与技能市场同一套词表，PRD §8.3 v2.21）' }
        - { name: sortBy, in: query, schema: { type: string, enum: [newest, name, copyCount], default: newest } }
        - { name: page, in: query, schema: { type: integer, minimum: 0, default: 0 } }
        - { name: size, in: query, schema: { type: integer, minimum: 1, maximum: 48, default: 24 } }
      responses:
        '200': { $ref: '#/components/responses/PluginSearchResponse' }
        '429': { $ref: '#/components/responses/RateLimited' }

  /api/v1/plugins/{namespace}/{slug}:
    get:
      security: []
      parameters: [{ $ref: '#/components/parameters/Namespace' }, { $ref: '#/components/parameters/Slug' }]
      responses:
        '200': { $ref: '#/components/responses/PluginDetail' }
        '403': { description: 插件属于私有空间且请求者非成员——**不泄漏存在性，一律拒绝访问**（`PRD §8.4`；不返回空列表、不渲染空态） }
        '404': { description: 不存在 / 未上架 / 该版本尚不可安装（`SCAN_PASSED` 待审、`APPROVED` 已通过待代发、`PUBLISHING` 代发中）。与 403 是**两套语义，不合并**：私有空间是"你看不了"，未上架是"没有这个东西" }

  /api/v1/plugins/{namespace}/{slug}/versions:
    get:
      security: []
      parameters: [{ $ref: '#/components/parameters/Namespace' }, { $ref: '#/components/parameters/Slug' }]
      responses:
        '200': { $ref: '#/components/responses/PluginVersionList' }

  # 与技能侧 `GET /api/v1/skills/{ns}/{slug}/versions/{version}/file?path=` **逐段同形**
  # （`docs/06-api-design.md` 同一张表），前端 `usePluginReadme` 也照技能侧 `useSkillReadme` 调用。
  # 插件版本只保留 README 快照（提交 / 物化时入库），因此 `path` 只认包根 README 候选名；
  # 其余路径按「文件不存在」回 404，不假装能读任意文件。
  /api/v1/plugins/{namespace}/{slug}/versions/{version}/file:
    get:
      security: []
      parameters:
        - { $ref: '#/components/parameters/Namespace' }
        - { $ref: '#/components/parameters/Slug' }
        - { name: version, in: path, required: true, schema: { type: string } }
        - { name: path, in: query, required: true, schema: { type: string }, description: 包根 README 候选名（`README.md` 等） }
      responses:
        '200': { description: 'README 正文（`text/plain; charset=utf-8`，`Cache-Control: no-store`）' }
        '204': { description: 该版本包内没有 README——正常结果，前端按「无 README」空态渲染 }
        '400': { description: 版本未上架且调用方无管理权限（与技能侧 `assertPreviewAccessible` 同口径） }
        '404': { description: 插件不存在 / 版本不存在 / `path` 不是包根 README 名 }

  /api/v1/plugins/{namespace}/{slug}/versions/{version}/security-scan:
    get:
      security: []
      description: >-
        **v2.20 ② 起本端点不再返回任何用户侧披露字段**（产品目标 4 删除、用户侧本期不展示能力/红线/裁决/摘要/免责）：
        详情页、市场卡片、安装文档均不渲染扫描结论，此端点不下发裁决、能力/红线 code、`文件:行号` 证据片段、扫描器版本/时间与任何摘要文案。
        扫描结论只作上架闸门 + 治理侧审核依据；完整报告与证据只在治理侧（需登录 `GET /api/v1/plugins/scan-reports/{id}` + 包内文件浏览，§7.2/§7.6）。
        判定规则与四裁决本身不变，只改"证据展示在哪一侧"、用户侧本期不展示。
      parameters:
        - { $ref: '#/components/parameters/Namespace' }
        - { $ref: '#/components/parameters/Slug' }
        - { name: version, in: path, required: true, schema: { type: string } }
      responses:
        '200': { $ref: '#/components/responses/PluginScanSummary' }
        '404': { description: 无成功报告（含扫描失败尚未重试的场景） }

  # 市场页「索引源」段不设后端端点：地址由前端按「当前源站 + 部署 base path + /dsh/index.json」
  # 拼出（`web/src/features/plugin/plugin-index-url.ts`），随后请求一次该地址做可用性探测
  # （HEAD + content-type 含 json），探通才展示可复制地址，否则只显示错误文案与重试。
  # 依据：`/dsh/**` 本来就靠同源反代到达后端（Web 容器 nginx `location ^~ /dsh/`、vite dev
  # 的 `/dsh` 代理、ingress 把 `/` 交给 web 容器），所以地址的域名只能是用户此刻访问的域名；
  # 由后端下发只会引入第二套域名口径（public.base-url），内网 IP 访问时反而不可用。
  # 不覆盖"前端纯静态托管、后端在另一个域"的拓扑——那种部署没有反代，探测会失败并报错。

  /dsh/index.json:
    get:
      security: []
      description: format 1 索引；匿名、无重定向；ETag/304
      responses:
        '200':
          headers:
            Cache-Control: { schema: { type: string }, example: 'public, max-age=60' }
            ETag: { schema: { type: string }, example: '"dsh-gen-42"' }
          content:
            application/json:
              schema: { $ref: '#/components/schemas/DshIndexDocument' }
        '304': { description: If-None-Match 命中 }
        '503': { description: 市场开关关闭（DSHHUB_PLUGIN_MARKET_ENABLED=false） }

  /dsh/icons/{key}:
    get:
      security: []
      parameters: [{ name: key, in: path, required: true, schema: { type: string, pattern: '^[a-f0-9]{16}(\.(svg|png|jpg|webp))?$' } }]
      responses:
        '200':
          headers:
            Cache-Control: { schema: { type: string }, example: 'public, max-age=86400' }
          content:
            image/svg+xml: { schema: { type: string, format: binary } }
            image/png: { schema: { type: string, format: binary } }
        '404': { description: 无图标（前端用首字母占位） }

  /dsh/install/index.md:
    get:
      security: []
      responses:
        '200': { $ref: '#/components/responses/MarkdownDoc' }

  /dsh/install/{namespace}/{slug}/{version}.md:
    get:
      security: []
      description: 精确版本的安装文档；版本必须属于该插件且 status=PUBLISHED
      parameters:
        - { $ref: '#/components/parameters/Namespace' }
        - { $ref: '#/components/parameters/Slug' }
        - { name: version, in: path, required: true, schema: { type: string } }
      responses:
        '200': { $ref: '#/components/responses/MarkdownDoc' }
        '404': { description: 不存在 / 该版本未上架 / 私有空间（统一 404，不用 403） }

  /dsh/install/{namespace}/{slug}.md:
    get:
      security: []
      description: 旧路径别名，等价于"最新 PUBLISHED 版本"；直接 200 返回最新内容，不做 302
      parameters: [{ $ref: '#/components/parameters/Namespace' }, { $ref: '#/components/parameters/Slug' }]
      responses:
        '200': { $ref: '#/components/responses/MarkdownDoc' }
        '404': { description: 不存在 / 未上架 / 私有空间（统一 404，不用 403） }
```

