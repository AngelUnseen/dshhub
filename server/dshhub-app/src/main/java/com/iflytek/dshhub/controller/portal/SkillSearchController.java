package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.controller.support.IncludeOptions;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SkillLabelDto;
import com.iflytek.dshhub.dto.SkillSummaryResponse;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.service.SkillLabelProjectionService;
import com.iflytek.dshhub.service.SkillSearchAppService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 技能搜索控制器。
 */
@RestController
@RequestMapping({"/api/web/skills"})
public class SkillSearchController extends BaseApiController {
    private static final Pattern NON_NEGATIVE_INTEGER = Pattern.compile("\\d+");
    private static final String DEFAULT_SORT = "newest";
    private static final int DEFAULT_PAGE = 0;
    private static final int DEFAULT_SIZE = 20;

    private final SkillSearchAppService skillSearchAppService;
    private final SkillLabelProjectionService skillLabelProjectionService;

    /**
     * 创建技能搜索控制器。
     */
    public SkillSearchController(SkillSearchAppService skillSearchAppService,
                                 SkillLabelProjectionService skillLabelProjectionService,
                                 ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.skillSearchAppService = skillSearchAppService;
        this.skillLabelProjectionService = skillLabelProjectionService;
    }

    /**
     * 搜索技能。
     */
    @GetMapping
    @RateLimit(category = "search", authenticated = 60, anonymous = 20)
    public ApiResponse<SkillSearchAppService.SearchResponse> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String namespace,
            @RequestParam(name = "label", required = false) java.util.List<String> labels,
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
        SkillSearchAppService.SearchResponse response = skillSearchAppService.search(
                q,
                namespace,
                normalizeSort(sort),
                parseNonNegativeInt(page, DEFAULT_PAGE),
                parsePositiveInt(size, DEFAULT_SIZE),
                labels,
                userId,
                userNsRoles
        );

        return ok("response.success.read", includeLabels ? withLabels(response) : response);
    }

    /**
     * 补充搜索结果的分类标签。
     */
    private SkillSearchAppService.SearchResponse withLabels(SkillSearchAppService.SearchResponse response) {
        Map<Long, List<SkillLabelDto>> labelsBySkillId = skillLabelProjectionService.labelsBySkillIds(
                response.items().stream().map(SkillSummaryResponse::id).toList());

        List<SkillSummaryResponse> items = response.items().stream()
                .map(item -> item.withLabels(labelsBySkillId.getOrDefault(item.id(), List.of())))
                .toList();

        return new SkillSearchAppService.SearchResponse(items, response.total(), response.page(), response.size());
    }

    /**
     * 规范化排序参数。
     */
    private String normalizeSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return DEFAULT_SORT;
        }
        return sort.trim();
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
