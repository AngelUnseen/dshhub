package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPreviewResponse;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginPackageCommand;
import com.scb.dshhub.service.plugin.PluginPackageIntakeService;
import com.scb.dshhub.service.plugin.PluginPublishAppService;
import com.scb.dshhub.service.plugin.PluginPublishCommand;
import com.scb.dshhub.service.plugin.PluginSubmitAccepted;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 插件发布控制器：预检（preview，纯解析）与受理（publish，一次请求写全）两个端点。
 *
 * <p>与技能侧一致：<b>预检不保存任何东西</b>，它只是把「这个包是什么」提前告诉用户；
 * 发布请求重新携带字节，服务端重新解析后再落库落对象。因此没有可撤销的中间物，
 * 也不需要「凭据归属 / 过期 / 引用」这一组校验。
 *
 * <p>只有这一个控制器。刻意不拆成「预览控制器 + 发布控制器」：两段的错误码族、限流口径、
 * 身份口径完全共享，拆开只会让同一份语义出现两处声明。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginPublishController extends BaseApiController {

    private final PluginPackageIntakeService intake;
    private final PluginPublishAppService publishService;

    /**
     * 创建插件发布控制器。
     */
    public PluginPublishController(PluginPackageIntakeService intake,
                                   PluginPublishAppService publishService,
                                   ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.intake = intake;
        this.publishService = publishService;
    }

    /**
     * 预检：解析一个压缩包或一个仓库地址，回包坐标、指纹与提示。
     *
     * <p>两类来源共用同一个 multipart 端点，差异只在 {@code sourceType}：
     * {@code zip} 读 {@code package}，{@code git} 读 {@code gitUrl}。
     * 拆成两个端点会让前端多一条分支、限流多一条配置，而它们对用户是同一个动作。
     *
     * <p><b>不带空间参数</b>：预检与空间无关，写权限在 {@code /{namespace}/publish} 才校验。
     */
    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<PluginPreviewResponse> preview(
            @RequestParam("sourceType") String sourceType,
            @RequestPart(value = "package", required = false) MultipartFile packageFile,
            @RequestParam(value = "gitUrl", required = false) String gitUrl,
            @AuthenticationPrincipal PlatformPrincipal principal)
            throws IOException {
        requiredLogin(principal);
        PluginPackageIntakeService.Prepared pkg = intake.prepare(
                toPackageCommand(sourceType, packageFile, gitUrl));
        PluginPreviewResponse.Resolved resolved = pkg.gitCommit() == null ? null
                : new PluginPreviewResponse.Resolved(pkg.gitBranch(), pkg.gitCommit());
        return ok("response.success.read", new PluginPreviewResponse(pkg.sha512(),
                pkg.packageName(), pkg.version(), pkg.source().dbValue(), pkg.entryCount(),
                pkg.uncompressedBytes(), pkg.warnings(), resolved,
                new PluginPreviewResponse.Presentation(pkg.presentation().displayName(),
                        pkg.presentation().shortDescription(), pkg.presentation().overview())));
    }

    /**
     * 受理：一次请求完成解析、建版本与写制品，异步进入扫描。
     *
     * <p>202 而不是 201：这一刻只写入了 {@code DRAFT}，离「上架」还隔着扫描（团队空间还有人工审核）。
     * 把 201 用在这里等于承诺了一个还没有的资源状态。
     */
    @PostMapping(value = "/{namespace}/publish", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ResponseEntity<ApiResponse<PluginSubmissionAcceptedResponse>> publish(
            @PathVariable("namespace") String namespace,
            @RequestParam("sourceType") String sourceType,
            @RequestPart(value = "package", required = false) MultipartFile packageFile,
            @RequestParam(value = "gitUrl", required = false) String gitUrl,
            @RequestParam("visibility") String visibility,
            @RequestParam(value = "confirmWarnings", required = false) List<String> confirmWarnings,
            @RequestParam(value = "displayName", required = false) String displayName,
            @RequestParam(value = "shortDescription", required = false) String shortDescription,
            @RequestParam(value = "overview", required = false) String overview,
            @RequestParam(value = "avatarAction", required = false) String avatarAction,
            @RequestParam(value = "avatarUploadId", required = false) String avatarUploadId,
            @RequestParam(value = "expectedSlug", required = false) String expectedSlug,
            @RequestParam(value = "expectedPackageName", required = false) String expectedPackageName,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            HttpServletRequest httpRequest)
            throws IOException {
        requiredLogin(principal);
        PluginPublishCommand command = new PluginPublishCommand(namespace, sourceType,
                packageFile == null ? null : packageFile.getOriginalFilename(),
                packageFile == null ? null : packageFile.getBytes(), gitUrl, visibility,
                confirmWarnings, displayName, shortDescription, overview,
                parseAvatarAction(avatarAction), avatarUploadId, expectedSlug, expectedPackageName);
        PluginSubmitAccepted accepted = publishService.publish(command, principal.userId(), userNsRoles,
                principal.platformRoles(), principal.tokenCapabilities(),
                AuditRequestContext.from(httpRequest));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(responseFactory().ok("response.success.accepted",
                        new PluginSubmissionAcceptedResponse(accepted.versionId(), accepted.status(),
                                accepted.pollAfterMs(), accepted.guidance())));
    }

    /** 来源解析：只认 {@code zip} / {@code git}，其余一律 400；zip 必须有文件、git 必须有地址。 */
    private static PluginPackageCommand toPackageCommand(String sourceType, MultipartFile packageFile,
                                                         String gitUrl) throws IOException {
        PluginSubmitSource source = PluginPackageCommand.parseSourceType(sourceType);
        if (source == PluginSubmitSource.GIT) {
            if (gitUrl == null || gitUrl.isBlank()) {
                throw new DomainBadRequestException("error.badRequest");
            }
            return PluginPackageCommand.git(gitUrl);
        }
        if (packageFile == null || packageFile.isEmpty()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return PluginPackageCommand.zip(packageFile.getOriginalFilename(), packageFile.getBytes());
    }

    /** 头像动作解析：缺省 {@code KEEP}，非法值一律 400（不猜用户意图）。 */
    private static PluginPublishCommand.AvatarAction parseAvatarAction(String raw) {
        if (raw == null || raw.isBlank()) {
            return PluginPublishCommand.AvatarAction.KEEP;
        }
        for (PluginPublishCommand.AvatarAction candidate
                : PluginPublishCommand.AvatarAction.values()) {
            if (candidate.name().equalsIgnoreCase(raw.trim())) {
                return candidate;
            }
        }
        throw new DomainBadRequestException("error.badRequest");
    }
}
