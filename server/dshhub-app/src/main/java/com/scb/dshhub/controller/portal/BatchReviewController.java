package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.*;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.BatchReviewAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 批量审核控制器。
 */
@RestController
@RequestMapping({"/api/v1/reviews", "/api/web/reviews"})
public class BatchReviewController extends BaseApiController {
    private final BatchReviewAppService service;

    /**
     * 创建批量审核控制器。
     */
    public BatchReviewController(BatchReviewAppService service, ApiResponseFactory responses) {
        super(responses);
        this.service = service;
    }

    /**
     * 预览批量审核。
     */
    @PostMapping("/batch-preview")
    public ApiResponse<BatchReviewResponse> previewBatchReviews(@Valid @RequestBody BatchReviewRequest request,
            @RequestAttribute("userId") String actor, HttpServletRequest httpRequest) {
        return ok("response.success.read", service.process(request, actor, AuditRequestContext.from(httpRequest), true));
    }

    /**
     * 提交批量审核决定。
     */
    @PostMapping("/batch-decide")
    public ApiResponse<BatchReviewResponse> decideBatchReviews(@Valid @RequestBody BatchReviewRequest request,
            @RequestAttribute("userId") String actor, HttpServletRequest httpRequest) {
        return ok("response.success.updated", service.process(request, actor, AuditRequestContext.from(httpRequest), false));
    }
}
