package com.iflytek.dshhub.controller.cli;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.cli.CliWhoAmIResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * CLI 身份查询控制器。
 */
@RestController
@RequestMapping("/api/cli/v1/auth")
public class CliAuthController extends BaseApiController {
    /**
     * 创建CLI 身份查询控制器。
     */
    public CliAuthController(ApiResponseFactory responseFactory) {
        super(responseFactory);
    }

    /**
     * 查询当前身份。
     */
    @GetMapping("/whoami")
    public ApiResponse<CliWhoAmIResponse> whoami(@AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", new CliWhoAmIResponse(
                principal.userId(),
                principal.displayName(),
                principal.email(),
                principal.tokenCapabilities() == null ? null : principal.tokenCapabilities().stream().sorted().toList(),
                principal.legacyCompat(),
                principal.tokenExpiresAt()
        ));
    }
}
