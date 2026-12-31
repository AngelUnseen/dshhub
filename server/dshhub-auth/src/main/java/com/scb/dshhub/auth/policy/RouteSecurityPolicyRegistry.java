package com.scb.dshhub.auth.policy;

import java.util.List;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

/**
 * Authoritative route-policy catalog shared by web security configuration,
 * API-token scope checks, and request-context projection.
 */
@Component
public class RouteSecurityPolicyRegistry {

    private static final List<RouteAuthorizationPolicy> AUTHORIZATION_POLICIES = List.of(
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/health"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-presentation"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-recommendations"),
            // 客户端下载：目录与安装包文件必须匿名可读——未登录访客也要能装桌面端。
            // 后台管理挂在 /api/v1/admin/** 之下，由下面的 authenticated 兜底 + SUPER_ADMIN 注解把守。
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/client-downloads"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/client-downloads/*/file"),
            // DSH 客户端更新检查：与安装包下载同口径匿名可读，不带任何凭据。
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/dsh/app/update/check"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-recommendations/topics/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-presentation/assets/*"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/search"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/resolve/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/download/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/providers"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/methods"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/me"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/session/bootstrap"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/direct/login"),
            RouteAuthorizationPolicy.permitAll(null, "/oauth2/authorization/**"),
            RouteAuthorizationPolicy.permitAll(null, "/login/oauth2/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/local/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/device/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/check"),
            RouteAuthorizationPolicy.permitAll(null, "/actuator/health"),
            // 错误转发：容器把未处理的异常转发到 /error 再渲染响应。若 /error 也要求登录，
            // 任何匿名端点上的 5xx 都会被换脸成 401「需要先登录」——把配置缺失、代码异常
            // 伪装成鉴权问题（插件市场索引源就这么被误判过）。/error 本身只渲染错误属性，不含业务数据。
            RouteAuthorizationPolicy.permitAll(null, "/error"),
            RouteAuthorizationPolicy.permitAll(null, "/v3/api-docs/**"),
            RouteAuthorizationPolicy.permitAll(null, "/swagger-ui/**"),
            RouteAuthorizationPolicy.permitAll(null, "/.well-known/**"),
            // 插件市场（T06）：/dsh 下的索引、图标与安装文档必须匿名可读，且**永不重定向**。
            // 该前缀不进认证链，也就不读会话、不读 Cookie（design §4.4「匿名可读」）。
            RouteAuthorizationPolicy.permitAll(null, "/dsh/**"),
            // 公开头像路径与 /dsh 同口径匿名可读（DSH 客户端按索引里的相对路径直接取图）。
            RouteAuthorizationPolicy.permitAll(null, "/plugin-avatars/**"),
            // 两段式发布（决策定稿 §二）：preview 会解包、会浅克隆内网 Git，必须登录且限流；
            // publish 的归属与幂等判定在服务层，这里只声明"必须登录"。
            // 两条都必须排在 /api/v1/plugins/*/* 之前——publish 恰好是两段 + 一个动词，
            // 而 GET 通配不吃 POST，但 preview 是单段、会被单段规则遗漏，所以显式前置。
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/plugins/package-preview"),
            // 头像暂存（发布页选填）：与技能侧 `/skills/avatar-uploads` 同口径——
            // 必须登录、上传者独占预览，且不对 API token 开放（下面 sessionOnly 有登记）。
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/plugins/avatar-uploads"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET,
                    "/api/v1/plugins/avatar-uploads/*/image"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/plugins/*/*/publish"),
            // 保留段的前置声明（与 skills 侧显式前置 star/rating/reviews 的做法一致）：
            // 这两个是治理侧完整报告，形状恰好是两段（scan-reports/42），不前置就会被下面的
            // /api/v1/plugins/*/* 兜成匿名。注册表首个命中生效，所以"声明在通配之前"就是全部防线。
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/plugins/scan-reports/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/plugins/reports/**"),
            // 个人插件列表按 plugin.created_by 按当前用户过滤，空间列表沿用空间权限校验。
            // 两个前缀的这两类列表均使用登录会话。
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/me/plugins"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/me/plugins"),
            // 市场运行时信息与插件详情/版本列表（design §7.1 `security: []`）。
            // 单段的市场列表只在 web 前缀（`/api/web/plugins`，与 `/api/web/skills` 同构）单独一条：
            // `/api/web/plugins/*/*` 是两段通配，匹配不到单段路径（Ant 里 `*` 至少要吃一段），
            // 漏了这一条，市场页就会落到 "未声明 ⇒ authenticated" 的兜底上，
            // 表现是"没登录看不到市场"——而它是匿名页。
            RouteAuthorizationPolicy.authenticated(HttpMethod.PATCH, "/api/v1/plugins/*/*/visibility"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/plugins/*/*/labels/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/plugins/*/*/labels/*"),
            // 写路由与技能 / 套件一致地同时覆盖 web 前缀（前端标签面板走 /api/web）。
            // 默认兜底虽然也是 authenticated，但显式声明才能让"这条端点需要登录"可读、可测。
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/plugins/*/*/labels/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/plugins/*/*/labels/*"),
            // web 前缀下的保留段防火墙（与 v1 同构）。PluginController / PluginSubmitController /
            // PluginSecurityScanController 都是 `/api/v1` 与 `/api/web` 双映射，所以 web 也有
            // `scan-reports/{id}` 这种"恰好两段"的治理路由；下面新增的
            // `permitAll(GET, "/api/web/plugins/*/*")` 会把任何两段路径兜成匿名，
            // 注册表首个命中生效，"声明在通配之前"就是全部防线。
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/plugins/package-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/plugins/avatar-uploads"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET,
                    "/api/web/plugins/avatar-uploads/*/image"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/plugins/*/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/plugins/scan-reports/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/plugins/reports/**"),
            // 手动重试发布（tasks.md T13）：作者/空间管理员/平台管理员发起，权限判定在服务层；
            // 这里只声明"必须登录"。六段路径不吃下面的 GET 通配（那些也全是 GET），但显式声明
            // 让"这条端点需要登录"成为可读契约，与 labels 两条的做法一致。
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST,
                    "/api/v1/plugins/*/*/versions/*/retry"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST,
                    "/api/web/plugins/*/*/versions/*/retry"),
            // 复制提示词计数上报：与技能侧下载同一口径——**匿名也计数**，统计的是请求次数。
            // 它不改任何状态机，只动两个计数器，对匿名开放不泄露证据/治理数据；
            // 防刷交给 @RateLimit（与下载同一套 IP + 签名 Cookie 身份），而不是登录墙——
            // 登录墙只会让匿名访客的真实复制行为从统计里消失，却挡不住登录用户刷。
            RouteAuthorizationPolicy.permitAll(HttpMethod.POST,
                    "/api/v1/plugins/*/*/prompt-copies"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.POST,
                    "/api/web/plugins/*/*/prompt-copies"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/plugins"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/plugins/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/plugins/*/*/versions"),
            // Web 前缀的插件版本列表：详情页 usePluginVersions 走的就是这一条，
            // 与技能侧 `/api/web/skills/*/*/versions` 同口径。不补的话它会落到默认
            // authenticated 兜底，匿名访问返回 401，被前端全局错误处理器硬跳登录。
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/plugins/*/*/versions"),
            // 插件标签读取（管理面板的权威读取源）：与技能 / 套件完全同形——
            // 读匿名、可见性在服务层按实体判，写操作仍要登录。
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/plugins/*/*/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/plugins/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/plugins/*/*/labels"),
            // 扫描摘要（v2.20 ② 只回 scanStatus、无任何披露）。五段路径既不吃两段通配也不吃
            // `*/*/versions`，因此必须显式声明；声明在通配之后也安全（无重叠模式），
            // 但与其兄弟条目放在一起更容易看出"插件面的匿名读取一共就这几条"。
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET,
                    "/api/v1/plugins/*/*/versions/*/security-scan"),
            // 版本文件正文（插件侧只保留 README 快照）：与技能侧 `/versions/{v}/file` 同一口径——
            // 匿名可读（可见性在服务层按实体判），路径里带版本段，两段通配覆盖不到必须显式声明。
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET,
                    "/api/v1/plugins/*/*/versions/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET,
                    "/api/web/plugins/*/*/versions/*/file"),
            RouteAuthorizationPolicy.roles(null, "/actuator/prometheus", "SUPER_ADMIN", "AUDITOR"),
            RouteAuthorizationPolicy.roles(null, "/actuator/metrics", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.roles(null, "/actuator/metrics/**", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/*/rating"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/rating"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/*/rating"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/rating"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/subscription"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/*/subscription"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/subscription"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/subscription"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/skills/avatar-uploads"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/skills/package-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/avatar-uploads/*/image"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/avatar"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/resolve"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/skills/avatar-uploads"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/skills/package-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/avatar-uploads/*/image"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/avatar"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/resolve"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/suites/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/suites/*/*/labels"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/resources"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/me/suites"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/suites/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.POST, "/api/v1/suites/*/*/install-plan"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/suites/member-candidates"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/suites/*/versions/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/submit"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/reopen"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/yank"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/hide"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/restore"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/archive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/unarchive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/suites/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/reviews/*/approve"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/reviews/*/reject"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/previews/*/confirm"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/suite-bundles/operations/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/cancel"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/retry"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/suites/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/suites/*/*/labels"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/resources"),

            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/me/suites"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/suites/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.POST, "/api/web/suites/*/*/install-plan"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/suites/member-candidates"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/suites/*/versions/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/submit"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/reopen"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/yank"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/hide"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/restore"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/archive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/unarchive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/suites/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/reviews/*/approve"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/reviews/*/reject"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/previews/*/confirm"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/suite-bundles/operations/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/operations/*/cancel"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/operations/*/retry"),
            RouteAuthorizationPolicy.roles(HttpMethod.DELETE, "/api/v1/skills/id/*", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.roles(HttpMethod.DELETE, "/api/v1/skills/*/*", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/id/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/namespaces"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/namespaces/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/namespaces"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/namespaces/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/namespaces/*/members/*/team-auto-publication"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/namespaces/*/members/*/team-auto-publication"),
            RouteAuthorizationPolicy.authenticated(null, "/api/v1/admin/**"),
            // 会话审计上报：仅登录会话 + CSRF，不对 API token 开放（见 SESSION_ONLY_ROUTES）。
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/dsh/sessions/archive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/cli/v1/auth/whoami"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/cli/v1/namespaces/*/skills"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/search"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/*/*/resolve"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/*/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/*/*/versions/*/download"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/cli/v1/skills/*/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/cli/v1/skills/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/cli/v1/skills/*/publish/validate")
    );

    private static final List<ApiTokenPolicy> API_TOKEN_POLICIES = List.of(
            ApiTokenPolicy.allow(null, "/api/v1/health"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-presentation"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-recommendations"),
            // 对外公开读，但对 API token 仍要求最保守的读能力：契约测试规定新增 token 策略
            // 一律显式归到 skill:read，避免有人顺手把"公开"翻译成"任意 token 可读"。
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/client-downloads", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/client-downloads/*/file", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/dsh/app/update/check", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-recommendations/topics/*"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-presentation/assets/*"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/providers"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/methods"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/me"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/device/**"),
            ApiTokenPolicy.allow(null, "/api/v1/check"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/whoami"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/search"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/skills"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/package-preview", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/package-preview", "skill:submit"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/skills/**"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/skills"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/skills/**"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/labels"),
            // 插件市场（T06）在 v1 对 API token **一律不开放**：本表刻意没有任何
            // /api/v1/plugins/** 条目，拒绝语义就是"没有匹配的 policy ⇒ unsupported"。
            // preview / publish 同样是 session-only（本期不提供 CLI 发布插件），
            // 因此它们也没有 token 策略——不是漏配。
            //
            // 为什么不能给"公开读"配 require(GET, "/api/v1/plugins/*/*", "skill:read")：
            // Ant 的两段通配必然同时吃掉 scan-reports/42 与 reports/42——那两条是
            // 治理侧证据，配上 scope 等于给任何持 skill:read 的 token 开出后门。
            // 而 allow/require 表达不了"排除保留段"，所以只能整体不开。
            // 功能上也没有损失：插件读取本身匿名可读，客户端不带 token 即可。
            // 运行期由 SESSION_ONLY_ROUTES 登记 + 本表无策略共同保证（见类尾注释）。
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/labels"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/v1/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/v1/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/v1/skills/*/rating"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/v1/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/v1/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/web/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/web/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/web/skills/*/rating"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/web/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/web/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/namespaces"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/namespaces/*"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/namespaces"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/namespaces/*"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/namespaces", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/namespaces/page", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/me/namespaces", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/me/namespaces/page", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/suites/**"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/resources"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/suites", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.POST, "/api/v1/suites/*/*/install-plan"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/suites/*/versions/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/submit", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/publish", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/reopen", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/yank", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/hide", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/restore", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/archive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/unarchive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/suites/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/preview", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/previews/*/confirm", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/suite-bundles/operations/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/cancel", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/retry", "suite:legacy-write"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/suites/**"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/resources"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/me/suites", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.POST, "/api/web/suites/*/*/install-plan"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/suites/*/versions/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/submit", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/publish", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/reopen", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/yank", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/hide", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/restore", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/archive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/unarchive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/suites/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/preview", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/previews/*/confirm", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/suite-bundles/operations/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/operations/*/cancel", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/operations/*/retry", "suite:legacy-write"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/resolve/**"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/download"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/download/**"),
            ApiTokenPolicy.allow(null, "/.well-known/**"),
            ApiTokenPolicy.allow(null, "/actuator/health"),
            ApiTokenPolicy.allow(null, "/v3/api-docs/**"),
            ApiTokenPolicy.allow(null, "/swagger-ui/**"),
            ApiTokenPolicy.require(null, "/api/v1/tokens", "token:manage"),
            ApiTokenPolicy.require(null, "/api/v1/tokens/**", "token:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/id/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/*/versions/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/skills/*/*/versions/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/visibility", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/visibility", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/archive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/unarchive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/archive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/unarchive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/versions/*/withdraw-review", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/versions/*/withdraw-review", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/versions/*/rerelease", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/versions/*/rerelease", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/submit-review", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/submit-review", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/confirm-publish", "skill:publish-private"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/confirm-publish", "skill:publish-private"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/versions/*/yank", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/versions/*/yank", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/versions/*/security-audit/retry", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/publish", "skill:submit"),

            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/auth/whoami"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/namespaces/*/skills"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/search"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/*/*/resolve"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/*/*/download"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/*/*/versions/*/download"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/cli/v1/skills/*/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/cli/v1/skills/*/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/cli/v1/skills/*/publish/validate", "skill:submit")
    );

    /**
     * Authorization routes that intentionally have no API-token counterpart, keyed as
     * {@code "<METHOD|ANY> <pattern>"} to match {@link #routeKey(HttpMethod, String)}.
     *
     * <p>These are browser-session surfaces: the interactive login flows, the admin console,
     * team-only automatic publication grants and skill deletion, which goes through {@code /api/v1} or
     * {@code /api/cli/v1} with the {@code skill:delete} scope instead. Bearer tokens are
     * deliberately rejected on exactly these routes and nowhere else &mdash; anything else the
     * authorization list opens must also be reachable with a token holding the required scope.</p>
     */
    private static final Set<String> SESSION_ONLY_ROUTES = Set.of(
            "ANY /api/v1/auth/session/bootstrap",
            "ANY /api/v1/auth/direct/login",
            "ANY /api/v1/auth/local/**",
            "ANY /api/v1/admin/**",
            "ANY /api/v1/admin/dsh-sessions/**",
            "POST /api/v1/dsh/sessions/archive",

            "POST /api/v1/skills/avatar-uploads",
            "POST /api/web/skills/avatar-uploads",
            "POST /api/v1/suites/reviews/*/approve",
            "POST /api/v1/suites/reviews/*/reject",
            "POST /api/web/suites/reviews/*/approve",
            "POST /api/web/suites/reviews/*/reject",
            "DELETE /api/web/skills/id/*",
            "DELETE /api/web/skills/*/*",
            "PUT /api/v1/namespaces/*/members/*/team-auto-publication",
            // ── 插件市场（T06）整体走 session/匿名口径，v1 不对 API token 开放 ─────────────────
            // 插件读取本身匿名可读，客户端不带 token 即可；反过来，只要给"公开读"配一条
            // require(GET,"/api/v1/plugins/*/*","skill:read")，Ant 的两段通配就会把
            // submissions/123 与 scan-reports/42 一起放进来（提权）。
            // 运行时的拦截来自"API_TOKEN_POLICIES 里没有任何 /api/v1/plugins/** 条目" ⇒ unsupported；
            // 下面这些登记是**契约声明**：任何往插件路径加 token 策略的改动都会让
            // sessionOnlyRoutes_areRejectedForApiTokens 立刻变红。
            "ANY /api/v1/plugins/**",
            // 插件写路径本期**不提供 CLI 发布**，因此 preview / publish 与其余插件端点一样
            // 只认浏览器会话。下面这两条是对 ANY 通配的冗余钉住：哪天有人删掉通配，
            // 它们仍然会挡住 API token。
            "POST /api/v1/plugins/package-preview",
            "POST /api/v1/plugins/*/*/publish",
            "POST /api/v1/plugins/avatar-uploads",
            "GET /api/v1/plugins/avatar-uploads/*/image",
            "POST /api/web/plugins/package-preview",
            "POST /api/web/plugins/avatar-uploads",
            "GET /api/web/plugins/avatar-uploads/*/image",
            "POST /api/web/plugins/*/*/publish",
            "POST /api/v1/plugins/*/*/versions/*/retry",
            "POST /api/web/plugins/*/*/versions/*/retry",
            // 复制提示词计数上报：匿名可调用，但**仍然不接受 API token**（插件面 v1 整体不开放）。
            // 两者不矛盾：匿名 = 浏览器/DSH 客户端不带凭据；session-only = 不认 Bearer。
            // 这两条同时承担上面的门禁配对作用（routeKey 精确匹配），别随着授权方式一起删。
            "POST /api/v1/plugins/*/*/prompt-copies",
            "POST /api/web/plugins/*/*/prompt-copies",
            // 逐条列出（与授权表里的插件条目一一对应）：门禁测试用 routeKey 精确匹配，
            // 只有 "GET <pattern>" 这种精确键才能被它识别为"已登记"。
            "PATCH /api/v1/plugins/*/*/visibility",
            "PUT /api/v1/plugins/*/*/labels/*",
            "DELETE /api/v1/plugins/*/*/labels/*",
            "GET /api/v1/plugins",
            "GET /api/web/plugins",
            "GET /api/v1/plugins/*/*",
            "GET /api/v1/plugins/*/*/versions",
            "GET /api/web/plugins/*/*/versions",
            "GET /api/v1/plugins/*/*/versions/*/security-scan",
            // 版本文件正文与详情的读口径一致：匿名可读，v1 对 API token 不开放（与上一条同侧）。
            "GET /api/v1/plugins/*/*/versions/*/file",
            "GET /api/web/plugins/*/*/versions/*/file",
            "GET /api/v1/me/plugins",
            "GET /api/web/me/plugins",
            "GET /api/v1/plugins/scan-reports/**",
            "GET /api/v1/plugins/reports/**",
            // 插件标签读取（管理面板权威源）与 web 侧详情/保留段：同样"读匿名、token 不开放"。
            // 逐条登记是因为插件在 v1 对 token 整体 unsupported，而门禁测试按 routeKey 精确匹配，
            // 只有显式键才被认作"已声明"。
            "GET /api/v1/plugins/*/*/labels",
            "GET /api/web/plugins/*/*",
            "GET /api/web/plugins/*/*/labels",
            "PUT /api/web/plugins/*/*/labels/*",
            "DELETE /api/web/plugins/*/*/labels/*",
            "GET /api/web/plugins/scan-reports/**",
            "GET /api/web/plugins/reports/**",
            "PUT /api/web/namespaces/*/members/*/team-auto-publication"
    );

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public List<RouteAuthorizationPolicy> authorizationPolicies() {
        return AUTHORIZATION_POLICIES;
    }

    public List<ApiTokenPolicy> apiTokenPolicies() {
        return API_TOKEN_POLICIES;
    }

    /**
     * Resolves the first matching authorization policy for a request. Routes not
     * listed in the catalog follow Spring Security's authenticated fallback.
     */
    public AccessLevel accessLevel(String method, String path) {
        if (path == null) {
            return AccessLevel.AUTHENTICATED;
        }
        return AUTHORIZATION_POLICIES.stream()
                .filter(policy -> policy.matches(method, path, pathMatcher))
                .map(RouteAuthorizationPolicy::accessLevel)
                .findFirst()
                .orElse(AccessLevel.AUTHENTICATED);
    }

    /**
     * Authorization routes that are deliberately unreachable with an API token.
     */
    public Set<String> sessionOnlyRoutes() {
        return SESSION_ONLY_ROUTES;
    }

    /**
     * Stable key for a route in the authorization list, used to pair it with
     * {@link #sessionOnlyRoutes()}.
     */
    public static String routeKey(HttpMethod method, String pattern) {
        return (method == null ? "ANY" : method.name()) + " " + pattern;
    }

    /**
     * Returns the application-relative request path used by security policies.
     *
     * <p>When a reverse proxy supplies {@code X-Forwarded-Prefix}, Spring exposes
     * that external prefix through {@code getRequestURI()} while keeping the
     * application route in {@code getServletPath()}. Security filters must match
     * the latter or bearer authentication is skipped for sub-path deployments.</p>
     */
    public static String requestPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        if (servletPath != null && !servletPath.isBlank()) {
            return servletPath;
        }
        return request.getRequestURI();
    }

    public ApiTokenAuthorizationDecision authorizeApiToken(String method, String path, Set<String> tokenScopes) {
        if (!isApiPath(path)) {
            return ApiTokenAuthorizationDecision.allow();
        }

        for (ApiTokenPolicy policy : API_TOKEN_POLICIES) {
            if (!policy.matches(method, path, pathMatcher)) {
                continue;
            }
            if (policy.requiredScope() == null || tokenScopes.contains(policy.requiredScope())) {
                return ApiTokenAuthorizationDecision.allow();
            }
            return ApiTokenAuthorizationDecision.missingScope(policy.requiredScope());
        }

        return ApiTokenAuthorizationDecision.unsupported(path);
    }

    public boolean shouldIgnoreCsrf(String method, String path, String authorizationHeader) {
        return shouldIgnoreCsrf(method, path, authorizationHeader, false);
    }

    public boolean shouldIgnoreCsrf(String method, String path, String authorizationHeader, boolean hasSessionCookie) {
        if (!hasSessionCookie && authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            return true;
        }
        if (path == null) {
            return false;
        }
        if (!"POST".equalsIgnoreCase(method)) {
            return false;
        }
        return "/api/v1/auth/device/code".equals(path)
                || "/api/v1/auth/device/token".equals(path);
    }

    public boolean shouldProjectRequestContext(String path) {
        return path != null && path.startsWith("/api/");
    }

    private boolean isApiPath(String path) {
        return shouldProjectRequestContext(path);
    }

    public record ApiTokenAuthorizationDecision(boolean allowed, String requiredScope, String message) {
        public static ApiTokenAuthorizationDecision allow() {
            return new ApiTokenAuthorizationDecision(true, null, null);
        }

        public static ApiTokenAuthorizationDecision missingScope(String requiredScope) {
            return new ApiTokenAuthorizationDecision(false, requiredScope, "Missing API token scope: " + requiredScope);
        }

        public static ApiTokenAuthorizationDecision unsupported(String path) {
            return new ApiTokenAuthorizationDecision(false, null, "API token cannot access endpoint: " + path);
        }
    }

    public enum AccessLevel {
        PERMIT_ALL,
        AUTHENTICATED,
        ROLE_PROTECTED
    }

    public record RouteAuthorizationPolicy(HttpMethod method, String pattern, AccessLevel accessLevel, String[] roles) {
        public static RouteAuthorizationPolicy permitAll(HttpMethod method, String pattern) {
            return new RouteAuthorizationPolicy(method, pattern, AccessLevel.PERMIT_ALL, new String[0]);
        }

        public static RouteAuthorizationPolicy authenticated(HttpMethod method, String pattern) {
            return new RouteAuthorizationPolicy(method, pattern, AccessLevel.AUTHENTICATED, new String[0]);
        }

        public static RouteAuthorizationPolicy roles(HttpMethod method, String pattern, String... roles) {
            return new RouteAuthorizationPolicy(method, pattern, AccessLevel.ROLE_PROTECTED, roles);
        }

        public RequestMatcher toRequestMatcher() {
            return method == null
                    ? new AntPathRequestMatcher(pattern)
                    : new AntPathRequestMatcher(pattern, method.name());
        }

        boolean matches(String requestMethod, String requestPath, AntPathMatcher matcher) {
            if (method != null && (requestMethod == null || !method.name().equalsIgnoreCase(requestMethod))) {
                return false;
            }
            return matcher.match(pattern, requestPath);
        }
    }

    public record ApiTokenPolicy(HttpMethod method, String pattern, String requiredScope) {
        static ApiTokenPolicy allow(HttpMethod method, String pattern) {
            return new ApiTokenPolicy(method, pattern, null);
        }

        static ApiTokenPolicy require(HttpMethod method, String pattern, String requiredScope) {
            return new ApiTokenPolicy(method, pattern, requiredScope);
        }

        boolean matches(String requestMethod, String requestPath, AntPathMatcher matcher) {
            if (method != null && (requestMethod == null || !method.name().equalsIgnoreCase(requestMethod))) {
                return false;
            }
            return matcher.match(pattern, requestPath);
        }
    }
}

