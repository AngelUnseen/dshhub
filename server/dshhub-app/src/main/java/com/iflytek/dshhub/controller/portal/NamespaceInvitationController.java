package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceInvitationService;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.MessageResponse;
import com.iflytek.dshhub.dto.NamespaceInvitationTokenRequest;
import com.iflytek.dshhub.dto.NamespaceInvitationCreateRequest;
import com.iflytek.dshhub.exception.UnauthorizedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import java.time.Instant;
import java.util.List;

/**
 * 命名空间邀请控制器。
 */
@RestController
@RequestMapping({"/api/v1", "/api/web"})
public class NamespaceInvitationController extends BaseApiController {
    private final NamespaceInvitationService invitations;

    /**
     * 创建命名空间邀请控制器。
     */
    public NamespaceInvitationController(NamespaceInvitationService invitations, ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.invitations = invitations;
    }

    /**
     * 查询邀请状态。
     */
    @GetMapping("/namespaces/{slug}/invitations")
    public ApiResponse<InvitationStatus> status(@PathVariable String slug, @AuthenticationPrincipal PlatformPrincipal principal,
                                                 HttpServletRequest request, HttpServletResponse response) {
        noStore(response);
        requireSession(principal, request);
        return ok("response.success.read", new InvitationStatus(invitations.hasActiveInvitation(slug, principal.userId())));
    }

    /**
     * 查询邀请历史。
     */
    @GetMapping("/namespaces/{slug}/invitations/history")
    public ApiResponse<InvitationHistoryPage> history(@PathVariable String slug,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
        noStore(response);
        requireSession(principal, request);
        var rows = invitations.history(slug, principal.userId(), page, size);
        var now = invitations.currentTime();
        return ok("response.success.read", new InvitationHistoryPage(rows.getContent().stream()
                .map(row -> new InvitationHistoryItem(row.getId(), row.getIssuedBy(), row.getIssuedByName(),
                        row.getIssuedAt(), row.getExpiresAt(), row.status(now), row.getConsumedBy(), row.getConsumedByName(),
                        row.getConsumedAt(), row.getEndedAt(), row.isLegacy())).toList(),
                rows.getNumber(), rows.getSize(), rows.getTotalElements(), rows.getTotalPages()));
    }

    public record InvitationHistoryItem(String invitationId, String issuedBy, String issuedByName,
            Instant issuedAt, Instant expiresAt, String status, String consumedBy,
            String consumedByName, Instant consumedAt, Instant endedAt, boolean legacy) {}
    public record InvitationHistoryPage(List<InvitationHistoryItem> items, int page, int size,
            long total, int totalPages) {}

    /**
     * 创建邀请。
     */
    @PostMapping("/namespaces/{slug}/invitations")
    public ApiResponse<NamespaceInvitationService.Created> create(@PathVariable String slug,
            @RequestBody(required = false) NamespaceInvitationCreateRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
        noStore(response);
        requireSession(principal, request);
        return ok("response.success.created", invitations.create(slug, principal.userId(), body != null && body.replace()));
    }

    /**
     * 撤销邀请。
     */
    @DeleteMapping("/namespaces/{slug}/invitations")
    public ApiResponse<MessageResponse> revoke(@PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
        noStore(response);
        requireSession(principal, request);
        invitations.revoke(slug, principal.userId());
        return ok("response.success.deleted", new MessageResponse("Invitation revoked"));
    }

    /**
     * 预览邀请。
     */
    @PostMapping("/namespace-invitations/preview")
    public ApiResponse<NamespaceInvitationService.Preview> preview(@Valid @RequestBody NamespaceInvitationTokenRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
        noStore(response);
        requireSession(principal, request);
        return ok("response.success.read", invitations.preview(body.token(), principal.userId()));
    }

    /**
     * 接受邀请。
     */
    @PostMapping("/namespace-invitations/accept")
    public ApiResponse<NamespaceInvitationService.Accepted> accept(@Valid @RequestBody NamespaceInvitationTokenRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
        noStore(response);
        requireSession(principal, request);
        return ok("response.success.updated", invitations.accept(body.token(), principal.userId()));
    }

    /**
     * 校验登录会话。
     */
    private void requireSession(PlatformPrincipal principal, HttpServletRequest request) {
        if (principal == null || "api_token".equals(principal.oauthProvider()) || request.getSession(false) == null) {
            throw new UnauthorizedException("error.auth.required");
        }
    }

    /**
     * 构建禁止缓存的响应。
     */
    private void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, private");
        response.setHeader("Pragma", "no-cache");
    }

    public record InvitationStatus(boolean active) {}
}
