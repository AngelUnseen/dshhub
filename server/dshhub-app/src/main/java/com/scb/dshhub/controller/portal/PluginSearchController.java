package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPage;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.repository.NamespacePluginQueryRepository;
import com.scb.dshhub.repository.PluginPageQueryRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 插件搜索控制器。
 */
@RestController
@RequestMapping("/api/web/plugins")
public class PluginSearchController extends BaseApiController {

    private final PluginPageQueryRepository pageQueryRepository;
    private final NamespacePluginQueryRepository namespacePluginQueryRepository;

    /**
     * 创建插件列表查询控制器。
     */
    public PluginSearchController(PluginPageQueryRepository pageQueryRepository,
                                  NamespacePluginQueryRepository namespacePluginQueryRepository,
                                  ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pageQueryRepository = pageQueryRepository;
        this.namespacePluginQueryRepository = namespacePluginQueryRepository;
    }

    /**
     * 查询市场插件列表。
     */
    @GetMapping
    @RateLimit(category = "plugin-search", authenticated = 60, anonymous = 20)
    public ApiResponse<PluginPage> search(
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
        return ok("response.success.read", result);
    }

    /**
     * 列出命名空间内的插件。
     */
    @GetMapping({"/api/v1/me/namespaces/{slug}/plugins", "/api/web/me/namespaces/{slug}/plugins"})
    @Operation(operationId = "listNamespacePlugins")
    public ApiResponse<List<NamespacePluginQueryRepository.NamespacePluginRow>> listNamespacePlugins(
            @PathVariable String slug, @RequestParam(required = false) String label,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return ok("response.success.read", namespacePluginQueryRepository.load(slug, label, PluginActorProjections.actor(principal, roles)));
    }
}
