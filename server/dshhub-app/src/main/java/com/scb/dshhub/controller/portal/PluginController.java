package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.dto.PluginMarketInfoResponse;
import com.scb.dshhub.dto.PluginVersionSummaryResponse;
import com.scb.dshhub.service.plugin.PluginIndexService;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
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

    /**
     * 创建公开插件市场控制器。
     */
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
     * <p>移植技能侧 {@code SkillController#getSkillDetail} 的分工：查询服务只解析资源与
     * 详情投影，标签由控制器按已解析到的 {@code id} 调标签应用服务填入——与
     * {@code GET /{namespace}/{slug}/labels} 共用同一个 {@link PluginLabelAppService}，
     * 排序 / 展示名口径只维护一份；已经做过可见性裁决的请求不再重复解析资源。
     */
    @GetMapping("/{namespace}/{slug}")
    public ApiResponse<PluginDetailResponse> getPluginDetail(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginDetailResponse> lookup =
                pluginQueryService.detail(namespace, slug, PluginActorProjections.actor(principal, roles));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        PluginDetailResponse detail = lookup.value();
        return ok("response.success.read",
                detail.withLabels(pluginLabelAppService.listPluginLabelsByPluginId(detail.id())));
    }

    /**
     * 列出插件版本。
     */
    @GetMapping("/{namespace}/{slug}/versions")
    public ApiResponse<List<PluginVersionSummaryResponse>> listVersions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<List<PluginVersionSummaryResponse>> lookup =
                pluginQueryService.versionList(namespace, slug, PluginActorProjections.actor(principal, roles));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return ok("response.success.read", lookup.value());
    }
}
