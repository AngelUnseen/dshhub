package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginErrorGuidance;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.scb.dshhub.dto.PluginVersionProgressResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginSubmitAccepted;
import com.scb.dshhub.service.plugin.PluginSubmitCommand;
import com.scb.dshhub.service.plugin.PluginSubmitService;
import com.scb.dshhub.service.plugin.PluginVersionProgressService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

/**
 * 插件提交控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginSubmitController extends BaseApiController {

    private final PluginSubmitService submissionService;
    private final PluginVersionProgressService progressService;
    private final ApiResponseFactory responseFactory;

    /**
     * 创建插件提交控制器。
     */
    public PluginSubmitController(PluginSubmitService submissionService,
                                      PluginVersionProgressService progressService,
                                      ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.submissionService = submissionService;
        this.progressService = progressService;
        this.responseFactory = responseFactory;
    }

    @GetMapping("/versions/{versionId}/progress")
    public ApiResponse<PluginVersionProgressResponse> progress(
            @PathVariable Long versionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return ok("response.success.read", progressService.get(versionId, requireActor(principal), roles));
    }

    /**
     * 查询插件提交能力。
     */
    @GetMapping("/submit-capabilities")
    public ApiResponse<PluginSubmitCapabilitiesResponse> submitCapabilities(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        requireActor(principal);
        return ok("response.success.read", submissionService.resolveCapability(roles));
    }

    /**
     * 提交来自软件包仓库或Git仓库的插件。
     */
    @PostMapping(value = "/submissions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> submitJson(
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        String actorId = requireActor(principal);
        rejectLabelFields(body);
        PluginSubmitCommand command = PluginSubmitCommand.json(
                text(body.get("namespace")),
                text(body.get("visibility")),
                text(body.get("sourceType")),
                body);
        PluginSubmitCommand prepared = submissionService.prepare(command, actorId, roles);
        return accepted(submissionService.accept(prepared, actorId, roles, AuditRequestContext.from(request)));
    }

    /**
     * 提交压缩包或目录形式的插件。
     */
    @PostMapping(value = "/submissions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> submitMultipart(
            @RequestParam("namespace") String namespace,
            @RequestParam(value = "visibility", required = false) String visibility,
            @RequestParam("sourceType") String sourceType,
            @RequestPart("package") MultipartFile packageFile,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) throws IOException {
        String actorId = requireActor(principal);
        rejectLabelFields(request.getParameterMap());
        MultipartHttpServletRequest multipart = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        if (multipart != null) {
            rejectLabelFields(multipart.getMultiFileMap());
        }
        PluginSubmitCommand command = PluginSubmitCommand.multipart(namespace, visibility,
                sourceType, packageFile.getOriginalFilename(), packageFile.getBytes());
        PluginSubmitCommand prepared = submissionService.prepare(command, actorId, roles);
        return accepted(submissionService.accept(prepared, actorId, roles, AuditRequestContext.from(request)));
    }

    /**
     * 校验提交中的标签字段。
     */
    private static void rejectLabelFields(Map<String, ?> fields) {
        if (fields.containsKey("category") || fields.containsKey("labels")) {
            throw new DomainBadRequestException("error.badRequest");
        }
    }

    /**
     * 构建提交受理响应。
     */
    private ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> accepted(
            PluginSubmitAccepted result) {
        PluginSubmissionAcceptedResponse payload = new PluginSubmissionAcceptedResponse(
                result.versionId(), result.status(), result.pollAfterMs());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(responseFactory.ok("response.success.accepted", payload));
    }

    /**
     * 获取已登录的提交人标识。
     */
    private String requireActor(PlatformPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        return principal.userId();
    }

    /**
     * 提取文本值。
     */
    private String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

}
