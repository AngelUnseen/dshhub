package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.dto.PluginLifecycleVersionResponse;
import com.scb.dshhub.dto.PluginPresentationResponse;
import com.scb.dshhub.dto.PluginVersionResponse;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件详情与版本控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginController extends BaseApiController {

    /** 正文类型：Markdown 原文按纯文本下发（与技能侧文件正文同一形态，前端直接 fetchText）。 */
    private static final MediaType TEXT_PLAIN_UTF8 = new MediaType("text", "plain", StandardCharsets.UTF_8);

    private final PluginQueryService pluginQueryService;
    private final PluginLabelAppService pluginLabelAppService;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;

    public PluginController(PluginQueryService pluginQueryService,
                            PluginLabelAppService pluginLabelAppService,
                            PluginPublicUrlBuilder pluginPublicUrlBuilder,
                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginQueryService = pluginQueryService;
        this.pluginLabelAppService = pluginLabelAppService;
        this.pluginPublicUrlBuilder = pluginPublicUrlBuilder;
    }

    /**
     * 获取插件详情
     */
    @GetMapping("/{namespace}/{slug}")
    public ApiResponse<PluginDetailResponse> getPluginDetail(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = userNsRoles != null ? userNsRoles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();

        PluginQueryService.PluginDetailDTO detail = pluginQueryService.getPluginDetail(
                namespace, slug, userId, namespaceRoles, platformRoles);

        PluginDetailResponse response = new PluginDetailResponse(
                detail.id(),
                detail.slug(),
                detail.displayName(),
                detail.ownerId(),
                detail.ownerDisplayName(),
                detail.summary(),
                detail.visibility(),
                detail.status(),
                detail.promptCopyCount(),
                detail.hidden(),
                namespace,
                pluginLabelAppService.listPluginLabelsByPluginId(detail.id()),
                detail.canManageLifecycle(),
                toLifecycleVersion(detail.headlineVersion(), false),
                toLifecycleVersion(detail.publishedVersion(), false),
                toLifecycleVersion(detail.ownerPreviewVersion(), true),
                detail.ownerPreviewReviewComment(),
                detail.resolutionMode(),
                pluginQueryService.avatarUrl(detail.activeAvatarId()),
                detail.ownerReadOnly(),
                detail.packageName(),
                detail.npmRegistry(),
                detail.gitUrl(),
                detail.gitCommit(),
                detail.manualInstallCommand(),
                pluginPublicUrlBuilder.detailUrl(namespace, detail.slug()));
        return ok("response.success.read", response);
    }

    /**
     * 读取指定版本冻结的展示覆盖（自定义简介 / 概览）。
     *
     * <p>发布页「更新插件」时用它回填上一个已上架版本的自定义内容：新包只提供包内建议，
     * 作者先前写过的简介与概览不能因为换包就丢失。权限与 {@code /file} 同一套闸门——
     * 能读 README 的人才能读这份覆盖。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/presentation")
    public ApiResponse<PluginPresentationResponse> presentation(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", pluginQueryService.readPluginPresentation(namespace, slug, version, userId,
                roles == null ? Map.of() : roles, principal == null || principal.platformRoles() == null ? Set.of() : principal.platformRoles()));
    }

    /** Detail display uses the effective frozen overview; publication editing uses /presentation. */
    @GetMapping("/{namespace}/{slug}/versions/{version}/overview")
    public ApiResponse<PluginPresentationResponse> overview(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", pluginQueryService.readPluginDetailOverview(namespace, slug, version, userId,
                roles == null ? Map.of() : roles,
                principal == null || principal.platformRoles() == null ? Set.of() : principal.platformRoles()));
    }

    /**
     * 获取指定版本的文件内容（插件侧只保留 README 快照，{@code path} 只认包根 README 名）。
     *
     * <p>与技能侧 {@code GET /{ns}/{slug}/versions/{version}/file?path=} 完全同形——同一段路径、
     * 同一个 {@code path} query param、同一响应形态（纯文本、no-store、不进详情包）。没有 README
     * 时回 204：「这个版本没写 README」是正常结果，不是错误。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/file")
    public ResponseEntity<byte[]> getPluginFile(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String version,
            @RequestParam("path") String path,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = userNsRoles != null ? userNsRoles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();

        return pluginQueryService.readPluginFile(namespace, slug, version, path,
                        userId, namespaceRoles, platformRoles)
                .map(content -> ResponseEntity.ok()
                        .header(HttpHeaders.CACHE_CONTROL, "no-store, must-revalidate")
                        .contentType(TEXT_PLAIN_UTF8)
                        .body(content.getBytes(StandardCharsets.UTF_8)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /**
     * 列出可见版本
     */
    @GetMapping("/{namespace}/{slug}/versions")
    public ApiResponse<PageResponse<PluginVersionResponse>> listVersions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        Page<PluginVersion> versions = pluginQueryService.listVersions(
                namespace, slug, userId, userNsRoles, PageRequest.of(page, size));
        Map<Long, String> sourceTypes = pluginQueryService.versionSourceTypes(versions.getContent());
        PageResponse<PluginVersionResponse> response = PageResponse.from(versions.map(version ->
                toVersionResponse(version, sourceTypes.get(version.getId()))));
        return ok("response.success.read", response);
    }

    /** 版本行投影：领域对象 → API 契约只发生在控制器，与技能侧同一分工。 */
    private static PluginVersionResponse toVersionResponse(PluginVersion version, String sourceType) {
        return new PluginVersionResponse(
                version.getId(),
                version.getVersion(),
                version.getStatus().name(),
                version.getChangelog(),
                version.getPublishedAt(),
                version.getTarballSizeBytes(),
                version.getFileCount(),
                version.getEnginesDsh() == null || version.getEnginesDsh().isBlank()
                        ? null : version.getEnginesDsh(),
                sourceType);
    }

    /**
     * 转换版本生命周期响应。
     *
     * <p>{@code ownerView} 决定是否下发发布失败信息：这些字段此前只由 owner-only 的
     * progress 端点提供，删掉那个端点后并入详情，口径不能跟着变成公开。
     *
     * <p>领域投影 {@code VersionProjection} → API 契约的这一步只发生在控制器：查询服务返回的
     * 详情投影承载领域类型，不预先摊平成响应快照。与技能侧
     * {@code SkillController#toLifecycleVersion} 同一分工。
     */
    private PluginLifecycleVersionResponse toLifecycleVersion(
            PluginLifecycleProjectionService.VersionProjection projection, boolean ownerView) {
        if (projection == null) {
            return null;
        }
        if (!ownerView) {
            return PluginLifecycleVersionResponse.publicView(projection.id(), projection.version(),
                    projection.status(), projection.displayName(), projection.summary());
        }
        return new PluginLifecycleVersionResponse(projection.id(), projection.version(),
                projection.status(), projection.displayName(), projection.summary(),
                projection.publishAttempt(), projection.publishError(),
                projection.buildAttempt(), projection.buildError());
    }
}
