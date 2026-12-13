package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.ClientDownloadCatalogueResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.ClientDownloadAppService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public client-download endpoints: the landing dropdown reads the catalogue, the buttons hit
 * the file endpoint. Both are匿名可读 — a visitor who has not signed in must still be able to
 * install the desktop app, so no principal is involved here.
 */
@RestController
@RequestMapping("/api/v1/client-downloads")
public class ClientDownloadController extends BaseApiController {

    private final ClientDownloadAppService clientDownloads;

    public ClientDownloadController(ClientDownloadAppService clientDownloads, ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.clientDownloads = clientDownloads;
    }

    /** Latest package per platform, in display order. */
    @GetMapping
    public ApiResponse<ClientDownloadCatalogueResponse> catalogue() {
        return ok("response.success.read", clientDownloads.catalogue());
    }

    /**
     * Serves the live package. Presigned storage gets a 302 (the browser then talks to the provider
     * directly); local storage streams through this endpoint, which is also the fallback when the
     * provider cannot sign.
     */
    @GetMapping("/{releaseId}/file")
    @RateLimit(category = "download", authenticated = 120, anonymous = 60)
    public ResponseEntity<InputStreamResource> download(@PathVariable long releaseId, HttpServletRequest request) {
        ClientDownloadAppService.ClientDownloadFile file = clientDownloads.openRelease(releaseId);
        if (shouldRedirect(request, file.presignedUrl())) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, file.presignedUrl())
                    .build();
        }
        InputStream content = file.content().get();
        return ResponseEntity.ok()
                .headers(secureHeaders())
                .contentType(parseContentType(file.contentType()))
                .contentLength(file.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(file.fileName()))
                .body(new InputStreamResource(content));
    }

    private static HttpHeaders secureHeaders() {
        HttpHeaders headers = new HttpHeaders();
        // Installers are long-lived artifacts: a day of caching is fine, but they must never be
        // interpreted by the browser (an .exe served as text/html would be a scripting surface).
        headers.setCacheControl("public, max-age=86400");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; sandbox");
        headers.set("Cross-Origin-Resource-Policy", "cross-origin");
        return headers;
    }

    private static MediaType parseContentType(String raw) {
        try {
            return MediaType.parseMediaType(raw);
        } catch (RuntimeException ignored) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static String contentDisposition(String fileName) {
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return "attachment; filename*=UTF-8''" + encoded;
    }

    private static boolean shouldRedirect(HttpServletRequest request, String presignedUrl) {
        if (presignedUrl == null || presignedUrl.isBlank()) {
            return false;
        }
        if (!isSecureRequest(request)) {
            return true;
        }
        try {
            return "https".equalsIgnoreCase(URI.create(presignedUrl).getScheme());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean isSecureRequest(HttpServletRequest request) {
        String forwardedProto = request.getHeader("X-Forwarded-Proto");
        if (forwardedProto != null && !forwardedProto.isBlank()) {
            return "https".equalsIgnoreCase(forwardedProto.trim());
        }
        return request.isSecure();
    }
}
