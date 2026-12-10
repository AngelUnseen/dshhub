package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;

import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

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

    /** preflight 不可达的 phase 标签，供错误详情与日志共用。 */
    public static final String PREFLIGHT_PHASE = "preflight";

    /** 固定文案：本期不支持子目录（回归保护 8）。 */
    public static final String FIELD_NOT_SUPPORTED_MESSAGE = "本期不支持子目录，请将插件包置于仓库根目录";
    /** 固定文案：克隆后仓库根目录校验失败（design §7.4）。 */
    public static final String PACKAGE_NOT_FOUND_MESSAGE =
            "仓库根目录必须包含含 DSH 插件声明的 package.json（一个插件一个仓库），请按规范调整仓库结构后重新提交";

    private GitErrors() {
    }

    public static LocalizedDomainException fieldNotSupported(List<String> forbiddenFields) {
        return new DomainBadRequestException("plugin.error.gitFieldNotSupported", FIELD_NOT_SUPPORTED,
                details("forbiddenFields", forbiddenFields == null ? List.of() : forbiddenFields));
    }

    public static LocalizedDomainException hostNotAllowed(String host, List<String> allowedHosts) {
        return new DomainBadRequestException("plugin.error.gitHostNotAllowed", HOST_NOT_ALLOWED,
                details("host", safe(host),
                        "allowedHosts", allowedHosts == null ? List.of() : allowedHosts));
    }

    public static LocalizedDomainException unreachable(String host, String phase) {
        return new DomainUnavailableException("plugin.error.gitUnreachable", UNREACHABLE,
                details("host", safe(host), "phase", safe(phase), "retryable", true));
    }

    public static LocalizedDomainException authFailed(String host) {
        return new DomainBadGatewayException("plugin.error.gitAuthFailed", AUTH_FAILED,
                details("host", safe(host)));
    }

    public static LocalizedDomainException repoNotFound(String repoPath) {
        return new DomainBadRequestException("plugin.error.gitRepoNotFound", REPO_NOT_FOUND,
                details("repoPath", safe(repoPath)));
    }

    public static LocalizedDomainException defaultBranchMissing(String repoPath) {
        return new DomainBadRequestException("plugin.error.gitDefaultBranchMissing", DEFAULT_BRANCH_MISSING,
                details("repoPath", safe(repoPath)));
    }

    public static LocalizedDomainException commitUnresolved(String expectedCommit, String resolvedCommit) {
        return new DomainBadRequestException("plugin.error.gitUnresolved", COMMIT_UNRESOLVED,
                details("expectedCommit", safe(expectedCommit), "resolvedCommit", safe(resolvedCommit)));
    }

    /**
     * 克隆后根目录缺 DSH 插件包。调试详情只写服务端日志，不进用户可见文案。
     */
    public static LocalizedDomainException packageNotFound(String commit) {
        return new DomainBadRequestException("plugin.error.gitPackageNotFound", PACKAGE_NOT_FOUND,
                details("commit", safe(commit), "expectedPath", "."));
    }

    /**
     * 把 preflight 的失败报告翻译成异常：预检不再以 {@code ok=false} 承载失败，
     * 状态码由错误类别决定（host/仓库/分支类 400，鉴权 502，不可达 503）。
     *
     * <p>{@code checks} 的逐项布尔值不进 {@code details}：它是「哪一步没过」的诊断信息，
     * 而错误码本身已经足够定位，前端也只按码取文案。
     *
     * @param errorCode preflight 给出的稳定码；{@code null} 按不可达兜底
     */
    public static LocalizedDomainException preflightFailed(String errorCode, GitCloneUrl url) {
        String host = url == null || url.host() == null ? "" : url.host();
        String repoPath = url == null || url.path() == null ? "" : url.path();
        if (errorCode == null) {
            return unreachable(host, PREFLIGHT_PHASE);
        }
        return switch (errorCode) {
            case HOST_NOT_ALLOWED -> hostNotAllowed(host, List.of());
            case UNREACHABLE -> unreachable(host, PREFLIGHT_PHASE);
            case AUTH_FAILED -> authFailed(host);
            case REPO_NOT_FOUND -> repoNotFound(repoPath);
            case DEFAULT_BRANCH_MISSING -> defaultBranchMissing(repoPath);
            default -> unreachable(host, PREFLIGHT_PHASE);
        };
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
