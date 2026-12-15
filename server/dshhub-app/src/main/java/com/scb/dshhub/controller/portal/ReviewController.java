package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.skill.service.SkillDownloadService;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.ReviewActionRequest;
import com.scb.dshhub.dto.ReviewSkillDetailResponse;
import com.scb.dshhub.dto.ReviewProgressPageResponse;
import com.scb.dshhub.dto.ReviewTaskRequest;
import com.scb.dshhub.dto.ReviewTaskResponse;
import com.scb.dshhub.dto.PluginFileBinaryMetaResponse;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.infra.plugin.archive.PluginFileClassification;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.GovernanceWorkflowAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 发布审核控制器。
 */
@RestController
@RequestMapping({"/api/v1/reviews", "/api/web/reviews"})
public class ReviewController extends BaseApiController {

    private final GovernanceWorkflowAppService governanceWorkflowAppService;

    /**
     * 创建发布审核控制器。
     */
    public ReviewController(GovernanceWorkflowAppService governanceWorkflowAppService,
                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.governanceWorkflowAppService = governanceWorkflowAppService;
    }

    /**
     * 列出可审核范围。
     */
    @GetMapping("/scopes")
    @Operation(summary = "List namespace scopes the caller is authorized to review")
    public ApiResponse<List<com.scb.dshhub.dto.ReviewScopeResponse>> listScopes(
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read", governanceWorkflowAppService.listReviewScopes(userId, userNsRoles));
    }

    /**
     * 提交审核申请。
     */
    @PostMapping
    public ApiResponse<ReviewTaskResponse> submitReview(@RequestBody ReviewTaskRequest request,
                                                        @RequestAttribute("userId") String userId,
                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                        HttpServletRequest httpRequest) {
        return ok(
                "response.success.created",
                governanceWorkflowAppService.submitReview(
                        request.skillVersionId(),
                        userId,
                        userNsRoles,
                        AuditRequestContext.from(httpRequest))
        );
    }

