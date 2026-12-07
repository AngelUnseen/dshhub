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
import com.scb.dshhub.dto.PluginMarketInfoResponse;
import com.scb.dshhub.dto.PluginVersionResponse;
import com.scb.dshhub.service.plugin.PluginIndexService;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件市场信息、详情、版本控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginController extends BaseApiController {

    private final PluginQueryService pluginQueryService;
    private final PluginLabelAppService pluginLabelAppService;
    private final PluginIndexService pluginIndexService;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;

    public PluginController(PluginQueryService pluginQueryService,
                            PluginLabelAppService pluginLabelAppService,
                            PluginIndexService pluginIndexService,
                            PluginPublicUrlBuilder pluginPublicUrlBuilder,
                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginQueryService = pluginQueryService;
        this.pluginLabelAppService = pluginLabelAppService;
        this.pluginIndexService = pluginIndexService;
        this.pluginPublicUrlBuilder = pluginPublicUrlBuilder;
    }

    /**
     * 查询插件市场信息。
     */
    @GetMapping("/market")
    public ApiResponse<PluginMarketInfoResponse> market() {
        PluginIndexService.IndexStateView state = pluginIndexService.state();
        PluginMarketInfoResponse response = new PluginMarketInfoResponse(
                pluginPublicUrlBuilder.indexUrl(),
                pluginPublicUrlBuilder.installIndexDocUrl(),
                pluginIndexService.marketEnabled(),
                pluginIndexService.uploadSourcesEnabled(),
                new PluginMarketInfoResponse.IndexState(state.dirty(), state.gen(),
                        state.lastBuiltAt(), state.pluginCount()));
        return ok("response.success.read", response);
    }

    /**
     * 获取插件详情。
     *
     * <p>与技能侧 {@code SkillController#getSkillDetail} 同一分工：查询服务解析资源、裁决可见性
     * 并返回详情投影（看不到就抛 403 / 404 领域异常），控制器把投影装配成响应——标签按
     * {@code id} 调 {@link PluginLabelAppService} 填入（与 {@code GET /labels} 共用同一实现），
     * 详情页 URL 由本控制器拼。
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
                detail.namespace(),
                detail.slug(),
                detail.packageName(),
                detail.displayName(),
                detail.summary(),
                detail.iconUrl(),
                detail.ownerId(),
                detail.ownerDisplayName(),
                pluginPublicUrlBuilder.detailUrl(detail.namespace(), detail.slug()),
                detail.visibility(),
                detail.namespaceIsPublic(),
                detail.statusKey(),
                detail.noticeKey(),
                detail.promptCopyCount(),
                detail.latestVersion(),
                detail.installPrompt(),
                detail.npmRegistry(),
                detail.gitUrl(),
                detail.gitCommit(),
                detail.gitBranch(),
                pluginLabelAppService.listPluginLabelsByPluginId(detail.id()),
                detail.manualInstallCommand(),
                detail.canManageLifecycle(),
                detail.status(),
                detail.hidden(),
                toLifecycleVersion(detail.headlineVersion()),
                toLifecycleVersion(detail.publishedVersion()),
                toLifecycleVersion(detail.ownerPreviewVersion()),
                detail.hasPendingWork(),
                detail.resolutionMode(),
                detail.ownerPreviewSourceType(),
                detail.ownerPreviewPublishAttempt(),
                detail.ownerPreviewPublishError());
        return ok("response.success.read", response);
    }

    /**
     * 列出可见版本。
     *
     * <p>与技能侧 {@code GET /skills/{namespace}/{slug}/versions} 逐层同形：查询服务给出
     * 领域版本页 {@code Page<PluginVersion>}，控制器做响应投影（含 Unix 秒 → {@link Instant} 的换算）。
     *
     * <p>管理者看到全部状态，其他人只看到 {@code PUBLISHED}——可见范围由查询服务判定，
     * 控制器不再二次过滤。
     */
    @GetMapping("/{namespace}/{slug}/versions")
    public ApiResponse<PageResponse<PluginVersionResponse>> listVersions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = userNsRoles != null ? userNsRoles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        Page<PluginVersion> versions = pluginQueryService.versionList(
                namespace, slug, userId, namespaceRoles, platformRoles, PageRequest.of(page, size));
        Map<Long, String> sourceTypes = pluginQueryService.versionSourceTypes(versions.getContent());
        PageResponse<PluginVersionResponse> response = PageResponse.from(versions.map(version ->
                toVersionResponse(version, sourceTypes.get(version.getId()))));
        return ok("response.success.read", response);
    }

    /** 版本行投影：领域对象 → API 契约只发生在控制器，与技能侧同一分工。 */
    private static PluginVersionResponse toVersionResponse(PluginVersion version, String sourceType) {
        Long publishTimestamp = version.getPublishTimestamp();
        return new PluginVersionResponse(
                version.getId(),
                version.getVersion(),
                version.getStatus().name(),
                version.getChangelog(),
                publishTimestamp == null ? null : Instant.ofEpochSecond(publishTimestamp),
                version.getTarballSizeBytes(),
                version.getEnginesDsh() == null || version.getEnginesDsh().isBlank()
                        ? null : version.getEnginesDsh(),
                sourceType);
    }

    /**
     * 转换版本生命周期响应。
     *
     * <p>领域投影 {@code VersionProjection} → API 契约的这一步只发生在控制器：查询服务返回的
     * 详情投影承载领域类型，不预先摊平成响应快照。与技能侧
     * {@code SkillController#toLifecycleVersion} 同一分工。
     */
    private PluginLifecycleVersionResponse toLifecycleVersion(
            PluginLifecycleProjectionService.VersionProjection projection) {
        if (projection == null) {
            return null;
        }
        return new PluginLifecycleVersionResponse(projection.id(), projection.version(),
                projection.status(), projection.displayName(), projection.summary());
    }
}
