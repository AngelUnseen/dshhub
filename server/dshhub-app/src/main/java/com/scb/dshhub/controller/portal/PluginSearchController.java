package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.controller.support.IncludeOptions;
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
import java.util.regex.Pattern;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 插件搜索控制器。
 */
@RestController
public class PluginSearchController extends BaseApiController {
    private static final Pattern NON_NEGATIVE_INTEGER = Pattern.compile("\\d+");
    private static final String DEFAULT_SORT = "newest";
    private static final int DEFAULT_PAGE = 0;
    private static final int DEFAULT_SIZE = 20;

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
    @GetMapping({"/api/v1/plugins", "/api/web/plugins"})
    @Operation(operationId = "searchPlugins")
    @RateLimit(category = "plugin-search", authenticated = 60, anonymous = 20)
    public ApiResponse<PluginPage> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String namespace,
            @RequestParam(name = "label", required = false) List<String> labels,
            @Parameter(description = "Optional response expansions. Supported value: labels")
            @RequestParam(name = "include", required = false) List<String> include,
            @Parameter(schema = @Schema(defaultValue = DEFAULT_SORT))
            @RequestParam(required = false) String sort,
            @Parameter(schema = @Schema(type = "integer", defaultValue = "0", minimum = "0"))
            @RequestParam(required = false) String page,
            @Parameter(schema = @Schema(type = "integer", defaultValue = "20", minimum = "1"))
            @RequestParam(required = false) String size,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        boolean includeLabels = IncludeOptions.includesLabels(include);
        PluginPageQueryRepository.MarketSort parsedSort = PluginPageQueryRepository.MarketSort
                .parse(sort)
                .orElseThrow(() -> new DomainBadRequestException("error.badRequest"));
        PluginPage result = pageQueryRepository.loadMarketPage(q, namespace, labels, parsedSort,
                parseNonNegativeInt(page, DEFAULT_PAGE),  parsePositiveInt(size, DEFAULT_SIZE), includeLabels,
                PluginActorProjections.marketActor(userId, userNsRoles));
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

    /**
     * 解析非负整数。
     */
    private int parseNonNegativeInt(String rawValue, int defaultValue) {
        if (rawValue == null || rawValue.isBlank()) {
            return defaultValue;
        }
        String normalized = rawValue.trim();
        if (!NON_NEGATIVE_INTEGER.matcher(normalized).matches()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(normalized);
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    /**
     * 解析正整数。
     */
    private int parsePositiveInt(String rawValue, int defaultValue) {
        int parsed = parseNonNegativeInt(rawValue, defaultValue);
        return parsed > 0 ? parsed : defaultValue;
    }
}
