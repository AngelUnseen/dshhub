package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginPackagePreviewResponse;
import com.scb.dshhub.dto.PluginSubmissionAcceptedResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.controller.support.PluginPackageArchiveExtractor;
import com.scb.dshhub.service.plugin.PluginPackagePreviewService;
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

/** 插件包预览与发布控制器。 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginPublishController extends BaseApiController {

    private final PluginPublishAppService pluginPublishService;
    private final PluginPackageArchiveExtractor pluginPackageArchiveExtractor;
    private final PluginPackagePreviewService packagePreview;
    private final com.scb.dshhub.config.PluginBuildProperties buildProperties;

    public PluginPublishController(PluginPublishAppService pluginPublishService,
                                   PluginPackageArchiveExtractor pluginPackageArchiveExtractor,
                                   ApiResponseFactory responseFactory,
                                   PluginPackagePreviewService packagePreview,
                                   com.scb.dshhub.config.PluginBuildProperties buildProperties) {
        super(responseFactory);
        this.pluginPublishService = pluginPublishService;
        this.pluginPackageArchiveExtractor = pluginPackageArchiveExtractor;
        this.packagePreview = packagePreview;
        this.buildProperties = buildProperties;
    }

    /** 预览插件包：ZIP 读上传文件，Git 读仓库默认分支，两条来源共用同一个出口。 */
    @PostMapping(value = "/package-preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<PluginPackagePreviewResponse> previewPackage(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "gitUrl", required = false) String gitUrl,
            @AuthenticationPrincipal PlatformPrincipal principal) throws IOException {
        requiredLogin(principal);
        try {
            return ok("response.success.read", packagePreview.preview(
                    pluginPackageArchiveExtractor.extract(file, gitUrl).entries(),
                    buildProperties.isEnabled()));
        } catch (IllegalArgumentException exception) {
            throw new DomainBadRequestException("error.plugin.publish.package.invalid", exception.getMessage());
        }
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
        PluginSubmitAccepted accepted = pluginPublishService.publish(command, principal.userId(), userNsRoles,
                principal.platformRoles(), principal.tokenCapabilities(),
                AuditRequestContext.from(httpRequest));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(responseFactory().ok("response.success.accepted",
                        new PluginSubmissionAcceptedResponse(accepted.versionId(), accepted.status(),
                                accepted.pollAfterMs(), accepted.guidance())));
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
