package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.dto.PluginFileResponse;
import com.scb.dshhub.dto.PluginLifecycleVersionResponse;
import com.scb.dshhub.dto.PluginPresentationResponse;
import com.scb.dshhub.dto.PluginVersionResponse;
import com.scb.dshhub.infra.plugin.archive.PluginFileClassification;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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
 * 插件详情与版本控制器。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginController extends BaseApiController {

    /** 正文类型：Markdown 原文按纯文本下发（与技能侧文件正文同一形态，前端直接 fetchText）。 */
    private static final MediaType TEXT_PLAIN_UTF8 = new MediaType("text", "plain", StandardCharsets.UTF_8);

    private final PluginQueryService pluginQueryService;
    private final PluginLabelAppService pluginLabelAppService;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;

    public PluginController(PluginQueryService pluginQueryService,
                            PluginLabelAppService pluginLabelAppService,
                            PluginPublicUrlBuilder pluginPublicUrlBuilder,
                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.pluginQueryService = pluginQueryService;
        this.pluginLabelAppService = pluginLabelAppService;
        this.pluginPublicUrlBuilder = pluginPublicUrlBuilder;
    }

    /**
     * 获取插件详情
     */
    @GetMapping("/{namespace}/{slug}")
    public ApiResponse<PluginDetailResponse> getPluginDetail(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        Map<Long, NamespaceRole> namespaceRoles = userNsRoles != null ? userNsRoles : Map.of();
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();

        PluginQueryService.PluginDetailDTO detail = pluginQueryService.getPluginDetail(
                namespace, slug, userId, namespaceRoles, platformRoles);

        PluginDetailResponse response = new PluginDetailResponse(
                detail.id(),
                detail.slug(),
                detail.displayName(),
                detail.ownerId(),
                detail.ownerDisplayName(),
                detail.summary(),
                detail.visibility(),
                detail.status(),
                detail.promptCopyCount(),
                detail.hidden(),
                namespace,
                pluginLabelAppService.listPluginLabelsByPluginId(detail.id()),
                detail.canManageLifecycle(),
                toLifecycleVersion(detail.headlineVersion(), false),
                toLifecycleVersion(detail.publishedVersion(), false),
                toLifecycleVersion(detail.ownerPreviewVersion(), true),
                detail.ownerPreviewReviewComment(),
                detail.resolutionMode(),
                pluginQueryService.avatarUrl(detail.activeAvatarId()),
                detail.ownerReadOnly(),
                detail.packageName(),
                detail.npmRegistry(),
                detail.gitUrl(),
                detail.gitCommit(),
                detail.manualInstallCommand(),
                pluginPublicUrlBuilder.detailUrl(namespace, detail.slug()));
        return ok("response.success.read", response);
    }

    /**
     * 读取指定版本冻结的展示覆盖（自定义简介 / 概览）。
     *
     * <p>发布页「更新插件」时用它回填上一个已上架版本的自定义内容：新包只提供包内建议，
     * 作者先前写过的简介与概览不能因为换包就丢失。权限与 {@code /file} 同一套闸门——
     * 能读 README 的人才能读这份覆盖。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/presentation")
    public ApiResponse<PluginPresentationResponse> presentation(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", pluginQueryService.readPluginPresentation(namespace, slug, version, userId,
                roles == null ? Map.of() : roles, principal == null || principal.platformRoles() == null ? Set.of() : principal.platformRoles()));
    }

    /** Detail display uses the effective frozen overview; publication editing uses /presentation. */
    @GetMapping("/{namespace}/{slug}/versions/{version}/overview")
    public ApiResponse<PluginPresentationResponse> overview(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", pluginQueryService.readPluginDetailOverview(namespace, slug, version, userId,
                roles == null ? Map.of() : roles,
                principal == null || principal.platformRoles() == null ? Set.of() : principal.platformRoles()));
    }

    /**
     * 读取指定版本包内单个文件（与技能侧 {@code /skills/{ns}/{slug}/versions/{version}/file?path=} 同形）。
     *
     * <p>文本返回 {@code text/plain}，二进制返回 {@code application/octet-stream} 原始字节；
     * 预览与单文件下载共用本端点（不再有单独的 {@code /files/content}、{@code /files/download}）。
     * 包根 README 不存在时回 204（详情页概述按空态渲染），其余路径缺失按 400 文件不存在返回（与技能侧同口径）。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/file")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Raw package file content; text is UTF-8 and binary files are returned as bytes",
            content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<?> getPluginFile(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String version,
            @RequestParam("path") String path,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        PluginVersion row = readableFileVersion(namespace, slug, version, userId, userNsRoles, principal);
        try {
            byte[] bytes = pluginQueryService.getFileContentByVersionId(row.getId(), path);
            BinaryVerdict verdict = PluginFileClassification.detect(bytes, path);
            boolean binary = verdict.binary() || "application/octet-stream".equals(verdict.detectedType());
            return ResponseEntity.ok()
                    .headers(fileHeaders())
                    .contentType(binary ? MediaType.APPLICATION_OCTET_STREAM : TEXT_PLAIN_UTF8)
                    .body(bytes);
        } catch (DomainBadRequestException missing) {
            if ("PLUGIN_FILE_NOT_FOUND".equals(missing.errorCode()) && isReadmePath(path)) {
                return ResponseEntity.noContent().build();
            }
            throw missing;
        }
    }

    /**
     * 列出指定版本的包内文件清单（与技能侧 {@code SkillController#listFiles} 同位同形）。
     *
     * <p>响应为 {@code ApiResponse<List<PluginFileResponse>>}；条目与技能侧
     * {@link com.scb.dshhub.dto.SkillFileResponse} 字段对齐，仅额外带 {@code binary}。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/files")
    @RateLimit(category = "plugin-file-browse", authenticated = 60, anonymous = 30)
    public ResponseEntity<ApiResponse<List<PluginFileResponse>>> listFiles(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        PluginVersion row = readableFileVersion(namespace, slug, version, userId, roles, principal);
        List<PluginFileResponse> files = pluginQueryService.listFiles(row).stream()
                .map(PluginController::toFileResponse)
                .toList();
        return ResponseEntity.ok().headers(fileHeaders()).body(ok("response.success.read", files));
    }

    private static PluginFileResponse toFileResponse(PluginFile file) {
        BinaryVerdict verdict = PluginFileClassification.detect(null, file.getFilePath());
        String contentType = file.getContentType() == null || file.getContentType().isBlank()
                ? verdict.detectedType() : file.getContentType();
        long size = file.getFileSize() == null ? 0L : file.getFileSize();
        return new PluginFileResponse(file.getId(), file.getFilePath(), size, contentType,
                file.getSha256(), verdict.binary());
    }

    private static boolean isReadmePath(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String normalized = path.strip();
        if (normalized.indexOf('/') >= 0 || normalized.indexOf('\\') >= 0) {
            return false;
        }
        return PackageEntries.readmeCandidates().stream()
                .anyMatch(name -> name.equalsIgnoreCase(normalized));
    }

    private PluginVersion readableFileVersion(String namespace, String slug, String version, String userId,
                                              Map<Long, NamespaceRole> roles, PlatformPrincipal principal) {
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        return pluginQueryService.readableFileVersion(namespace, slug, version, userId,
                roles == null ? Map.of() : roles, platformRoles);
    }

    private static HttpHeaders fileHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl("no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        return headers;
    }

    /**
     * 列出可见版本
     */
    @GetMapping("/{namespace}/{slug}/versions")
    public ApiResponse<PageResponse<PluginVersionResponse>> listVersions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {
        Page<PluginVersion> versions = pluginQueryService.listVersions(
                namespace, slug, userId, userNsRoles, PageRequest.of(page, size));
        Map<Long, String> sourceTypes = pluginQueryService.versionSourceTypes(versions.getContent());
        PageResponse<PluginVersionResponse> response = PageResponse.from(versions.map(version ->
                toVersionResponse(version, sourceTypes.get(version.getId()))));
        return ok("response.success.read", response);
    }

    /** 版本行投影：领域对象 → API 契约只发生在控制器，与技能侧同一分工。 */
    private static PluginVersionResponse toVersionResponse(PluginVersion version, String sourceType) {
        return new PluginVersionResponse(
                version.getId(),
                version.getVersion(),
                version.getStatus().name(),
                version.getChangelog(),
                version.getPublishedAt(),
                version.getTarballSizeBytes(),
                version.getFileCount(),
                version.getEnginesDsh() == null || version.getEnginesDsh().isBlank()
                        ? null : version.getEnginesDsh(),
                sourceType);
    }

    /**
     * 转换版本生命周期响应。
     *
     * <p>{@code ownerView} 决定是否下发发布失败信息：这些字段此前只由 owner-only 的
     * progress 端点提供，删掉那个端点后并入详情，口径不能跟着变成公开。
     *
     * <p>领域投影 {@code VersionProjection} → API 契约的这一步只发生在控制器：查询服务返回的
     * 详情投影承载领域类型，不预先摊平成响应快照。与技能侧
     * {@code SkillController#toLifecycleVersion} 同一分工。
     */
    private PluginLifecycleVersionResponse toLifecycleVersion(
            PluginLifecycleProjectionService.VersionProjection projection, boolean ownerView) {
        if (projection == null) {
            return null;
        }
        if (!ownerView) {
            return PluginLifecycleVersionResponse.publicView(projection.id(), projection.version(),
                    projection.status(), projection.displayName(), projection.summary());
        }
        return new PluginLifecycleVersionResponse(projection.id(), projection.version(),
                projection.status(), projection.displayName(), projection.summary(),
                projection.publishAttempt(), projection.publishError());
    }
}
