package com.scb.dshhub.controller.admin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.AdminClientDownloadsResponse;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.ClientPlatformCreateRequest;
import com.scb.dshhub.dto.ClientPlatformMoveRequest;
import com.scb.dshhub.dto.ClientPlatformResponse;
import com.scb.dshhub.dto.ClientPlatformUpdateRequest;
import com.scb.dshhub.dto.ClientReleaseMutationResponse;
import com.scb.dshhub.dto.ClientReleasePublicationRequest;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.ClientDownloadAppService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Backstage management for the DSH client download catalogue.
 *
 * <p>Reachable only from the avatar menu (the page is registered as SUPER_ADMIN-only on the
 * front end as well), so every method repeats the role check instead of trusting the UI.
 */
@RestController
@RequestMapping("/api/v1/admin/client-downloads")
public class AdminClientDownloadController extends BaseApiController {

    private final ClientDownloadAppService clientDownloads;

    public AdminClientDownloadController(ClientDownloadAppService clientDownloads,
                                         ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.clientDownloads = clientDownloads;
    }

    @GetMapping
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<AdminClientDownloadsResponse> overview() {
        return ok("response.success.read", clientDownloads.adminOverview());
    }

    @PostMapping("/platforms")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<ClientPlatformResponse> createPlatform(@Valid @RequestBody ClientPlatformCreateRequest request,
                                                              @AuthenticationPrincipal PlatformPrincipal principal,
                                                              HttpServletRequest httpRequest) {
        return ok("response.success.created", clientDownloads.createPlatform(
                request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    @PutMapping("/platforms/{platformId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<ClientPlatformResponse> updatePlatform(@PathVariable String platformId,
                                                              @Valid @RequestBody ClientPlatformUpdateRequest request,
                                                              @AuthenticationPrincipal PlatformPrincipal principal,
                                                              HttpServletRequest httpRequest) {
        return ok("response.success.updated", clientDownloads.updatePlatform(
                platformId, request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    @DeleteMapping("/platforms/{platformId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<MessageResponse> deletePlatform(@PathVariable String platformId,
                                                       @AuthenticationPrincipal PlatformPrincipal principal,
                                                       HttpServletRequest httpRequest) {
        clientDownloads.deletePlatform(platformId, principal.userId(), AuditRequestContext.from(httpRequest));
        return ok("response.success.deleted", new MessageResponse("Client platform deleted"));
    }

    /** Moves one row one step and returns the whole list, so the UI never re-guesses order. */
    @PostMapping("/platforms/{platformId}/move")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<List<ClientPlatformResponse>> movePlatform(@PathVariable String platformId,
                                                                  @Valid @RequestBody ClientPlatformMoveRequest request,
                                                                  @AuthenticationPrincipal PlatformPrincipal principal,
                                                                  HttpServletRequest httpRequest) {
        return ok("response.success.updated", clientDownloads.movePlatform(
                platformId, request, principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    /**
     * Uploads an installer. `published=true` puts it live immediately and retires whatever version
     * the platform was offering; the response names that retired version.
     */
    @PostMapping(value = "/releases", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @RateLimit(category = "publish", authenticated = 20, anonymous = 0)
    public ApiResponse<ClientReleaseMutationResponse> uploadRelease(@RequestParam("file") MultipartFile file,
                                                                    @RequestParam("platformId") String platformId,
                                                                    @RequestParam("version") String version,
                                                                    @RequestParam(value = "releaseNotes", required = false) String releaseNotes,
                                                                    @RequestParam(value = "published", required = false) Boolean published,
                                                                    @AuthenticationPrincipal PlatformPrincipal principal,
                                                                    HttpServletRequest httpRequest) {
        return ok("response.success.created", clientDownloads.uploadRelease(
                platformId, version, releaseNotes, published, file,
                principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    @PutMapping("/releases/{releaseId}/publication")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<ClientReleaseMutationResponse> setPublication(@PathVariable long releaseId,
                                                                     @Valid @RequestBody ClientReleasePublicationRequest request,
                                                                     @AuthenticationPrincipal PlatformPrincipal principal,
                                                                     HttpServletRequest httpRequest) {
        return ok("response.success.updated", clientDownloads.setPublished(
                releaseId, request.published(), principal.userId(), AuditRequestContext.from(httpRequest)));
    }

    @DeleteMapping("/releases/{releaseId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ApiResponse<MessageResponse> deleteRelease(@PathVariable long releaseId,
                                                      @AuthenticationPrincipal PlatformPrincipal principal,
                                                      HttpServletRequest httpRequest) {
        clientDownloads.deleteRelease(releaseId, principal.userId(), AuditRequestContext.from(httpRequest));
        return ok("response.success.deleted", new MessageResponse("Client release deleted"));
    }
}
