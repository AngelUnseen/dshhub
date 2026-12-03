package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.plugin.GitCloneUrl;
import com.iflytek.dshhub.domain.plugin.GitSourceConfig;
import com.iflytek.dshhub.domain.plugin.GitSourceResolver;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionFieldContract;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginGitPreflightResponse;
import com.iflytek.dshhub.ratelimit.RateLimit;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件 Git 来源预检控制器。
 */
@RestController
@RequestMapping("/api/v1/plugins/git")
public class PluginGitController extends BaseApiController {

    private final GitSourceResolver gitResolver;
    private final GitSourceConfig gitConfig;
    private final ApiResponseFactory responseFactory;

    /**
     * 创建插件 Git 来源预检控制器。
     */
    public PluginGitController(GitSourceResolver gitResolver,
                               GitSourceConfig gitConfig,
                               ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.gitResolver = gitResolver;
        this.gitConfig = gitConfig;
        this.responseFactory = responseFactory;
    }

    /**
     * 预检 Git 仓库。
     */
    @PostMapping("/preflight")
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<PluginGitPreflightResponse> preflight(
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        requireActor(principal);
        Map<String, Object> payload = body == null ? Map.of() : body;
        List<String> forbidden = PluginSubmissionFieldContract.findUnsupportedFields("git", payload);
        if (!forbidden.isEmpty()) {
            throw new PluginApiException(PluginSubmissionFieldContract.GIT_FIELD_ERROR_CODE,
                    "plugin.error.gitFieldNotSupported",
                    Map.of("forbiddenFields", forbidden,
                            PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        Object rawUrl = payload.get("url");
        GitCloneUrl url = GitCloneUrl.parse(rawUrl == null ? null : String.valueOf(rawUrl), gitConfig);
        return ok("response.success.read", PluginGitPreflightResponse.from(gitResolver.preflight(url)));
    }

    /**
     * 获取已登录的操作者标识。
     */
    private String requireActor(PlatformPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        return principal.userId();
    }
}
