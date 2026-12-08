package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewSourceType;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPreviewResponse;
import com.scb.dshhub.dto.PluginPublishRequest;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginPreviewCommand;
import com.scb.dshhub.service.plugin.PluginPreviewService;
import com.scb.dshhub.service.plugin.PluginPublishAccessGuard;
import com.scb.dshhub.service.plugin.PluginPublishAppService;
import com.scb.dshhub.service.plugin.PluginPublishCommand;
import com.scb.dshhub.service.plugin.PluginSubmitAccepted;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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

/**
 * 插件发布控制器：预检（preview）与受理（publish）两段式（决策定稿 §二）。
 *
 * <p>只有这一个控制器。刻意不拆成「预览控制器 + 发布控制器」：两段的错误码族、限流口径、
 * 身份口径完全共享，拆开只会让同一份语义出现两处声明。
 *
 * <p>状态与扫描结论都不在这里读：状态读 {@code GET /plugins/{ns}/{slug}}，
 * 扫描结论读 {@code .../versions/{v}/security-scan}。本控制器只负责「产生一次受理」。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginPublishController extends BaseApiController {

    private final PluginPreviewService previewService;
    private final PluginPublishAppService publishService;
    private final PluginPublishAccessGuard accessGuard;

    /**
     * 创建插件发布控制器。
     */
    public PluginPublishController(PluginPreviewService previewService,
                                   PluginPublishAppService publishService,
                                   PluginPublishAccessGuard accessGuard,
                                   ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.previewService = previewService;
        this.publishService = publishService;
        this.accessGuard = accessGuard;
    }

    /**
     * 预检：把一个压缩包或一个仓库地址变成可受理的冻结制品。
     *
     * <p>两类来源共用同一个 multipart 端点，差异只在 {@code sourceType}：
     * {@code zip} 读 {@code package}，{@code git} 读 {@code gitUrl}。
     * 拆成两个端点会让前端多一条分支、限流多一条配置，而它们对用户是同一个动作。
     */
    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<PluginPreviewResponse> preview(
            @RequestParam("namespace") String namespace,
            @RequestParam("sourceType") String sourceType,
            @RequestPart(value = "package", required = false) MultipartFile packageFile,
            @RequestParam(value = "gitUrl", required = false) String gitUrl,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles)
            throws IOException {
        String actorId = requireActor(principal);
        PluginPreviewSourceType type = parseSourceType(sourceType);
        PluginPreviewCommand command = switch (type) {
            case ZIP -> {
                if (packageFile == null || packageFile.isEmpty()) {
                    throw new DomainBadRequestException("error.badRequest");
                }
                yield PluginPreviewCommand.zip(namespace, packageFile.getOriginalFilename(),
                        packageFile.getBytes());
            }
            case GIT -> {
                if (gitUrl == null || gitUrl.isBlank()) {
                    throw new DomainBadRequestException("error.badRequest");
                }
                yield PluginPreviewCommand.git(namespace, gitUrl);
            }
        };
        return ok("response.success.read", previewService.preview(command, actorId, roles));
    }

    /**
     * 受理：把预检行变成一个 {@code DRAFT} 版本，异步进入扫描。
     *
     * <p>202 而不是 201：这一刻只写入了 {@code DRAFT}，离「上架」还隔着扫描（团队空间还有人工审核）。
     * 把 201 用在这里等于承诺了一个还没有的资源状态。
     */
    @PostMapping("/{namespace}/publish")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> publish(
            @PathVariable("namespace") String namespace,
            @RequestBody PluginPublishRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest httpRequest) {
        String actorId = requireActor(principal);
        PluginPublishCommand command = new PluginPublishCommand(namespace, request.fileId(),
                request.visibility(), request.confirmWarnings());
        PluginSubmitAccepted accepted = publishService.publish(command, actorId, roles,
                AuditRequestContext.from(httpRequest));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(responseFactory().ok("response.success.accepted",
                        new PluginSubmissionAcceptedResponse(accepted.versionId(), accepted.status(),
                                accepted.pollAfterMs(), accepted.guidance())));
    }

    /**
     * 撤销一次尚未被引用的预检。
     *
     * <p>存在的理由很具体：用户可能刚传上去一个含密钥的包。等 TTL 过期意味着密钥在对象存储里
     * 多躺一小时；而这里能在下一秒删掉。已被版本引用的预检不可撤销——那时对象已经是某个版本的全部。
     */
    @DeleteMapping("/preview")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<Void> revokePreview(
            @RequestParam("fileId") String fileId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        previewService.revoke(fileId, requireActor(principal));
        return ok("response.success.deleted", null);
    }

    /**
     * 发布能力（原 {@code /submit-capabilities}）。
     *
     * <p>改名而不是新增：它从来描述的就是「能不能发布」，只是旧名字沿用了「提交」这个内部术语。
     */
    @GetMapping("/publish-capabilities")
    public ApiResponse<PluginSubmitCapabilitiesResponse> publishCapabilities(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        requireActor(principal);
        return ok("response.success.read", accessGuard.resolveCapability(roles));
    }

    /** 来源类型解析：只认 {@code zip} / {@code git}，其余一律 400。 */
    private static PluginPreviewSourceType parseSourceType(String raw) {
        try {
            return PluginPreviewCommand.parseSourceType(raw);
        } catch (RuntimeException e) {
            throw new DomainBadRequestException("error.badRequest");
        }
    }
}
