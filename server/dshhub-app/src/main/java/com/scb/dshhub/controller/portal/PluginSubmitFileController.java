package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginErrorGuidance;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginStagedFileBinaryMetaResponse;
import com.scb.dshhub.dto.PluginStagedFileListingResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 待审插件文件浏览与下载控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginSubmitFileController extends BaseApiController {

    private static final MediaType TEXT_PLAIN_UTF8 = new MediaType("text", "plain", StandardCharsets.UTF_8);
    private static final MediaType OCTET_STREAM = MediaType.APPLICATION_OCTET_STREAM;

    private final ReviewPluginDetailAppService pluginReviewDetails;

    /**
     * 创建待审插件文件浏览与下载控制器。
     */
    public PluginSubmitFileController(ReviewPluginDetailAppService pluginReviewDetails,
                                          ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginReviewDetails = pluginReviewDetails;
    }

    /**
     * 获取待审插件文件清单。
     */
    @GetMapping("/submissions/{submissionId}/files")
    @RateLimit(category = "plugin-file-browse", authenticated = 60, anonymous = 0)
    public ResponseEntity<PluginStagedFileListingResponse> listing(
            @PathVariable Long submissionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        ReviewPluginDetailAppService.Actor actor = requireActor(principal, roles, request);
        return ResponseEntity.ok()
                .headers(securityHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .body(toListingResponse(pluginReviewDetails.list(submissionId, actor)));
    }

    /**
     * 获取待审插件文件内容。
     */
    @GetMapping("/submissions/{submissionId}/files/content")
    @RateLimit(category = "plugin-file-browse", authenticated = 120, anonymous = 0)
    public ResponseEntity<?> content(
            @PathVariable Long submissionId,
            @RequestParam("path") String path,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        ReviewPluginDetailAppService.Actor actor = requireActor(principal, roles, request);
        ReviewPluginDetailAppService.StagedFilePayload payload = pluginReviewDetails.readText(submissionId, path, actor);
        if (payload.binary() || payload.bytes() == null) {
            PluginStagedFileBinaryMetaResponse meta = new PluginStagedFileBinaryMetaResponse(
                    true, payload.detectedType(), payload.entry().path(),
                    payload.entry().size(), payload.entry().sensitive());
            return ResponseEntity.ok()
                    .headers(securityHeaders())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(meta);
        }
        return ResponseEntity.ok()
                .headers(securityHeaders())
                .contentType(TEXT_PLAIN_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename*=UTF-8''" + encodedFileName(payload.entry().path()))
                .body(payload.bytes());
    }

    /**
     * 下载待审插件文件。
     */
    @GetMapping("/submissions/{submissionId}/files/download")
    @RateLimit(category = "plugin-file-browse", authenticated = 10, anonymous = 0)
    public ResponseEntity<byte[]> download(
            @PathVariable Long submissionId,
            @RequestParam("path") String path,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        ReviewPluginDetailAppService.Actor actor = requireActor(principal, roles, request);
        ReviewPluginDetailAppService.StagedFilePayload payload = pluginReviewDetails.openDownload(submissionId, path, actor);
        return ResponseEntity.ok()
                .headers(securityHeaders())
                .contentType(OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename*=UTF-8''" + encodedFileName(payload.entry().path()))
                .body(payload.bytes());
    }

    /**
     * 构建文件响应的安全头。
     */
    private static HttpHeaders securityHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
        headers.setCacheControl("no-store");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        return headers;
    }

    /**
     * 获取文件访问者身份。
     */
    private ReviewPluginDetailAppService.Actor requireActor(PlatformPrincipal principal,
                                                       Map<Long, NamespaceRole> roles,
                                                       HttpServletRequest request) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        return new ReviewPluginDetailAppService.Actor(principal.userId(), roles,
                AuditRequestContext.from(request));
    }

    /**
     * 转换文件清单响应。
     */
    private static PluginStagedFileListingResponse toListingResponse(StagedFileListing listing) {
        var limits = listing.limits();
        List<PluginStagedFileListingResponse.Entry> entries = listing.entries().stream()
                .map(entry -> new PluginStagedFileListingResponse.Entry(
                        entry.path(), entry.size(), entry.binary(), entry.sensitive()))
                .toList();
        PluginStagedFileListingResponse.Limits limitsResponse = limits == null ? null
                : new PluginStagedFileListingResponse.Limits(limits.maxEntries(),
                        limits.maxUncompressedBytes(), limits.maxEntryBytes(),
                        limits.maxTextBytes(), limits.maxRatio());
        return new PluginStagedFileListingResponse(listing.sha512(), listing.indexedAt(),
                listing.entryCount(), listing.totalBytes(), limitsResponse, entries);
    }

    /**
     * 编码下载文件名。
     */
    private static String encodedFileName(String path) {
        int lastSlash = path.lastIndexOf('/');
        String name = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
