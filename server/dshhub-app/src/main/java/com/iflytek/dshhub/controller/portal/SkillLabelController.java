package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.MessageResponse;
import com.iflytek.dshhub.dto.SkillLabelDto;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SkillLabelAppService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({
        "/api/v1/skills/{namespace}/{slug}/labels",
        "/api/web/skills/{namespace}/{slug}/labels"
})
public class SkillLabelController extends BaseApiController {

    private final SkillLabelAppService skillLabelAppService;

    public SkillLabelController(SkillLabelAppService skillLabelAppService,
                                ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.skillLabelAppService = skillLabelAppService;
    }

    @GetMapping
    public ApiResponse<List<SkillLabelDto>> listLabels(@PathVariable String namespace,
                                                       @PathVariable String slug,
                                                       @RequestAttribute(value = "userId", required = false) String userId,
                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read",
                skillLabelAppService.listSkillLabels(namespace, slug, userId, userNsRoles != null ? userNsRoles : Map.of()));
    }

    @PutMapping("/{labelSlug}")
    public ApiResponse<SkillLabelDto> attachLabel(@PathVariable String namespace,
                                                  @PathVariable String slug,
                                                  @PathVariable String labelSlug,
                                                  @RequestAttribute("userId") String userId,
                                                  @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                  HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                skillLabelAppService.attachLabel(
                        namespace,
                        slug,
                        labelSlug,
                        userId,
                        userNsRoles != null ? userNsRoles : Map.of(),
                        AuditRequestContext.from(httpRequest)
                ));
    }

    @DeleteMapping("/{labelSlug}")
    public ApiResponse<MessageResponse> detachLabel(@PathVariable String namespace,
                                                    @PathVariable String slug,
                                                    @PathVariable String labelSlug,
                                                    @RequestAttribute("userId") String userId,
                                                    @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                    HttpServletRequest httpRequest) {
        return ok("response.success.deleted",
                skillLabelAppService.detachLabel(
                        namespace,
                        slug,
                        labelSlug,
                        userId,
                        userNsRoles != null ? userNsRoles : Map.of(),
                        AuditRequestContext.from(httpRequest)
                ));
    }
}
