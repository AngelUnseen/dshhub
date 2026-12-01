package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.iflytek.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginSubmissionAccepted;
import com.iflytek.dshhub.service.plugin.PluginSubmissionCommand;
import com.iflytek.dshhub.service.plugin.PluginSubmissionService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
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
 * 插件提交受理入口（design §4.1 / §7.2）。**本端点是唯一受理入口**。
 *
 * <p>控制器只做三件事：取可信身份与请求追踪 id、把 HTTP 载荷翻译成命令、返回 202。
 * 所有校验与状态变化都在 app service 与 domain 里；控制器<b>不手写错误体</b>（design §7.4.1 硬规则 1），
 * 一律抛结构化异常交给统一处理器。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginSubmissionController extends BaseApiController {

    private final PluginSubmissionService submissionService;
    private final ApiResponseFactory responseFactory;

    public PluginSubmissionController(PluginSubmissionService submissionService,
                                      ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.submissionService = submissionService;
        this.responseFactory = responseFactory;
    }

    /**
     * 提交入口可用性的唯一判定来源（design §7.2，tasks.md T04）。
     *
     * <p>控制器只转发：判定规则在 {@code PluginSubmitCapabilityRules}，配置读取与空间枚举在
     * {@code PluginSubmissionService.resolveCapability}，错误体由统一异常处理器渲染。
     * 三处入口（{@code /plugins}、{@code /dashboard/plugins}、命名空间插件 tab）与提交页的
     * 空间选择器都读这一个接口，前端不得自建分期常量。
     */
    @GetMapping("/submit-capabilities")
    public ApiResponse<PluginSubmitCapabilitiesResponse> submitCapabilities(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        // 未登录：抛结构化异常 → 401 + PLUGIN_AUTH_UNAUTHENTICATED（与 POST 同一口径）。
        requireActor(principal);
        return ok("response.success.read", submissionService.resolveCapability(roles));
    }

    /** npm / git 来源（JSON）：只有包名或仓库地址一个输入。 */
    @PostMapping(value = "/submissions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> submitJson(
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        String actorId = requireActor(principal);
        rejectLabelFields(body);
        PluginSubmissionCommand command = PluginSubmissionCommand.json(
                text(body.get("namespace")),
                text(body.get("visibility")),
                text(body.get("sourceType")),
                body);
        return accepted(submissionService.accept(command, actorId, roles, AuditRequestContext.from(request)));
    }

    /** zip / folder 来源（multipart）：{@code visibility} 同样必带。 */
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
        PluginSubmissionCommand command = PluginSubmissionCommand.multipart(namespace, visibility,
                sourceType, packageFile.getOriginalFilename(), packageFile.getBytes());
        return accepted(submissionService.accept(command, actorId, roles, AuditRequestContext.from(request)));
    }

    private static void rejectLabelFields(Map<String, ?> fields) {
        if (fields.containsKey("category") || fields.containsKey("labels")) {
            throw new DomainBadRequestException("error.badRequest");
        }
    }

    private ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> accepted(
            PluginSubmissionAccepted result) {
        PluginSubmissionAcceptedResponse payload = new PluginSubmissionAcceptedResponse(
                result.submissionId(), result.status(), result.pollAfterMs());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(responseFactory.ok("response.success.accepted", payload));
    }

    private String requireActor(PlatformPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        return principal.userId();
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

}
