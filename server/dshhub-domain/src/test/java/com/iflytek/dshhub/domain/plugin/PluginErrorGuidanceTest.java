package com.iflytek.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T04：{@code details.guidance} 的<b>单一定义</b>守卫（design §7.4.1）。
 *
 * <p>前端 {@code plugin-error-codes.ts} 的「guidance → 动作」映射按这 8 个字面量写死，
 * 服务端飘一个值前端就静默落到默认动作——与 design §16 S22 要根除的故障同类，
 * 只是方向相反（这次是服务端在制造不稳定的契约值）。因此这里逐码钉住：
 * <ol>
 *   <li>枚举恰好 8 个取值，与前端联合类型同一批；</li>
 *   <li>表里覆盖全部 54 个冻结 {@code errorCode}，且与 §7.4.1 逐码一致；</li>
 *   <li>每个 {@link PluginApiException} 的 {@code details.guidance} 都 ∈ 枚举，
 *       且等于逐码表的值（构造时就校验，写错当场失败）。</li>
 * </ol>
 *
 * <p>下面的 {@code EXPECTED} 是从 design §7.4.1 抄下来的独立副本，<b>故意不与生产实现共用</b>：
 * 共用就没有校验意义了。
 */
class PluginErrorGuidanceTest {

    /** design §7.4.1 逐码 guidance（独立副本，抄自设计文档）。 */
    private static final Map<String, String> EXPECTED = expectedTable();

    private static Map<String, String> expectedTable() {
        Map<String, String> table = new LinkedHashMap<>();
        // A. 包与元数据
        table.put("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING", "FIX_PACKAGE_JSON");
        table.put("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID", "FIX_PACKAGE_JSON");
        table.put("PLUGIN_VALIDATION_BUNDLE_DECL_MISSING", "FIX_PACKAGE_JSON");
        table.put("PLUGIN_VALIDATION_ICON_INVALID", "FIX_PACKAGE_JSON");
        table.put("PLUGIN_VALIDATION_NAME_MISMATCH", "NONE");
        table.put("PLUGIN_VALIDATION_VERSION_MISMATCH", "NONE");
        table.put("PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED", "NONE");
        table.put("PLUGIN_VALIDATION_VISIBILITY_INVALID", "NONE");
        // B. 冲突
        table.put("PLUGIN_CONFLICT_VERSION_EXISTS", "BUMP_VERSION");
        table.put("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", "CONTACT_OWNER");
        table.put("PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED", "CONTACT_ADMIN");
        table.put("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED", "CONTACT_ADMIN");
        table.put("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT", "NONE");
        table.put("PLUGIN_CONFLICT_VERSION_NOT_YANKABLE", "NONE");
        table.put("PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE", "NONE");
        table.put("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE", "NONE");
        table.put("PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING", "CONTACT_ADMIN");
        table.put("PLUGIN_CONFLICT_NOT_REMOVED", "NONE");
        table.put("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", "CONTACT_ADMIN");
        table.put("PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING", "NONE");
        // C. Git
        table.put("PLUGIN_GIT_FIELD_NOT_SUPPORTED", "NONE");
        table.put("PLUGIN_GIT_HOST_NOT_ALLOWED", "CONTACT_ADMIN");
        table.put("PLUGIN_GIT_UNREACHABLE", "RETRY_LATER");
        table.put("PLUGIN_GIT_AUTH_FAILED", "CONTACT_ADMIN");
        table.put("PLUGIN_GIT_REPO_NOT_FOUND", "NONE");
        table.put("PLUGIN_GIT_DEFAULT_BRANCH_MISSING", "NONE");
        table.put("PLUGIN_GIT_COMMIT_UNRESOLVED", "RETRY_LATER");
        table.put("PLUGIN_GIT_PACKAGE_NOT_FOUND", "NONE");
        // D. npm
        table.put("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED", "NONE");
        table.put("PLUGIN_NPM_PACKAGE_NOT_FOUND", "NONE");
        table.put("PLUGIN_NPM_UNAUTHORIZED", "CONTACT_ADMIN");
        table.put("PLUGIN_NPM_REGISTRY_UNREACHABLE", "RETRY_LATER");
        table.put("PLUGIN_NPM_PRERELEASE_ONLY", "NONE");
        table.put("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED", "RETRY_LATER");
        // E. 归档与暂存文件
        table.put("PLUGIN_ARCHIVE_TOO_LARGE", "FIX_ARCHIVE");
        table.put("PLUGIN_ARCHIVE_UNSAFE", "FIX_ARCHIVE");
        table.put("PLUGIN_ARCHIVE_LIMIT_EXCEEDED", "NONE");
        table.put("PLUGIN_FILE_SUBMISSION_NOT_FOUND", "NONE");
        table.put("PLUGIN_FILE_PATH_INVALID", "NONE");
        table.put("PLUGIN_FILE_NOT_FOUND", "NONE");
        table.put("PLUGIN_FILE_TOO_LARGE", "NONE");
        table.put("PLUGIN_FILE_PACKAGE_PURGED", "NONE");
        table.put("PLUGIN_FILE_BROWSE_DISABLED", "CONTACT_ADMIN");
        // F. 鉴权与限流
        table.put("PLUGIN_AUTH_UNAUTHENTICATED", "NONE");
        table.put("PLUGIN_AUTH_NO_PERMISSION", "NONE");
        table.put("PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED", "CONTACT_ADMIN");
        table.put("PLUGIN_AUTH_PUBLISH_DISABLED", "CONTACT_ADMIN");
        table.put("PLUGIN_AUTH_REVIEW_NOT_READY", "NONE");
        table.put("PLUGIN_RATE_SUBMIT_LIMITED", "RETRY_LATER");
        table.put("PLUGIN_RATE_REPORT_LIMITED", "RETRY_LATER");
        table.put("PLUGIN_RATE_SCAN_LIMITED", "RETRY_LATER");
        // 异步扫描终态
        table.put("PLUGIN_SCAN_RED_LINE", "NONE");
        table.put("PLUGIN_SCAN_FAILED", "RETRY_LATER");
        table.put("PLUGIN_SCAN_INVALID_REPORT", "NONE");
        return table;
    }

