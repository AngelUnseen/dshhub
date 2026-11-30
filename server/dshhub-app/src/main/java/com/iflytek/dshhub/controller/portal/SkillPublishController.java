package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.service.SkillPackagePreviewService;
import com.iflytek.dshhub.dto.SkillPackagePreviewResponse;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.controller.support.SkillPackageArchiveExtractor;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.skill.SkillVisibility;
import com.iflytek.dshhub.domain.skill.service.SkillPublishService;
import com.iflytek.dshhub.domain.skill.validation.PackageEntry;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PublishResponse;
import com.iflytek.dshhub.metrics.DSHHubMetrics;
import com.iflytek.dshhub.service.SkillPublishAppService;
import com.iflytek.dshhub.service.AuditRequestContext;
import jakarta.servlet.http.HttpServletRequest;
import com.iflytek.dshhub.ratelimit.RateLimit;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * Upload endpoints for skill packages.
 *
 * <p>The controller is responsible for archive extraction and request shaping,
 * while the domain service owns all publication validation and state changes.
 */
@RestController
@RequestMapping({"/api/v1/skills", "/api/web/skills"})
public class SkillPublishController extends BaseApiController {

    private final SkillPublishAppService skillPublishService;
    private final SkillPackageArchiveExtractor skillPackageArchiveExtractor;
    private final DSHHubMetrics dshHubMetrics;
    private final SkillPackagePreviewService packagePreview;

    @PostMapping(value = "/package-preview", consumes = "multipart/form-data")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<SkillPackagePreviewResponse> previewPackage(
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal PlatformPrincipal principal) throws IOException {
        if (principal == null) {
            throw new DomainForbiddenException("error.auth.required");
        }
        try {
            return ok("response.success.read", packagePreview.preview(
                    skillPackageArchiveExtractor.extractWithWarnings(file).entries()));
        } catch (IllegalArgumentException exception) {
            throw new DomainBadRequestException("error.skill.publish.package.invalid", exception.getMessage());
        }
    }

    public SkillPublishController(SkillPublishAppService skillPublishService,
                                  SkillPackageArchiveExtractor skillPackageArchiveExtractor,
                                  ApiResponseFactory responseFactory,
                                  DSHHubMetrics dshHubMetrics,
                                  SkillPackagePreviewService packagePreview) {
        super(responseFactory);
        this.skillPublishService = skillPublishService;
        this.skillPackageArchiveExtractor = skillPackageArchiveExtractor;
        this.dshHubMetrics = dshHubMetrics;
        this.packagePreview = packagePreview;
    }

    /**
     * Publishes an uploaded package into the target namespace after archive
     * extraction and visibility parsing.
     */
    @PostMapping("/{namespace}/publish")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<PublishResponse> publish(
            @PathVariable String namespace,
            @RequestParam("file") MultipartFile file,
            @RequestParam("visibility") String visibility,
            @RequestParam(value = "confirmWarnings", defaultValue = "false") boolean confirmWarnings,
            @RequestParam(value = "avatarAction", defaultValue = "KEEP") SkillPublishAppService.AvatarAction avatarAction,
            @RequestParam(value = "avatarUploadId", required = false) String avatarUploadId,
            @RequestParam(value = "expectedSlug", required = false) String expectedSlug,
            @RequestParam(value = "displayName", required = false) String displayName,
            @RequestParam(value = "shortDescription", required = false) String shortDescription,
            @RequestParam(value = "overview", required = false) String overview,
            @RequestParam(value = "resetPresentation", defaultValue = "false") boolean resetPresentation,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request) throws IOException {

        SkillVisibility skillVisibility = SkillVisibility.valueOf(visibility.toUpperCase());

        List<PackageEntry> entries;
        List<String> extractionWarnings;
        try {
            SkillPackageArchiveExtractor.ExtractionResult extractionResult =
                    skillPackageArchiveExtractor.extractWithWarnings(file);
            entries = extractionResult.entries();
            extractionWarnings = extractionResult.warnings();
        } catch (IllegalArgumentException e) {
            throw new DomainBadRequestException("error.skill.publish.package.invalid", e.getMessage());
        }

        if (!confirmWarnings && !extractionWarnings.isEmpty()) {
            throw new DomainBadRequestException(
                    "error.skill.publish.precheck.confirmRequired",
                    String.join("\n", extractionWarnings));
        }

        SkillPublishService.PublishResult publishResult = skillPublishService.publish(
                namespace,
                entries,
                principal.userId(),
                skillVisibility,
                principal.platformRoles(),
                confirmWarnings, avatarAction, avatarUploadId, expectedSlug, displayName,
                shortDescription, overview, resetPresentation, AuditRequestContext.from(request),
                principal.tokenCapabilities()
        );

        PublishResponse response = new PublishResponse(
                publishResult.skillId(),
                namespace,
                publishResult.slug(),
                publishResult.version().getVersion(),
                publishResult.version().getStatus().name(),
                publishResult.version().getFileCount(),
                publishResult.version().getTotalSize()
        );
        dshHubMetrics.incrementSkillPublish(namespace, publishResult.version().getStatus().name());

        return ok("response.success.published", response);
    }
}