    /**
     * 批准审核申请。
     */
    @PostMapping("/{id}/approve")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Review decision recorded",
            content = @Content(schema = @Schema(implementation = ReviewDecisionResponseSchema.class)))
    public ApiResponse<?> approveReview(@PathVariable Long id,
                                                         @RequestBody(required = false) ReviewActionRequest request,
                                                         @RequestAttribute("userId") String userId,
                                                         @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                         HttpServletRequest httpRequest) {
        String comment = request != null ? request.comment() : null;
        ReviewTaskResponse result = governanceWorkflowAppService.approveReview(
                id, comment, userId, userNsRoles, AuditRequestContext.from(httpRequest));
        if ("PLUGIN_VERSION".equals(result.subjectType())) {
            return ok("response.success.updated", new PluginReviewStatus(result.status()));
        }
        return ok("response.success.updated", result);
    }

    /**
     * 驳回审核申请。
     */
    @PostMapping("/{id}/reject")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Review decision recorded",
            content = @Content(schema = @Schema(implementation = ReviewDecisionResponseSchema.class)))
    public ApiResponse<?> rejectReview(@PathVariable Long id,
                                                        @RequestBody(required = false) ReviewActionRequest request,
                                                        @RequestAttribute("userId") String userId,
                                                        @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                        HttpServletRequest httpRequest) {
        String comment = request != null ? request.comment() : null;
        ReviewTaskResponse result = governanceWorkflowAppService.rejectReview(
                id, comment, userId, userNsRoles, AuditRequestContext.from(httpRequest));
        if ("PLUGIN_VERSION".equals(result.subjectType())) {
            return ok("response.success.updated", new PluginReviewStatus(result.status()));
        }
        return ok("response.success.updated", result);
    }

    public record PluginReviewStatus(String status) {}

    @Schema(description = "Review decision envelope. Plugin version decisions expose only the status in data.")
    private record ReviewDecisionResponseSchema(
            int code, String msg,
            @Schema(anyOf = {ReviewTaskResponse.class, PluginReviewStatus.class}) Object data,
            Instant timestamp, String requestId) {}

    /**
     * 撤回审核申请。
     */
    @PostMapping("/{id}/withdraw")
    public ApiResponse<Void> withdrawReview(@PathVariable Long id,
                                            @RequestAttribute("userId") String userId,
                                            @RequestAttribute(value = "userNsRoles", required = false)
                                            Map<Long, NamespaceRole> userNsRoles,
                                            HttpServletRequest httpRequest) {
        governanceWorkflowAppService.withdrawReviewTask(
                id, userId, userNsRoles, AuditRequestContext.from(httpRequest));
        return ok("response.success.updated", null);
    }

    /**
     * 查询审核任务。
     */
    @GetMapping
    public ApiResponse<PageResponse<ReviewTaskResponse>> listReviews(@RequestParam(defaultValue = "PENDING") String status,
                                                                     @RequestParam(required = false) Long namespaceId,
                                                                     @RequestParam(defaultValue = "") String q,
                                                                     @RequestParam(required = false) String reviewKind,
                                                                     @RequestParam(required = false) String scanVerdict,
                                                                     @RequestParam(defaultValue = "0") int page,
                                                                     @RequestParam(defaultValue = "20") int size,
                                                                     @RequestParam(defaultValue = "DESC") String sortDirection,
                                                                     @RequestAttribute("userId") String userId,
                                                                     @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok(
                "response.success.read",
                governanceWorkflowAppService.listReviewQueue(status, namespaceId, q, reviewKind, scanVerdict, page, size, sortDirection, userId, userNsRoles)
        );
    }

    /**
     * 列出待审核任务。
     */
    @GetMapping("/pending")
    public ApiResponse<PageResponse<ReviewTaskResponse>> listPendingReviews(@RequestParam Long namespaceId,
                                                                            @RequestParam(defaultValue = "0") int page,
                                                                            @RequestParam(defaultValue = "20") int size,
                                                                            @RequestAttribute("userId") String userId,
                                                                            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok(
                "response.success.read",
                governanceWorkflowAppService.listPendingReviews(namespaceId, page, size, userId, userNsRoles)
        );
    }

    /**
     * 列出我的审核申请。
     */
    @GetMapping("/my-submissions")
    public ApiResponse<PageResponse<ReviewTaskResponse>> listMySubmissions(@RequestParam(defaultValue = "0") int page,
                                                                           @RequestParam(defaultValue = "20") int size,
                                                                           @RequestAttribute("userId") String userId) {
        return ok("response.success.read", governanceWorkflowAppService.listMyReviewSubmissions(page, size, userId));
    }

    /**
     * 查询我的审核进度。
     */
    @GetMapping("/my-progress")
    public ApiResponse<ReviewProgressPageResponse> listMyProgress(
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestAttribute("userId") String userId) {
        return ok(
                "response.success.read",
                governanceWorkflowAppService.listMyReviewProgress(subjectType, status, q, page, size, userId)
        );
    }

    /**
     * 列出我的审核尝试记录。
     */
    @GetMapping("/my-progress/{id}/attempts")
    public ApiResponse<List<ReviewTaskResponse>> listMyAttempts(
            @PathVariable Long id,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.read", governanceWorkflowAppService.listMyReviewAttempts(id, userId));
    }

    /**
     * 列出审核任务的尝试记录。
     */
    @GetMapping("/{id}/attempts")
    public ApiResponse<List<ReviewTaskResponse>> listReviewAttempts(
            @PathVariable Long id,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false)
            Map<Long, NamespaceRole> userNsRoles) {
        return ok(
                "response.success.read",
                governanceWorkflowAppService.listReviewAttempts(id, userId, userNsRoles)
        );
    }

    /**
     * 获取审核任务详情。
     */
    @GetMapping("/{id}")
    public ApiResponse<ReviewTaskResponse> getReviewDetail(@PathVariable Long id,
                                                           @RequestAttribute("userId") String userId,
                                                           @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read", governanceWorkflowAppService.getReviewDetail(id, userId, userNsRoles));
    }

    @GetMapping("/{id}/plugin-detail")
    public ApiResponse<ReviewPluginDetailResponse> getReviewPluginDetail(@PathVariable Long id,
                                                                         @RequestAttribute("userId") String userId,
                                                                         @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok("response.success.read", governanceWorkflowAppService.getReviewPluginDetail(id, userId, userNsRoles));
    }

    /**
     * 获取待审技能详情。
     */
    @GetMapping("/{id}/skill-detail")
    public ApiResponse<ReviewSkillDetailResponse> getReviewSkillDetail(@PathVariable Long id,
                                                                       @Parameter(description = "是否包含 README.md/SKILL.md 正文；缺省 true，false 仅返回元数据")
                                                                       @RequestParam(defaultValue = "true") boolean includeDocumentation,
                                                                       @RequestAttribute("userId") String userId,
                                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        return ok(
                "response.success.read",
                includeDocumentation
                        ? governanceWorkflowAppService.getReviewSkillDetail(id, userId, userNsRoles)
                        : governanceWorkflowAppService.getReviewSkillDetail(id, userId, userNsRoles, false)
        );
    }

    /**
     * 获取待审版本的文件内容（技能与插件共用同一出口，与技能侧 {@code /skills/.../file} 同形）。
     *
     * <p>技能返回原始字节流；插件正文在 {@code preview=true} 时按「文本 / 二进制标记」区分，
     * 缺省（下载）返回原始字节。两者都复用同一个 {@code path}/{@code preview} 参数。
     */
    @GetMapping("/{id}/file")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Raw review file content; plugin binary previews return metadata",
            content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<?> getReviewFile(
            @PathVariable Long id,
            @RequestParam("path") String path,
            @Parameter(description = "是否按 256 KiB 上限读取预览；缺省 false 保留完整文件读取")
            @RequestParam(defaultValue = "false") boolean preview,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {

        if (path == null || path.isBlank() || path.contains("..") || path.startsWith("/")) {
            return ResponseEntity.badRequest().build();
        }

        var file = governanceWorkflowAppService.getReviewFile(id, path, userId, userNsRoles, preview);
        if (file.isPlugin()) {
            byte[] bytes = file.pluginBytes();
            if (preview) {
                BinaryVerdict verdict = PluginFileClassification.detect(bytes, path);
                boolean binary = verdict.binary()
                        || "application/octet-stream".equals(verdict.detectedType());
                if (binary) {
                    return ResponseEntity.ok()
                            .headers(pluginFileHeaders())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(new PluginFileBinaryMetaResponse(
                                    true, verdict.detectedType(), path, bytes.length));
                }
                return ResponseEntity.ok()
                        .headers(pluginFileHeaders())
                        .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                        .body(bytes);
            }
            return ResponseEntity.ok()
                    .headers(pluginFileHeaders())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(bytes);
        }

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new InputStreamResource(file.skillContent()));
    }

    private static HttpHeaders pluginFileHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl("no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        return headers;
    }

    /**
     * 下载待审技能版本。
     */
    @GetMapping("/{id}/download")
    public ResponseEntity<InputStreamResource> downloadReviewVersion(@PathVariable Long id,
                                                                     HttpServletRequest request,
                                                                     @RequestAttribute("userId") String userId,
                                                                     @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        SkillDownloadService.DownloadResult result = governanceWorkflowAppService.downloadReviewPackage(
                id,
                userId,
                userNsRoles
        );
        return buildDownloadResponse(request, result);
    }

    /**
     * 构建下载响应。
     */
    private ResponseEntity<InputStreamResource> buildDownloadResponse(HttpServletRequest request, SkillDownloadService.DownloadResult result) {
        if (shouldRedirectToPresignedUrl(request, result.presignedUrl())) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, result.presignedUrl())
                    .build();
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + result.filename() + "\"")
                .contentType(MediaType.parseMediaType(result.contentType()));
        // 插件暂存包的历史行可能没登记字节数；-1 表示未知，不能当成响应头写出去。
        if (result.contentLength() >= 0) {
            builder.contentLength(result.contentLength());
        }
        return builder.body(new InputStreamResource(result.openContent()));
    }

    /**
     * 判断是否可跳转到预签名地址。
     */
    private boolean shouldRedirectToPresignedUrl(HttpServletRequest request, String presignedUrl) {
        if (presignedUrl == null || presignedUrl.isBlank()) {
            return false;
        }
        if (!isSecureRequest(request)) {
            return true;
        }
        try {
            return "https".equalsIgnoreCase(java.net.URI.create(presignedUrl).getScheme());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /**
     * 判断请求是否使用安全协议。
     */
    private boolean isSecureRequest(HttpServletRequest request) {
        String forwardedProto = request.getHeader("X-Forwarded-Proto");
        if (forwardedProto != null && !forwardedProto.isBlank()) {
            return "https".equalsIgnoreCase(forwardedProto);
        }
        return request.isSecure();
    }
}
