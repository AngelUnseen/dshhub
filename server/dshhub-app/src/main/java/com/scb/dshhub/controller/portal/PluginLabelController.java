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
