package com.iflytek.dshhub.domain.plugin;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@code details.guidance} 的<b>唯一定义</b>（design §7.4.1「可自修动作」）。
 *
 * <p>为什么必须在 domain 里定一次：前端 {@code plugin-error-codes.ts} 的
 * {@code guidance → 动作} 映射（「升级版本号 / 改包名 / 联系管理员 / 修 package.json …」）
 * 是按这 8 个字面量写死的。后端任何一个抛点多写一个字母、多一个空格，前端都会
 * <b>静默</b>落到默认动作——和 design §16 S22 要根除的「按文案分支」是同一类故障，
 * 只是方向相反：这次是服务端在制造不稳定的契约值。
 *
 * <p>两条硬规则：
 * <ol>
 *   <li>抛点一律引用 {@link #code()}，不得再写裸字符串字面量；</li>
 *   <li>每个 {@code errorCode} 的 guidance 由本枚举的 §7.4.1 表决定（{@link #forErrorCode(String)}），
 *       {@link PluginApiException} 构造时按表校验并补全，写错即当场失败。</li>
 * </ol>
 *
 * <p>取值集合与前端 {@code PluginErrorGuidance} 联合类型一一对应，<b>只能增不能改</b>。
 */
public enum PluginErrorGuidance {

    /** 换一个版本号再提交。 */
    BUMP_VERSION,
    /** 换一个包名再提交。 */
    RENAME_PACKAGE,
    /** 联系该包名/空间的既有所有者。 */
    CONTACT_OWNER,
    /** 修正 package.json（补充缺字段、改图标、改包名/版本）。 */
    FIX_PACKAGE_JSON,
    /** 重新打包上传（压缩包不安全/超限）。 */
    FIX_ARCHIVE,
    /** 稍后重试（上游暂时不可达、限流）。 */
    RETRY_LATER,
    /** 需要管理员处理（平台开关、白名单、凭据、保留策略）。 */
    CONTACT_ADMIN,
    /** 无自助动作，只能读原因。 */
    NONE;

    /** {@code details} 里承载 guidance 的字段名（design §7.3）。 */
    public static final String DETAILS_KEY = "guidance";

    /** §7.4.1 逐码 guidance 表；未登记的码按 {@link #NONE} 兜底。 */
    private static final Map<String, PluginErrorGuidance> BY_ERROR_CODE = buildTable();

    private static final Set<String> CODES =
            Collections.unmodifiableSet(new LinkedHashMap<>(toCodeMap()).keySet());

    private static Map<String, PluginErrorGuidance> toCodeMap() {
        Map<String, PluginErrorGuidance> byName = new LinkedHashMap<>();
        for (PluginErrorGuidance guidance : values()) {
            byName.put(guidance.name(), guidance);
        }
        return byName;
    }

    private static Map<String, PluginErrorGuidance> buildTable() {
        Map<String, PluginErrorGuidance> table = new TreeMap<>();
        // A. 包与元数据
        table.put("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING", FIX_PACKAGE_JSON);
        table.put("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID", FIX_PACKAGE_JSON);
        table.put("PLUGIN_VALIDATION_BUNDLE_DECL_MISSING", FIX_PACKAGE_JSON);
        table.put("PLUGIN_VALIDATION_ICON_INVALID", FIX_PACKAGE_JSON);
        table.put("PLUGIN_VALIDATION_NAME_MISMATCH", NONE);
        table.put("PLUGIN_VALIDATION_VERSION_MISMATCH", NONE);
        table.put("PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED", NONE);
        table.put("PLUGIN_VALIDATION_VISIBILITY_INVALID", NONE);
        // B. 冲突
        table.put("PLUGIN_CONFLICT_VERSION_EXISTS", BUMP_VERSION);
        table.put("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", CONTACT_OWNER);
        table.put("PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED", CONTACT_ADMIN);
        table.put("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED", CONTACT_ADMIN);
        table.put("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT", NONE);
        table.put("PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", NONE);
        table.put("PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE", NONE);
        table.put("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE", NONE);
        table.put("PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING", CONTACT_ADMIN);
        table.put("PLUGIN_CONFLICT_NOT_REMOVED", NONE);
        table.put("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", CONTACT_ADMIN);
        table.put("PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING", NONE);
        // C. Git
        table.put("PLUGIN_GIT_FIELD_NOT_SUPPORTED", NONE);
        table.put("PLUGIN_GIT_HOST_NOT_ALLOWED", CONTACT_ADMIN);
        table.put("PLUGIN_GIT_UNREACHABLE", RETRY_LATER);
        table.put("PLUGIN_GIT_AUTH_FAILED", CONTACT_ADMIN);
        table.put("PLUGIN_GIT_REPO_NOT_FOUND", NONE);
        table.put("PLUGIN_GIT_DEFAULT_BRANCH_MISSING", NONE);
        table.put("PLUGIN_GIT_COMMIT_UNRESOLVED", RETRY_LATER);
        table.put("PLUGIN_GIT_PACKAGE_NOT_FOUND", NONE);
        // D. npm
        table.put("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED", NONE);
        table.put("PLUGIN_NPM_PACKAGE_NOT_FOUND", NONE);
        table.put("PLUGIN_NPM_UNAUTHORIZED", CONTACT_ADMIN);
        table.put("PLUGIN_NPM_REGISTRY_UNREACHABLE", RETRY_LATER);
        table.put("PLUGIN_NPM_PRERELEASE_ONLY", NONE);
        table.put("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED", RETRY_LATER);
        // E. 归档与暂存文件
        table.put("PLUGIN_ARCHIVE_TOO_LARGE", FIX_ARCHIVE);
        table.put("PLUGIN_ARCHIVE_UNSAFE", FIX_ARCHIVE);
        table.put("PLUGIN_ARCHIVE_LIMIT_EXCEEDED", NONE);
        table.put("PLUGIN_FILE_SUBMISSION_NOT_FOUND", NONE);
        table.put("PLUGIN_FILE_PATH_INVALID", NONE);
        table.put("PLUGIN_FILE_NOT_FOUND", NONE);
        table.put("PLUGIN_FILE_TOO_LARGE", NONE);
        table.put("PLUGIN_FILE_PACKAGE_PURGED", NONE);
        table.put("PLUGIN_FILE_BROWSE_DISABLED", CONTACT_ADMIN);
        // F. 鉴权与限流
        table.put("PLUGIN_AUTH_UNAUTHENTICATED", NONE);
        table.put("PLUGIN_AUTH_NO_PERMISSION", NONE);
        table.put("PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED", CONTACT_ADMIN);
        table.put("PLUGIN_AUTH_PUBLISH_DISABLED", CONTACT_ADMIN);
        table.put("PLUGIN_AUTH_REVIEW_NOT_READY", NONE);
        table.put("PLUGIN_RATE_SUBMIT_LIMITED", RETRY_LATER);
        table.put("PLUGIN_RATE_REPORT_LIMITED", RETRY_LATER);
        table.put("PLUGIN_RATE_SCAN_LIMITED", RETRY_LATER);
        // 异步扫描终态
        table.put("PLUGIN_SCAN_RED_LINE", NONE);
        table.put("PLUGIN_SCAN_FAILED", RETRY_LATER);
        table.put("PLUGIN_SCAN_INVALID_REPORT", NONE);
        return Collections.unmodifiableMap(table);
    }

    /** 落到 {@code details} 里的字符串值（就是枚举名）。 */
    public String code() {
        return name();
    }

    /** 8 个合法取值的冻结集合（前端联合类型同一批值）。 */
    public static Set<String> allowedCodes() {
        return CODES;
    }

    /** 该字符串是否是 8 个合法取值之一（用于校验外部传入的 guidance）。 */
    public static boolean isKnownCode(String raw) {
        return raw != null && CODES.contains(raw);
    }

    /**
     * §7.4.1 的 {@code errorCode → guidance} 判定。
     *
     * <p>未知码兜底 {@link #NONE}：宁可少给一个自助动作，也不猜一个错误动作。
     */
    public static PluginErrorGuidance forErrorCode(String errorCode) {
        if (errorCode == null) {
            return NONE;
        }
        return BY_ERROR_CODE.getOrDefault(errorCode, NONE);
    }

    /** {@link #forErrorCode(String)} 的字符串形式，便于直接塞进 {@code details}。 */
    public static String codeForErrorCode(String errorCode) {
        return forErrorCode(errorCode).code();
    }
}
