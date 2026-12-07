package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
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
     * <p>与技能侧 {@code SkillController#getSkillDetail} 同一分工：查询服务解析资源、裁决可见性
     * 并返回详情投影（看不到就抛 403 / 404 领域异常），控制器只把标签按已解析到的 {@code id}
     * 填进响应——与 {@code GET /{namespace}/{slug}/labels} 共用同一个
     * {@link PluginLabelAppService}，排序 / 展示名口径只维护一份。
     */
    @GetMapping("/{namespace}/{slug}")
    public ApiResponse<PluginDetailResponse> getPluginDetail(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginDetailResponse detail =
                pluginQueryService.detail(namespace, slug, PluginActorProjections.actor(principal, roles));
        return ok("response.success.read",
                detail.withLabels(pluginLabelAppService.listPluginLabelsByPluginId(detail.id())));
    }

    /**
     * 列出可见版本。
     *
     * <p>版本历史不内联在详情响应里（与技能侧一致）：详情页单独调本接口渲染历史区块。
     */
    @GetMapping("/{namespace}/{slug}/versions")
    public ApiResponse<List<PluginVersionSummaryResponse>> listVersions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return ok("response.success.read",
                pluginQueryService.versionList(namespace, slug, PluginActorProjections.actor(principal, roles)));
    }
}
