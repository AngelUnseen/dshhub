package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.skill.SkillTag;
import com.iflytek.dshhub.domain.skill.service.SkillTagService;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.MessageResponse;
import com.iflytek.dshhub.dto.TagRequest;
import com.iflytek.dshhub.dto.TagResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 技能版本标签管理控制器。
 */
@RestController
@RequestMapping({
        "/api/v1/skills/{namespace}/{slug}/tags",
        "/api/web/skills/{namespace}/{slug}/tags"
})
public class SkillTagController extends BaseApiController {

    private final SkillTagService skillTagService;

    /**
     * 创建技能版本标签管理控制器。
     */
    public SkillTagController(SkillTagService skillTagService,
                              ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.skillTagService = skillTagService;
    }

    /**
     * 列出版本标签。
     */
    @GetMapping
    public ApiResponse<List<TagResponse>> listTags(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {

        List<SkillTag> tags = skillTagService.listTags(
                namespace,
                slug,
                userId,
                userNsRoles != null ? userNsRoles : Map.of()
        );

        List<TagResponse> response = tags.stream()
                .map(TagResponse::from)
                .collect(Collectors.toList());

        return ok("response.success.read", response);
    }

    /**
     * 创建或移动版本标签。
     */
    @PutMapping("/{tagName}")
    public ApiResponse<TagResponse> createOrMoveTag(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String tagName,
            @Valid @RequestBody TagRequest request,
            @RequestAttribute("userId") String userId) {

        SkillTag tag = skillTagService.createOrMoveTag(
                namespace,
                slug,
                tagName,
                request.targetVersion(),
                userId
        );

        return ok("response.success.updated", TagResponse.from(tag));
    }

    /**
     * 删除版本标签。
     */
    @DeleteMapping("/{tagName}")
    public ApiResponse<MessageResponse> deleteTag(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String tagName,
            @RequestAttribute("userId") String userId) {

        skillTagService.deleteTag(namespace, slug, tagName, userId);

        return ok("response.success.deleted", new MessageResponse("Tag deleted"));
    }
}
