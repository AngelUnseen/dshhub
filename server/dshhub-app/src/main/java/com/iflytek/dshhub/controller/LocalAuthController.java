package com.iflytek.dshhub.controller;

import com.iflytek.dshhub.auth.local.LocalAuthService;
import com.iflytek.dshhub.auth.local.PasswordResetService;
import com.iflytek.dshhub.auth.exception.AuthFlowException;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.auth.session.PlatformSessionService;
import com.iflytek.dshhub.auth.settings.LocalAuthSettingsService;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.AuthMeResponse;
import com.iflytek.dshhub.dto.ChangePasswordRequest;
import com.iflytek.dshhub.dto.LocalLoginRequest;
import com.iflytek.dshhub.dto.LocalRegisterRequest;
import com.iflytek.dshhub.dto.LocalAuthCapabilitiesResponse;
import com.iflytek.dshhub.dto.PasswordResetConfirmRequest;
import com.iflytek.dshhub.dto.PasswordResetRequestDto;
import com.iflytek.dshhub.exception.UnauthorizedException;
import com.iflytek.dshhub.metrics.DSHHubMetrics;
import com.iflytek.dshhub.ratelimit.RateLimit;
import com.iflytek.dshhub.security.AuthFailureThrottleService;
import com.iflytek.dshhub.service.AuthMeResponseAssembler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 本地账号认证控制器。
 */
@RestController
@RequestMapping("/api/v1/auth/local")
public class LocalAuthController extends BaseApiController {

    private final LocalAuthService localAuthService;
    private final DSHHubMetrics dshHubMetrics;
    private final PlatformSessionService platformSessionService;
    private final AuthFailureThrottleService authFailureThrottleService;
    private final PasswordResetService passwordResetService;
    private final AuthMeResponseAssembler authMeResponseAssembler;
    private final LocalAuthSettingsService authSettings;

    /**
     * 创建本地账号认证控制器。
     */
    public LocalAuthController(ApiResponseFactory responseFactory,
                               LocalAuthService localAuthService,
                               DSHHubMetrics dshHubMetrics,
                               PlatformSessionService platformSessionService,
                               AuthFailureThrottleService authFailureThrottleService,
                               PasswordResetService passwordResetService,
                               AuthMeResponseAssembler authMeResponseAssembler,
                               LocalAuthSettingsService authSettings) {
        super(responseFactory);
        this.localAuthService = localAuthService;
        this.dshHubMetrics = dshHubMetrics;
        this.platformSessionService = platformSessionService;
        this.authFailureThrottleService = authFailureThrottleService;
        this.passwordResetService = passwordResetService;
        this.authMeResponseAssembler = authMeResponseAssembler;
        this.authSettings = authSettings;
    }

    /**
     * 查询本地认证能力。
     */
    @GetMapping("/capabilities")
    public ApiResponse<LocalAuthCapabilitiesResponse> capabilities() {
        var current = authSettings.current();
        return ok("response.success.read", new LocalAuthCapabilitiesResponse(
                current.passwordLoginEnabled(), current.selfRegistrationEnabled(), current.registrationAvailable()));
    }

    /**
     * 注册本地账号。
     */
    @PostMapping("/register")
    @RateLimit(category = "auth-register", authenticated = 10, anonymous = 5, windowSeconds = 300)
    public ApiResponse<AuthMeResponse> register(@Valid @RequestBody LocalRegisterRequest request,
                                                HttpServletRequest httpRequest) {
        PlatformPrincipal principal = localAuthService.register(request.username(), request.password(), request.email());
        dshHubMetrics.incrementUserRegister();
        platformSessionService.establishSession(principal, httpRequest);
        return ok("response.success.created", authMeResponseAssembler.from(principal));
    }

    /**
     * 登录本地账号。
     */
    @PostMapping("/login")
    @RateLimit(category = "auth-local-login", authenticated = 20, anonymous = 10, windowSeconds = 60)
    public ApiResponse<AuthMeResponse> login(@Valid @RequestBody LocalLoginRequest request,
                                             HttpServletRequest httpRequest) {
        authFailureThrottleService.assertAllowed("local", request.username(), resolveClientIp(httpRequest));
        PlatformPrincipal principal;
        try {
            principal = localAuthService.login(request.username(), request.password());
        } catch (AuthFlowException ex) {
            if (HttpStatus.UNAUTHORIZED.equals(ex.getStatus())) {
                authFailureThrottleService.recordFailure("local", request.username(), resolveClientIp(httpRequest));
            }
            dshHubMetrics.recordLocalLogin(false);
            throw ex;
        } catch (RuntimeException ex) {
            dshHubMetrics.recordLocalLogin(false);
            throw ex;
        }
        authFailureThrottleService.resetIdentifier("local", request.username());
        dshHubMetrics.recordLocalLogin(true);
        platformSessionService.establishSession(principal, httpRequest);
        return ok("response.success.read", authMeResponseAssembler.from(principal));
    }

    /**
     * 修改密码。
     */
    @PostMapping("/change-password")
    @RateLimit(category = "auth-change-password", authenticated = 5, anonymous = 20, windowSeconds = 300)
    public ApiResponse<Void> changePassword(@AuthenticationPrincipal PlatformPrincipal principal,
                                            @Valid @RequestBody ChangePasswordRequest request) {
        if (principal == null) {
            throw new UnauthorizedException("error.auth.required");
        }
        localAuthService.changePassword(principal.userId(), request.currentPassword(), request.newPassword());
        return ok("response.success.updated", null);
    }

    /**
     * 请求重置密码。
     */
    @PostMapping("/password-reset/request")
    @RateLimit(category = "auth-password-reset-request", authenticated = 8, anonymous = 5, windowSeconds = 300)
    public ApiResponse<Void> requestPasswordReset(@Valid @RequestBody PasswordResetRequestDto request) {
        passwordResetService.requestPasswordReset(request.email());
        return ok("response.auth.password.reset.requested", null);
    }

    /**
     * 确认重置密码。
     */
    @PostMapping("/password-reset/confirm")
    @RateLimit(category = "auth-password-reset-confirm", authenticated = 10, anonymous = 10, windowSeconds = 300)
    public ApiResponse<Void> confirmPasswordReset(@Valid @RequestBody PasswordResetConfirmRequest request) {
        passwordResetService.confirmPasswordReset(request.email(), request.code(), request.newPassword());
        return ok("response.auth.password.reset.confirmed", null);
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
}
