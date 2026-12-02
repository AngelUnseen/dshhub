package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import com.iflytek.dshhub.domain.plugin.StagedFileListing;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginStagedFileBinaryMetaResponse;
import com.iflytek.dshhub.dto.PluginStagedFileListingResponse;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.plugin.PluginStagedFileService;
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
 * 审核页包内文件浏览的三个只读端点（design §7.2 / §7.6，tasks.md T12）。
 *
 * <p>独立成类而不是塞进 {@code PluginSubmissionController}：这一组端点的响应头三件套
 * （{@code nosniff} + {@code CSP default-src 'none'; sandbox} + {@code no-store}）、审计与限流
 * 都与提交轮询完全不同（§7.2）。
 *
 * <p>控制器只做四件事：提取可信身份、执行清单/内容/下载调用、统一附加安全响应头、
 * 返回结果。所有校验（开关、权限、一致性、上限、审计 fail-closed）都在
 * {@link PluginStagedFileService}；控制器<b>不手写错误体</b>（design §7.4.1 硬规则 1）。
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginSubmissionFileController extends BaseApiController {

    /** content 端点写死的 Content-Type：绝不返回 text/html、svg、javascript 等可渲染类型（S2）。 */
    private static final MediaType TEXT_PLAIN_UTF8 = new MediaType("text", "plain", StandardCharsets.UTF_8);
    private static final MediaType OCTET_STREAM = MediaType.APPLICATION_OCTET_STREAM;

    private final PluginStagedFileService stagedFiles;

    public PluginSubmissionFileController(PluginStagedFileService stagedFiles,
                                          ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.stagedFiles = stagedFiles;
    }

    /** 完整扁平清单；不接受 {@code dir}/{@code path} 参数，一次返回全部条目。 */
    @GetMapping("/submissions/{submissionId}/files")
    @RateLimit(category = "plugin-file-browse", authenticated = 60, anonymous = 0)
    public ResponseEntity<PluginStagedFileListingResponse> listing(
            @PathVariable Long submissionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        PluginStagedFileService.Actor actor = requireActor(principal, roles, request);
        return ResponseEntity.ok()
                .headers(securityHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .body(toListingResponse(stagedFiles.list(submissionId, actor)));
    }

    /** 单文件内容：文本 {@code text/plain; charset=utf-8}，二进制返回 200 + 元信息 JSON。 */
    @GetMapping("/submissions/{submissionId}/files/content")
    @RateLimit(category = "plugin-file-browse", authenticated = 120, anonymous = 0)
    public ResponseEntity<?> content(
            @PathVariable Long submissionId,
            @RequestParam("path") String path,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        PluginStagedFileService.Actor actor = requireActor(principal, roles, request);
        PluginStagedFileService.StagedFilePayload payload = stagedFiles.readText(submissionId, path, actor);
        if (payload.binary() || payload.bytes() == null) {
            PluginStagedFileBinaryMetaResponse meta = new PluginStagedFileBinaryMetaResponse(
                    true, payload.detectedType(), payload.entry().path(),
                    payload.entry().size(), payload.entry().sensitive());
            return ResponseEntity.ok()
                    .headers(securityHeaders())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(meta);
        }
        // S2：无论扩展名是什么（evil.html/svg/js），一律 text/plain + 逐字节原始文本。
        return ResponseEntity.ok()
                .headers(securityHeaders())
                .contentType(TEXT_PLAIN_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename*=UTF-8''" + encodedFileName(payload.entry().path()))
                .body(payload.bytes());
    }

    /** 单文件字节下载：application/octet-stream + attachment + nosniff（S3）。 */
    @GetMapping("/submissions/{submissionId}/files/download")
    @RateLimit(category = "plugin-file-browse", authenticated = 10, anonymous = 0)
    public ResponseEntity<byte[]> download(
            @PathVariable Long submissionId,
            @RequestParam("path") String path,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        PluginStagedFileService.Actor actor = requireActor(principal, roles, request);
        PluginStagedFileService.StagedFilePayload payload = stagedFiles.openDownload(submissionId, path, actor);
        return ResponseEntity.ok()
                .headers(securityHeaders())
                .contentType(OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename*=UTF-8''" + encodedFileName(payload.entry().path()))
                .body(payload.bytes());
    }

    /**
     * 响应头三件套（S1）：nosniff + CSP sandbox + no-store；外加 same-origin 资源隔离。
     */
    private static HttpHeaders securityHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
        headers.setCacheControl("no-store");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        return headers;
    }

    private PluginStagedFileService.Actor requireActor(PlatformPrincipal principal,
                                                       Map<Long, NamespaceRole> roles,
                                                       HttpServletRequest request) {
        // 未登录：统一 401 PLUGIN_AUTH_UNAUTHENTICATED（与提交入口同一口径）。
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        return new PluginStagedFileService.Actor(principal.userId(), roles,
                AuditRequestContext.from(request));
    }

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

    private static String encodedFileName(String path) {
        int lastSlash = path.lastIndexOf('/');
        String name = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
