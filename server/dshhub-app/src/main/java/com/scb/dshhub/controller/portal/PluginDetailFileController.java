package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.dto.PluginStagedFileBinaryMetaResponse;
import com.scb.dshhub.dto.PluginStagedFileListingResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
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

/** Files for a version already authorized by the ordinary plugin detail read policy. */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginDetailFileController {
    private static final MediaType TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);
    private final PluginQueryService query;
    private final ReviewPluginDetailAppService files;

    public PluginDetailFileController(PluginQueryService query, ReviewPluginDetailAppService files) {
        this.query = query;
        this.files = files;
    }

    @GetMapping("/{namespace}/{slug}/versions/{version}/files")
    @RateLimit(category = "plugin-file-browse", authenticated = 60, anonymous = 30)
    public ResponseEntity<PluginStagedFileListingResponse> listing(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request) {
        PluginVersion row = readable(namespace, slug, version, userId, roles, principal);
        var listing = files.listAuthorizedVersion(row, userId, AuditRequestContext.from(request));
        var limits = listing.limits();
        var entries = listing.entries().stream().map(entry -> new PluginStagedFileListingResponse.Entry(
                entry.path(), entry.size(), entry.binary(), entry.sensitive())).toList();
        var response = new PluginStagedFileListingResponse(listing.sha512(), listing.fingerprint(),
                listing.indexedAt(),
                listing.entryCount(), listing.totalBytes(), new PluginStagedFileListingResponse.Limits(
                limits.maxEntries(), limits.maxUncompressedBytes(), limits.maxEntryBytes(),
                limits.maxTextBytes(), limits.maxRatio()), entries);
        return ResponseEntity.ok().headers(headers()).body(response);
    }

    @GetMapping("/{namespace}/{slug}/versions/{version}/files/content")
    @RateLimit(category = "plugin-file-browse", authenticated = 120, anonymous = 60)
    public ResponseEntity<?> content(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestParam("path") String path,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request) {
        PluginVersion row = readable(namespace, slug, version, userId, roles, principal);
        var payload = files.readAuthorizedVersionText(row, path, userId, AuditRequestContext.from(request));
        if (payload.binary() || payload.bytes() == null) {
            return ResponseEntity.ok().headers(headers()).body(new PluginStagedFileBinaryMetaResponse(
                    true, payload.detectedType(), payload.entry().path(), payload.entry().size(),
                    payload.entry().sensitive()));
        }
        return ResponseEntity.ok().headers(headers()).contentType(TEXT).body(payload.bytes());
    }

    @GetMapping("/{namespace}/{slug}/versions/{version}/files/download")
    @RateLimit(category = "plugin-file-browse", authenticated = 10, anonymous = 5)
    public ResponseEntity<byte[]> download(
            @PathVariable String namespace, @PathVariable String slug, @PathVariable String version,
            @RequestParam("path") String path,
            @RequestAttribute(value = "userId", required = false) String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request) {
        PluginVersion row = readable(namespace, slug, version, userId, roles, principal);
        var payload = files.downloadAuthorizedVersionFile(row, path, userId, AuditRequestContext.from(request));
        String name = path.substring(path.lastIndexOf('/') + 1);
        return ResponseEntity.ok().headers(headers()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''"
                        + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"))
                .body(payload.bytes());
    }

    private PluginVersion readable(String namespace, String slug, String version, String userId,
            Map<Long, NamespaceRole> roles, PlatformPrincipal principal) {
        Set<String> platformRoles = principal == null || principal.platformRoles() == null
                ? Set.of() : principal.platformRoles();
        return query.readableFileVersion(namespace, slug, version, userId,
                roles == null ? Map.of() : roles, platformRoles);
    }

    private static HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl("no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        return headers;
    }
}
