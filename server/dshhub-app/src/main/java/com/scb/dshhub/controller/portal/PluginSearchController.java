package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.controller.support.IncludeOptions;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.plugin.PluginSearchAppService;
import com.scb.dshhub.service.plugin.PluginLabelProjectionService;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.dto.LabelDto;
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

    private final PluginSearchAppService pluginSearchAppService;
    private final PluginLabelProjectionService pluginLabelProjectionService;

    /**
     * 创建插件列表查询控制器。
     */
    public PluginSearchController(PluginSearchAppService pluginSearchAppService,
                                  PluginLabelProjectionService pluginLabelProjectionService,
                                  ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginSearchAppService = pluginSearchAppService;
        this.pluginLabelProjectionService = pluginLabelProjectionService;
    }

    /**
     * 查询市场插件列表。
     *
     * <p>市场列表只挂在 web 前缀，与技能市场（{@code GET /api/web/skills}）同构；
     * {@code /api/v1/plugins} 单段别名已下线，其余插件端点仍保持双前缀。
     */
    @GetMapping("/api/web/plugins")
    @Operation(operationId = "searchPlugins")
    @RateLimit(category = "plugin-search", authenticated = 60, anonymous = 20)
    public ApiResponse<PluginSearchAppService.SearchResponse> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String namespace,
            @RequestParam(name = "label", required = false) List<String> labels,
            @Parameter(description = "Optional response expansions. Supported value: labels")
            @RequestParam(name = "include", required = false) List<String> include,
            @Parameter(schema = @Schema(defaultValue = DEFAULT_SORT))
            @RequestParam(name = "sortBy", required = false) String sortBy,
            @Parameter(schema = @Schema(type = "integer", defaultValue = "0", minimum = "0"))
            @RequestParam(required = false) String page,
            @Parameter(schema = @Schema(type = "integer", defaultValue = "20", minimum = "1"))
            @RequestParam(required = false) String size,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        boolean includeLabels = IncludeOptions.includesLabels(include);
        String callerId = principal == null ? userId : principal.userId();
        PluginSearchAppService.SearchResponse result = pluginSearchAppService.search(
                q,
                namespace,
                sortBy,
                parseNonNegativeInt(page, DEFAULT_PAGE),
                parsePositiveInt(size, DEFAULT_SIZE),
                labels,
                callerId,
                userNsRoles
        );
        return ok("response.success.read", includeLabels ? withLabels(result) : result);
    }

    private PluginSearchAppService.SearchResponse withLabels(PluginSearchAppService.SearchResponse response) {
        Map<Long, List<LabelDto>> labelsByPluginId = pluginLabelProjectionService.labelsByPluginIds(
                response.items().stream().map(PluginSummaryResponse::id).toList());
        List<PluginSummaryResponse> items = response.items().stream()
                .map(item -> item.withLabels(labelsByPluginId.getOrDefault(item.id(), List.of())))
                .toList();
        return new PluginSearchAppService.SearchResponse(items, response.total(), response.page(), response.size());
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
