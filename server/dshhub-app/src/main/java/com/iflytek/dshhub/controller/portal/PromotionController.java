package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.dto.PromotionActionRequest;
import com.iflytek.dshhub.dto.PromotionRequestDto;
import com.iflytek.dshhub.dto.PromotionResponseDto;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.GovernanceWorkflowAppService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 跨命名空间提升申请控制器。
 */
@RestController
@RequestMapping({"/api/v1/promotions", "/api/web/promotions"})
public class PromotionController extends BaseApiController {

    private final GovernanceWorkflowAppService governanceWorkflowAppService;

    /**
     * 创建跨命名空间提升申请控制器。
     */
    public PromotionController(GovernanceWorkflowAppService governanceWorkflowAppService,
                               ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.governanceWorkflowAppService = governanceWorkflowAppService;
    }

    /**
     * 提交提升申请。
     */
    @PostMapping
    public ApiResponse<PromotionResponseDto> submitPromotion(@RequestBody PromotionRequestDto request,
                                                             @RequestAttribute("userId") String userId,
                                                             @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                             HttpServletRequest httpRequest) {
        return ok(
                "response.success.created",
                governanceWorkflowAppService.submitPromotion(
                        request.sourceSkillId(),
                        request.sourceVersionId(),
                        request.targetNamespaceId(),
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest))
        );
    }

    /**
     * 批准提升申请。
     */
    @PostMapping("/{id}/approve")
    public ApiResponse<PromotionResponseDto> approvePromotion(@PathVariable Long id,
                                                              @RequestBody(required = false) PromotionActionRequest request,
                                                              @RequestAttribute("userId") String userId,
                                                              HttpServletRequest httpRequest) {
        String comment = request != null ? request.comment() : null;
        return ok(
                "response.success.updated",
                governanceWorkflowAppService.approvePromotion(id, comment, userId, AuditRequestContext.from(httpRequest))
        );
    }

    /**
     * 驳回提升申请。
     */
    @PostMapping("/{id}/reject")
    public ApiResponse<PromotionResponseDto> rejectPromotion(@PathVariable Long id,
                                                             @RequestBody(required = false) PromotionActionRequest request,
                                                             @RequestAttribute("userId") String userId,
                                                             HttpServletRequest httpRequest) {
        String comment = request != null ? request.comment() : null;
        return ok(
                "response.success.updated",
                governanceWorkflowAppService.rejectPromotion(id, comment, userId, AuditRequestContext.from(httpRequest))
        );
    }

    /**
     * 查询提升申请。
     */
    @GetMapping
    public ApiResponse<PageResponse<PromotionResponseDto>> listPromotions(@Parameter(schema = @Schema(allowableValues = {"PENDING", "APPROVED", "REJECTED"}, defaultValue = "PENDING"))
                                                                          @RequestParam(required = false) String status,
                                                                          @RequestParam(defaultValue = "0") int page,
                                                                          @RequestParam(defaultValue = "20") int size,
                                                                          @Parameter(schema = @Schema(allowableValues = {"reviewedAt"}))
                                                                          @RequestParam(required = false) String sortBy,
                                                                          @Parameter(schema = @Schema(allowableValues = {"ASC", "DESC"}, defaultValue = "DESC"))
                                                                          @RequestParam(required = false) String sortDirection,
                                                                          @RequestAttribute("userId") String userId) {
        return ok(
                "response.success.read",
                governanceWorkflowAppService.listPromotions(status, page, size, sortBy, sortDirection, userId)
        );
    }

    /**
     * 列出待审核的提升申请。
     */
    @GetMapping("/pending")
    public ApiResponse<PageResponse<PromotionResponseDto>> listPendingPromotions(@RequestParam(defaultValue = "0") int page,
                                                                                 @RequestParam(defaultValue = "20") int size,
                                                                                 @RequestAttribute("userId") String userId) {
        return ok("response.success.read", governanceWorkflowAppService.listPendingPromotions(page, size, userId));
    }

    /**
     * 获取提升申请详情。
     */
    @GetMapping("/{id}")
    public ApiResponse<PromotionResponseDto> getPromotionDetail(@PathVariable Long id,
                                                                @RequestAttribute("userId") String userId) {
        return ok("response.success.read", governanceWorkflowAppService.getPromotionDetail(id, userId));
    }

    /**
     * 查询来源技能的提升状态。
     */
    @GetMapping("/source/{sourceSkillId}/state")
    public ApiResponse<com.iflytek.dshhub.domain.review.PromotionState> getPromotionSourceState(
            @PathVariable Long sourceSkillId,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read", governanceWorkflowAppService.getPromotionSourceState(
                sourceSkillId, userId, userNsRoles));
    }
}