    @Test
    @DisplayName("defines exactly the eight documented actions the frontend switches on")
    void definesExactlyEightActions() {
        assertThat(PluginErrorGuidance.values()).hasSize(8);
        assertThat(PluginErrorGuidance.allowedCodes()).containsExactlyInAnyOrder(
                "BUMP_VERSION", "RENAME_PACKAGE", "CONTACT_OWNER", "FIX_PACKAGE_JSON",
                "FIX_ARCHIVE", "RETRY_LATER", "CONTACT_ADMIN", "NONE");
        // 每个取值的 code() 就是枚举名，前后端用同一批字面量。
        for (PluginErrorGuidance guidance : PluginErrorGuidance.values()) {
            assertThat(guidance.code()).isEqualTo(guidance.name());
        }
    }

    @Test
    @DisplayName("matches design §7.4.1 for every frozen errorCode, and covers all of them")
    void matchesTheDesignTableForEveryFrozenCode() {
        assertThat(EXPECTED.keySet()).isEqualTo(PluginMarketContract.ALL_ERROR_CODES);

        for (String errorCode : PluginMarketContract.ALL_ERROR_CODES) {
            assertThat(PluginErrorGuidance.codeForErrorCode(errorCode))
                    .as("guidance of %s", errorCode)
                    .isEqualTo(EXPECTED.get(errorCode));
        }
    }

    @Test
    @DisplayName("every PluginApiException carries a guidance from the enum matching the table")
    void everyExceptionCarriesTheCanonicalGuidance() {
        for (String errorCode : PluginMarketContract.ALL_ERROR_CODES) {
            PluginApiException exception = new PluginApiException(errorCode, "plugin.error.unknown", Map.of());

            Object guidance = exception.details().get(PluginErrorGuidance.DETAILS_KEY);
            assertThat(guidance).as("guidance key of %s", errorCode).isNotNull();
            assertThat(PluginErrorGuidance.isKnownCode(String.valueOf(guidance)))
                    .as("%s guidance %s must be one of the eight actions", errorCode, guidance)
                    .isTrue();
            assertThat(guidance).isEqualTo(EXPECTED.get(errorCode));
        }
    }

    @Test
    @DisplayName("an explicit but misspelt guidance fails fast instead of reaching the client")
    void rejectsUnknownGuidanceLiteral() {
        Map<String, Object> details = Map.of("guidance", "contact_admin");

        assertThatThrownBy(() -> new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
                "plugin.error.packageNameTaken", details))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("details.guidance is not one of");
    }

    @Test
    @DisplayName("an explicit guidance that contradicts §7.4.1 fails fast (no contextual drift)")
    void rejectsGuidanceThatDriftsFromTheTable() {
        Map<String, Object> details = Map.of("guidance", "CONTACT_ADMIN");

        assertThatThrownBy(() -> new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS",
                "plugin.error.versionExists", details))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drifts from design §7.4.1");
    }

    @Test
    @DisplayName("keeps the caller's own detail fields and never drops them when normalising")
    void keepsCallerDetails() {
        PluginApiException exception = new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS",
                "plugin.error.versionExists",
                Map.of("packageName", "@acme/demo", "sourceType", "npm"));

        assertThat(exception.details()).containsEntry("packageName", "@acme/demo");
        assertThat(exception.details()).containsEntry("sourceType", "npm");
        assertThat(exception.details()).containsEntry(PluginErrorGuidance.DETAILS_KEY, "BUMP_VERSION");
    }

    @Test
    @DisplayName("unknown or missing errorCode degrades to NONE rather than guessing an action")
    void unknownCodeDegradesToNone() {
        assertThat(PluginErrorGuidance.forErrorCode(null)).isEqualTo(PluginErrorGuidance.NONE);
        assertThat(PluginErrorGuidance.forErrorCode("PLUGIN_FUTURE_CODE")).isEqualTo(PluginErrorGuidance.NONE);
        assertThat(Set.of("NONE")).contains(PluginErrorGuidance.codeForErrorCode("PLUGIN_FUTURE_CODE"));
    }
}
