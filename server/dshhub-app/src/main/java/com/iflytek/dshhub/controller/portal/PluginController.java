package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginPublicUrlBuilder;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginDetailResponse;
import com.iflytek.dshhub.dto.PluginMarketInfoResponse;
import com.iflytek.dshhub.dto.PluginPage;
import com.iflytek.dshhub.dto.PluginVersionSummaryResponse;
import com.iflytek.dshhub.repository.PluginPageQueryRepository;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开插件市场控制器。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginController extends BaseApiController {

    private static final String NO_STORE = "no-store";

    private final PluginQueryService queryService;
    private final PluginIndexService indexService;
    private final PluginPageQueryRepository pageQueryRepository;
    private final PluginPublicUrlBuilder urls;
    private final ApiResponseFactory responseFactory;

    /**
     * 创建公开插件市场控制器。
     */
    public PluginController(PluginQueryService queryService,
                            PluginIndexService indexService,
                            PluginPageQueryRepository pageQueryRepository,
                            PluginPublicUrlBuilder urls,
                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.queryService = queryService;
        this.indexService = indexService;
        this.pageQueryRepository = pageQueryRepository;
        this.urls = urls;
        this.responseFactory = responseFactory;
    }

    /**
     * 查询市场插件列表。
     */
    @GetMapping
    public ResponseEntity<ApiResponse<PluginPage>> market(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) @Parameter(
                    schema = @Schema(ref = "#/components/schemas/PluginLabelSlug"))
            String label,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        PluginPageQueryRepository.MarketSort parsedSort = PluginPageQueryRepository.MarketSort
                .parse(sort)
                .orElseThrow(() -> new DomainBadRequestException("error.badRequest"));
        PluginPage result = pageQueryRepository.loadMarketPage(q, label, parsedSort,
                page == null ? 0 : page, size == null ? PluginPageQueryRepository.DEFAULT_MARKET_PAGE_SIZE : size);
        return withNoStore(ok("response.success.read", result));
    }

    /**
     * 查询插件市场信息。
     */
    @GetMapping("/market")
    public ApiResponse<PluginMarketInfoResponse> market() {
        PluginIndexService.IndexStateView state = indexService.state();
        PluginMarketInfoResponse response = new PluginMarketInfoResponse(
                urls.indexUrl(),
                urls.installIndexDocUrl(),
                indexService.marketEnabled(),
                indexService.uploadSourcesEnabled(),
                new PluginMarketInfoResponse.IndexState(state.dirty(), state.gen(),
                        state.lastBuiltAt(), state.pluginCount()));
        return ok("response.success.read", response);
    }

    /**
     * 获取插件详情。
     */
    @GetMapping("/{namespace}/{slug}")
    public ResponseEntity<ApiResponse<PluginDetailResponse>> detail(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginDetailResponse> lookup =
                queryService.detail(namespace, slug, PluginActorProjections.actor(principal, roles));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return withNoStore(ok("response.success.read", lookup.value()));
    }

    /**
     * 列出插件版本。
     */
    @GetMapping("/{namespace}/{slug}/versions")
    public ResponseEntity<ApiResponse<List<PluginVersionSummaryResponse>>> versions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<List<PluginVersionSummaryResponse>> lookup =
                queryService.versionList(namespace, slug, PluginActorProjections.actor(principal, roles));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return withNoStore(ok("response.success.read", lookup.value()));
    }

    /**
     * 构建禁止缓存的响应。
     */
    private <T> ResponseEntity<ApiResponse<T>> withNoStore(ApiResponse<T> body) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(body);
    }
}
