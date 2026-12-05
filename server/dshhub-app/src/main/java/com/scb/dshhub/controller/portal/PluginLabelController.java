package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * 插件分类标签管理控制器。
 *
 * <p>形状与 {@link SkillLabelController} 保持一致：身份取 {@code AuthContextFilter} 投影的
 * {@code userId} / {@code userNsRoles} 请求属性（不解析 principal），三个方法都返回
 * {@code ApiResponse} 信封，读写状态码交给统一的响应工厂，不用方法级注解覆写。
 */
@RestController
@RequestMapping({
        "/api/v1/plugins/{namespace}/{slug}/labels",
        "/api/web/plugins/{namespace}/{slug}/labels"
})
public class PluginLabelController extends BaseApiController {

    private final PluginLabelAppService pluginLabelAppService;

    /**
     * 创建插件分类标签管理控制器。
     */
    public PluginLabelController(PluginLabelAppService pluginLabelAppService,
                                 ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginLabelAppService = pluginLabelAppService;
    }

    /**
     * 列出插件分类标签。
     */
    @GetMapping
    public ApiResponse<List<LabelDto>> listLabels(@PathVariable String namespace,
                                                  @PathVariable String slug,
                                                  @RequestAttribute(value = "userId", required = false) String userId,
                                                  @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read",
                pluginLabelAppService.listPluginLabels(namespace, slug, userId, userNsRoles != null ? userNsRoles : Map.of()));
    }

    /**
     * 添加插件分类标签。
     *
     * <p>{@code labelSlug} 保留 {@code PluginLabelSlug} 词表约束（与技能侧唯一的注解差异，
     * 那里是裸 String）；去掉只会让生成类型退化，不影响行为。
     */
    @PutMapping("/{labelSlug}")
    public ApiResponse<LabelDto> attachLabel(@PathVariable String namespace,
                                             @PathVariable String slug,
                                             @PathVariable @Parameter(schema = @Schema(ref = "#/components/schemas/PluginLabelSlug")) String labelSlug,
                                             @RequestAttribute("userId") String userId,
                                             @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                             HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                pluginLabelAppService.attachLabel(
                        namespace,
                        slug,
                        labelSlug,
                        userId,
                        userNsRoles != null ? userNsRoles : Map.of(),
                        AuditRequestContext.from(httpRequest)
                ));
    }

    /**
     * 移除插件分类标签。
     */
    @DeleteMapping("/{labelSlug}")
    public ApiResponse<MessageResponse> detachLabel(@PathVariable String namespace,
                                                    @PathVariable String slug,
                                                    @PathVariable @Parameter(schema = @Schema(ref = "#/components/schemas/PluginLabelSlug")) String labelSlug,
                                                    @RequestAttribute("userId") String userId,
                                                    @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                    HttpServletRequest httpRequest) {
        return ok("response.success.deleted",
                pluginLabelAppService.detachLabel(
                        namespace,
                        slug,
                        labelSlug,
                        userId,
                        userNsRoles != null ? userNsRoles : Map.of(),
                        AuditRequestContext.from(httpRequest)
                ));
    }
}
