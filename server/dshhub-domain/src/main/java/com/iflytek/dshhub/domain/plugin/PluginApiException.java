package com.iflytek.dshhub.domain.plugin;

import com.iflytek.dshhub.domain.shared.exception.LocalizedDomainException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 插件市场的结构化错误（design §7.4.1：{@code errorCode} + i18n key + {@code details}）。
 *
 * <p>两条硬规则在这里落地：
 * <ol>
 *   <li><b>控制器不手写错误体</b>：一律抛本异常，由异常处理器统一渲染；</li>
 *   <li><b>{@code errorCode} 只取 T01 冻结集合</b>：构造时校验取值，写错码当场失败，
 *       避免"发布后才发现码不对"。</li>
 * </ol>
 *
 * <p>HTTP 状态按 design §7.4.1 的族与逐条覆盖决定；{@code errorCode} 是给机器看的，
 * {@code i18nKey} 是给人看的，两者一一对应但解耦（文案可改，码不可改）。
 */
public class PluginApiException extends LocalizedDomainException {

    private final String errorCode;
    private final String i18nKey;
    private final Map<String, Object> details;

    public PluginApiException(String errorCode, String i18nKey, Map<String, Object> details) {
        super(i18nKey == null || i18nKey.isBlank() ? errorCode : i18nKey);
        if (!PluginMarketContract.ALL_ERROR_CODES.contains(errorCode)) {
            throw new IllegalArgumentException("errorCode is not part of the frozen plugin catalog: " + errorCode);
        }
        this.errorCode = errorCode;
        this.i18nKey = i18nKey;
        this.details = normalizeDetails(errorCode, details);
    }

    /**
     * 把 {@code details.guidance} 收敛到 {@link PluginErrorGuidance} 的 8 个取值上。
     *
     * <p>三条规则，都是为了不让服务端自己制造「前端不认识的动作值」：
     * <ol>
     *   <li>没给 → 按 §7.4.1 的逐码表补上（每个异常都必然带 guidance，前端不必猜）；</li>
     *   <li>给了但不在 8 个取值里 → 立刻失败（拼写错误不允许上线）；</li>
     *   <li>给了但与 §7.4.1 逐码表不一致 → 立刻失败（同一码在两张表里说法不同，
     *       说明有人在按上下文随意改动作，这本身就是契约漂移）。</li>
     * </ol>
     *
     * <p>返回的 map 保持插入顺序，{@code guidance} 永远落在最后一位（与前端读取习惯一致）。
     */
    private static Map<String, Object> normalizeDetails(String errorCode, Map<String, Object> details) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        if (details != null) {
            details.forEach((key, value) -> {
                if (!PluginErrorGuidance.DETAILS_KEY.equals(key)) {
                    normalized.put(key, value);
                }
            });
        }
        String canonical = PluginErrorGuidance.codeForErrorCode(errorCode);
        Object supplied = details == null ? null : details.get(PluginErrorGuidance.DETAILS_KEY);
        if (supplied != null) {
            String raw = String.valueOf(supplied);
            if (!PluginErrorGuidance.isKnownCode(raw)) {
                throw new IllegalArgumentException(
                        "details.guidance is not one of " + PluginErrorGuidance.allowedCodes() + ": " + raw);
            }
            if (!raw.equals(canonical)) {
                throw new IllegalArgumentException("details.guidance drifts from design §7.4.1 for " + errorCode
                        + ": expected " + canonical + " but was " + raw);
            }
        }
        normalized.put(PluginErrorGuidance.DETAILS_KEY, canonical);
        return normalized;
    }

    public PluginApiException(String errorCode, String i18nKey) {
        this(errorCode, i18nKey, Map.of());
    }

    public String errorCode() {
        return errorCode;
    }

    public String i18nKey() {
        return i18nKey;
    }

    public Map<String, Object> details() {
        return Map.copyOf(details);
    }

    @Override
    public int statusCode() {
        return httpStatusOf(errorCode);
    }

    /**
     * design §7.4.1 的错误码 → HTTP 状态。异步扫描三条没有同步 HTTP 语义，
     * 这里按 202（受理已返回、结论在状态机里）处理，绝不用它们构造同步错误体。
     */
    public static int httpStatusOf(String errorCode) {
        if (errorCode == null) {
            throw new IllegalArgumentException("errorCode must not be null");
        }
        return switch (errorCode) {
            case "PLUGIN_VALIDATION_VISIBILITY_INVALID",
                 "PLUGIN_GIT_FIELD_NOT_SUPPORTED",
                 "PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED",
                 "PLUGIN_FILE_PATH_INVALID" -> 400;
            case "PLUGIN_AUTH_UNAUTHENTICATED" -> 401;
            case "PLUGIN_AUTH_NO_PERMISSION",
                 "PLUGIN_AUTH_PUBLISH_DISABLED",
                 "PLUGIN_AUTH_REVIEW_NOT_READY" -> 403;
            case "PLUGIN_FILE_SUBMISSION_NOT_FOUND", "PLUGIN_FILE_NOT_FOUND" -> 404;
            case "PLUGIN_CONFLICT_VERSION_EXISTS",
                 "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
                 "PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED",
                 "PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED",
                 "PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT",
                 "PLUGIN_CONFLICT_VERSION_NOT_YANKABLE",
                 "PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE",
                 "PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE",
                 "PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING",
                 "PLUGIN_CONFLICT_NOT_REMOVED",
                 "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH",
                 "PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING" -> 409;
            case "PLUGIN_FILE_PACKAGE_PURGED" -> 410;
            case "PLUGIN_ARCHIVE_TOO_LARGE", "PLUGIN_FILE_TOO_LARGE" -> 413;
            case "PLUGIN_ARCHIVE_UNSAFE",
                 "PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                 "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                 "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
                 "PLUGIN_VALIDATION_BUNDLE_DECL_MISSING",
                 "PLUGIN_VALIDATION_ICON_INVALID",
                 "PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED",
                 "PLUGIN_GIT_HOST_NOT_ALLOWED",
                 "PLUGIN_GIT_UNREACHABLE",
                 "PLUGIN_GIT_AUTH_FAILED",
                 "PLUGIN_GIT_REPO_NOT_FOUND",
                 "PLUGIN_GIT_DEFAULT_BRANCH_MISSING",
                 "PLUGIN_GIT_COMMIT_UNRESOLVED",
                 "PLUGIN_NPM_PACKAGE_NOT_FOUND",
                 "PLUGIN_NPM_UNAUTHORIZED",
                 "PLUGIN_NPM_PRERELEASE_ONLY" -> 422;
            case "PLUGIN_RATE_SUBMIT_LIMITED",
                 "PLUGIN_RATE_REPORT_LIMITED",
                 "PLUGIN_RATE_SCAN_LIMITED" -> 429;
            case "PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED",
                 "PLUGIN_FILE_BROWSE_DISABLED",
                 "PLUGIN_NPM_REGISTRY_UNREACHABLE" -> 503;
            // 异步终态码（SCAN_*）与代发失败码不出现在同步响应里；给 202 以免误用成 500。
            case "PLUGIN_SCAN_RED_LINE",
                 "PLUGIN_SCAN_FAILED",
                 "PLUGIN_SCAN_INVALID_REPORT",
                 "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED",
                 "PLUGIN_VALIDATION_NAME_MISMATCH",
                 "PLUGIN_VALIDATION_VERSION_MISMATCH",
                 "PLUGIN_GIT_PACKAGE_NOT_FOUND" -> 202;
            default -> throw new IllegalArgumentException("unmapped plugin errorCode: " + errorCode);
        };
    }
}
