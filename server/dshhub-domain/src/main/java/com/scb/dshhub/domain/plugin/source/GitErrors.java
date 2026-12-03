package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.plugin.PluginApiException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Git 来源五类预检错误 + 克隆后校验错误的<b>唯一抛点</b>（design §7.4 C 族）。
 *
 * <p>把 errorCode 与 i18n key 收在这里，是为了避免调用方按文案分支或各写一套字面量。
 * 五类预检错误必须逐类可辨，绝不笼统报"拉取失败"。
 */
public final class GitErrors {

    public static final String FIELD_NOT_SUPPORTED = "PLUGIN_GIT_FIELD_NOT_SUPPORTED";
    public static final String HOST_NOT_ALLOWED = "PLUGIN_GIT_HOST_NOT_ALLOWED";
    public static final String UNREACHABLE = "PLUGIN_GIT_UNREACHABLE";
    public static final String AUTH_FAILED = "PLUGIN_GIT_AUTH_FAILED";
    public static final String REPO_NOT_FOUND = "PLUGIN_GIT_REPO_NOT_FOUND";
    public static final String DEFAULT_BRANCH_MISSING = "PLUGIN_GIT_DEFAULT_BRANCH_MISSING";
    public static final String COMMIT_UNRESOLVED = "PLUGIN_GIT_COMMIT_UNRESOLVED";
    public static final String PACKAGE_NOT_FOUND = "PLUGIN_GIT_PACKAGE_NOT_FOUND";

    /** 固定文案：本期不支持子目录（回归保护 8）。 */
    public static final String FIELD_NOT_SUPPORTED_MESSAGE = "本期不支持子目录，请将插件包置于仓库根目录";
    /** 固定文案：克隆后仓库根目录校验失败（design §7.4）。 */
    public static final String PACKAGE_NOT_FOUND_MESSAGE =
            "仓库根目录必须包含含 DSH 插件声明的 package.json（一个插件一个仓库），请按规范调整仓库结构后重新提交";

    private GitErrors() {
    }

    public static PluginApiException fieldNotSupported(List<String> forbiddenFields) {
        return new PluginApiException(FIELD_NOT_SUPPORTED, "plugin.error.gitFieldNotSupported",
                details("forbiddenFields", forbiddenFields == null ? List.of() : forbiddenFields));
    }

    public static PluginApiException hostNotAllowed(String host, List<String> allowedHosts) {
        return new PluginApiException(HOST_NOT_ALLOWED, "plugin.error.gitHostNotAllowed",
                details("host", safe(host),
                        "allowedHosts", allowedHosts == null ? List.of() : allowedHosts));
    }

    public static PluginApiException unreachable(String host, String phase) {
        return new PluginApiException(UNREACHABLE, "plugin.error.gitUnreachable",
                details("host", safe(host), "phase", safe(phase)));
    }

    public static PluginApiException authFailed(String host) {
        return new PluginApiException(AUTH_FAILED, "plugin.error.gitAuthFailed",
                details("host", safe(host)));
    }

    public static PluginApiException repoNotFound(String repoPath) {
        return new PluginApiException(REPO_NOT_FOUND, "plugin.error.gitRepoNotFound",
                details("repoPath", safe(repoPath)));
    }

    public static PluginApiException defaultBranchMissing(String repoPath) {
        return new PluginApiException(DEFAULT_BRANCH_MISSING, "plugin.error.gitDefaultBranchMissing",
                details("repoPath", safe(repoPath)));
    }

    public static PluginApiException commitUnresolved(String expectedCommit, String resolvedCommit) {
        return new PluginApiException(COMMIT_UNRESOLVED, "plugin.error.gitUnresolved",
                details("expectedCommit", safe(expectedCommit), "resolvedCommit", safe(resolvedCommit)));
    }

    /**
     * 克隆后根目录缺 DSH 插件包。调试细节只写服务端日志，不进用户可见文案。
     */
    public static PluginApiException packageNotFound(String commit) {
        return new PluginApiException(PACKAGE_NOT_FOUND, "plugin.error.gitPackageNotFound",
                details("commit", safe(commit), "expectedPath", "."));
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static Map<String, Object> details(Object... pairs) {
        Map<String, Object> detail = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            detail.put(String.valueOf(pairs[index]), pairs[index + 1]);
        }
        return detail;
    }
}
