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
 * Git 来源预检（design §7.2 / backend/10）。
 *
 * <p>只做 {@code ls-remote} 级别的检查：地址/host 白名单、DNS 安全、SSH 握手与 host key 校验、
 * 读权限、默认分支存在。<b>不克隆、不读 package.json、不解析用户指定 ref/SHA</b>。
 * 控制器不手写错误体：字段夹带由冻结契约抛 400 结构化异常，其余失败以
 * {@code ok=false + errorCode} 的检查报告返回。
 */
@RestController
@RequestMapping("/api/v1/plugins/git")
public class PluginGitController extends BaseApiController {

    private final GitSourceResolver gitResolver;
    private final GitSourceConfig gitConfig;
    private final ApiResponseFactory responseFactory;

    public PluginGitController(GitSourceResolver gitResolver,
                               GitSourceConfig gitConfig,
                               ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.gitResolver = gitResolver;
        this.gitConfig = gitConfig;
        this.responseFactory = responseFactory;
    }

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

    private String requireActor(PlatformPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.userId().isBlank()) {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    Map.of(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        return principal.userId();
    }
}
