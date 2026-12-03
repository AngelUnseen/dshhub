package com.iflytek.dshhub.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.auth.session.PlatformSessionService;
import com.iflytek.dshhub.domain.user.ProfileChangeRequest;
import com.iflytek.dshhub.domain.user.ProfileChangeRequestRepository;
import com.iflytek.dshhub.domain.user.ProfileChangeStatus;
import com.iflytek.dshhub.domain.user.UpdateProfileResult;
import com.iflytek.dshhub.domain.user.UserAccount;
import com.iflytek.dshhub.domain.user.UserAccountRepository;
import com.iflytek.dshhub.domain.user.UserProfileService;
import com.iflytek.dshhub.domain.user.ProfileFieldPolicyConfig;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.FieldPolicyResponse;
import com.iflytek.dshhub.dto.PendingChangesResponse;
import com.iflytek.dshhub.dto.ProfileUpdateStatus;
import com.iflytek.dshhub.dto.UpdateProfileRequest;
import com.iflytek.dshhub.dto.UpdateProfileResponse;
import com.iflytek.dshhub.dto.UserProfileResponse;
import com.iflytek.dshhub.exception.UnauthorizedException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户资料管理控制器。
 */
@RestController
@RequestMapping("/api/v1/user/profile")
public class UserProfileController extends BaseApiController {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {};

    private final UserProfileService userProfileService;
    private final UserAccountRepository userAccountRepository;
    private final ProfileChangeRequestRepository changeRequestRepository;
    private final PlatformSessionService platformSessionService;
    private final ProfileFieldPolicyConfig fieldPolicyConfig;
    private final RequestIdAccessor requestIdAccessor;

    /**
     * 创建用户资料管理控制器。
     */
    public UserProfileController(ApiResponseFactory responseFactory,
                                  UserProfileService userProfileService,
                                  UserAccountRepository userAccountRepository,
                                  ProfileChangeRequestRepository changeRequestRepository,
                                  PlatformSessionService platformSessionService,
                                  ProfileFieldPolicyConfig fieldPolicyConfig,
                                  RequestIdAccessor requestIdAccessor) {
        super(responseFactory);
        this.userProfileService = userProfileService;
        this.userAccountRepository = userAccountRepository;
        this.changeRequestRepository = changeRequestRepository;
        this.platformSessionService = platformSessionService;
        this.fieldPolicyConfig = fieldPolicyConfig;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 获取当前用户资料及变更申请。
     */
    @GetMapping
    public ApiResponse<UserProfileResponse> getProfile(
            @AuthenticationPrincipal PlatformPrincipal principal) {
        requireAuth(principal);

        UserAccount user = userAccountRepository.findById(principal.userId())
                .orElseThrow(() -> new UnauthorizedException("error.auth.required"));

        PendingChangesResponse pendingChanges = changeRequestRepository
                .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(
                        principal.userId(),
                        List.of(ProfileChangeStatus.PENDING, ProfileChangeStatus.REJECTED))
                .map(this::toPendingChangesResponse)
                .orElse(null);

        String displayName = user.getDisplayName();
        String avatarUrl = user.getAvatarUrl();
        if (pendingChanges != null && ProfileChangeStatus.PENDING.name().equals(pendingChanges.status())) {
            displayName = pendingChanges.changes().getOrDefault("displayName", displayName);
            avatarUrl = pendingChanges.changes().getOrDefault("avatarUrl", avatarUrl);
        }

        Map<String, FieldPolicyResponse> fieldPolicies = new LinkedHashMap<>();
        fieldPolicyConfig.fieldPolicies().forEach((field, policy) ->
                fieldPolicies.put(field, new FieldPolicyResponse(policy.editable(), policy.requiresReview())));

        var response = new UserProfileResponse(
                displayName,
                avatarUrl,
                user.getEmail(),
                pendingChanges,
                fieldPolicies
        );
        return ok("response.success.read", response);
    }

    /**
     * 更新当前用户资料。
     */
    @PatchMapping
    public ApiResponse<UpdateProfileResponse> updateProfile(
            @AuthenticationPrincipal PlatformPrincipal principal,
            Authentication authentication,
            @Valid @RequestBody UpdateProfileRequest request,
            HttpServletRequest httpRequest) {
        requireAuth(principal);

        if (!request.hasChanges()) {
            throw new IllegalArgumentException("error.profile.noChanges");
        }

        String displayName = request.displayName() != null
                ? request.displayName().trim()
                : null;

        Map<String, String> changes = new LinkedHashMap<>();
        if (displayName != null) {
            changes.put("displayName", displayName);
        }

        UpdateProfileResult result = userProfileService.updateProfile(
                principal.userId(),
                changes,
                requestIdAccessor.current(),
                resolveClientIp(httpRequest),
                httpRequest.getHeader("User-Agent")
        );

        var response = switch (result) {
            case UpdateProfileResult.Applied() -> {
                refreshSession(principal, authentication, changes, httpRequest);
                yield new UpdateProfileResponse(
                        ProfileUpdateStatus.APPLIED,
                        "response.profile.updated"
                );
            }
            case UpdateProfileResult.PendingReview() -> new UpdateProfileResponse(
                    ProfileUpdateStatus.PENDING_REVIEW,
                    "response.profile.pendingReview"
            );
            case UpdateProfileResult.Mixed(var appliedFields, var pendingFields) -> {
                refreshSession(principal, authentication, appliedFields, httpRequest);
                yield new UpdateProfileResponse(
                        ProfileUpdateStatus.PARTIALLY_APPLIED,
                        "response.profile.partiallyApplied",
                        appliedFields,
                        pendingFields
                );
            }
        };

        return ok("response.success.update", response);
    }

    /**
     * 刷新会话身份。
     */
    private void refreshSession(PlatformPrincipal principal,
                                 Authentication authentication,
                                 Map<String, String> changes,
                                 HttpServletRequest request) {
        String newDisplayName = changes.getOrDefault("displayName", principal.displayName());
        String newAvatarUrl = changes.getOrDefault("avatarUrl", principal.avatarUrl());

        var updatedPrincipal = new PlatformPrincipal(
                principal.userId(),
                newDisplayName,
                principal.email(),
                newAvatarUrl,
                principal.oauthProvider(),
                principal.platformRoles()
        );
        platformSessionService.attachToAuthenticatedSession(
                updatedPrincipal, authentication, request, false);
    }

    /**
     * 转换资料变更响应。
     */
    private PendingChangesResponse toPendingChangesResponse(ProfileChangeRequest request) {
        try {
            Map<String, String> changes = MAPPER.readValue(request.getChanges(), MAP_TYPE);
            return new PendingChangesResponse(
                    request.getStatus().name(),
                    changes,
                    request.getReviewComment(),
                    request.getCreatedAt()
            );
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 获取客户端地址。
     */
    private String resolveClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr();
        }
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip;
    }

    /**
     * 校验登录身份。
     */
    private void requireAuth(PlatformPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("error.auth.required");
        }
    }
}
