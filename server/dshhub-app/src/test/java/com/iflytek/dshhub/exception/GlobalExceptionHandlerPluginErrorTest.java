package com.iflytek.dshhub.exception;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.metrics.DSHHubMetrics;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.security.SensitiveLogSanitizer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * T04 / design §7.4.1 落地硬规则 1：插件错误只有一个渲染点。
 *
 * <p>用真实 HTTP 表面（MockMvc + 真实 Jackson 序列化）断言三件事：
 * <ol>
 *   <li>HTTP 状态由冻结的 {@code httpStatusOf} 决定：400 / 401 / 403 / 409 / 413 / 422；</li>
 *   <li>body 是 §7.3 的裸 {@code PluginError}（不是 {@code ApiResponse} 信封），
 *       带 {@code errorCode} 与 {@code details.guidance}；</li>
 *   <li>{@code message} 只能是本地化兜底文案：解析不到时为 {@code null}，
 *       <b>绝不回显 i18n key、堆栈或内部细节</b>。</li>
 * </ol>
 *
 * <p>同时补齐回归保护 8 / 9 的 HTTP 层断言（git 夹带 {@code path}、npm 夹带 {@code version} → 400）。
 */
class GlobalExceptionHandlerPluginErrorTest {

    private static final String VERSION_EXISTS_TEXT = "该版本已存在，请先在仓库中升级版本号再提交";

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        StaticMessageSource messageSource = new StaticMessageSource();
        // 只给 versionExists 配一条文案，用来证明「能解析就回显文案」「解析不到就 null」两种行为。
        // 注册到所有可用 locale：MockMvc 下 LocaleContextHolder 的取值来自 request locale，
        // 与 JVM 默认值未必相同，这里不猜具体是哪一个。
        for (Locale available : Locale.getAvailableLocales()) {
            messageSource.addMessage("plugin.error.versionExists", available, VERSION_EXISTS_TEXT);
        }
        RequestIdAccessor requestIdAccessor = new RequestIdAccessor();
        ApiResponseFactory responseFactory = new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC), requestIdAccessor);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(responseFactory,
                mock(SensitiveLogSanitizer.class), mock(DSHHubMetrics.class), requestIdAccessor);
        mockMvc = MockMvcBuilders.standaloneSetup(new PluginProbeController())
                .setControllerAdvice(handler)
                .build();
    }

    @Test
    @DisplayName("400: visibility missing/invalid -> PLUGIN_VALIDATION_VISIBILITY_INVALID with guidance NONE")
    void visibilityInvalid() throws Exception {
        mockMvc.perform(get("/probe/visibility-invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("plugin.error.visibilityInvalid"))
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_VALIDATION_VISIBILITY_INVALID"))
                .andExpect(jsonPath("$.details.guidance").value("NONE"))
                .andExpect(jsonPath("$.details.field").value("visibility"))
                .andExpect(jsonPath("$.details.allowedValues.length()").value(3))
                // 没有翻译时 message 为 null：绝不回显 i18n key、堆栈或内部细节。
                .andExpect(jsonPath("$.message").value(nullValue()))
                .andExpect(content().string(not(containsString("Exception"))));
    }

    @Test
    @DisplayName("400: git carries an unsupported field -> PLUGIN_GIT_FIELD_NOT_SUPPORTED (regression 8)")
    void gitFieldNotSupported() throws Exception {
        mockMvc.perform(get("/probe/git-field-not-supported"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_GIT_FIELD_NOT_SUPPORTED"))
                .andExpect(jsonPath("$.details.forbiddenFields[0]").value("path"))
                .andExpect(jsonPath("$.details.guidance").value("NONE"));
    }

    @Test
    @DisplayName("400: npm carries a version -> PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED (regression 9)")
    void npmVersionFieldNotSupported() throws Exception {
        mockMvc.perform(get("/probe/npm-version-field-not-supported"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED"))
                .andExpect(jsonPath("$.details.forbiddenFields[0]").value("version"))
                .andExpect(jsonPath("$.details.guidance").value("NONE"));
    }

    @Test
    @DisplayName("401: unauthenticated keeps the plugin error body")
    void unauthenticated() throws Exception {
        mockMvc.perform(get("/probe/unauthenticated"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_UNAUTHENTICATED"))
                .andExpect(jsonPath("$.details.guidance").value("NONE"));
    }

    @Test
    @DisplayName("403: publishDisabled carries reasonCode=publishDisabled")
    void publishDisabled() throws Exception {
        mockMvc.perform(get("/probe/publish-disabled"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_PUBLISH_DISABLED"))
                .andExpect(jsonPath("$.details.reasonCode").value("publishDisabled"))
                .andExpect(jsonPath("$.details.guidance").value("CONTACT_ADMIN"));
    }

    @Test
    @DisplayName("403: reviewNotReady carries reasonCode=reviewNotReady")
    void reviewNotReady() throws Exception {
        mockMvc.perform(get("/probe/review-not-ready"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_REVIEW_NOT_READY"))
                .andExpect(jsonPath("$.details.reasonCode").value("reviewNotReady"))
                .andExpect(jsonPath("$.details.guidance").value("NONE"));
    }

    @Test
    @DisplayName("409: versionExists for git keeps sourceType=git and the git wording")
    void versionExistsGit() throws Exception {
        mockMvc.perform(get("/probe/version-exists-git"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_CONFLICT_VERSION_EXISTS"))
                .andExpect(jsonPath("$.details.sourceType").value("git"))
                .andExpect(jsonPath("$.details.existingStatus").value("LISTED"))
                .andExpect(jsonPath("$.details.guidance").value("BUMP_VERSION"))
                .andExpect(jsonPath("$.message").value(VERSION_EXISTS_TEXT));
    }

    @Test
    @DisplayName("409: versionExists for npm keeps sourceType=npm so the npm wording is picked")
    void versionExistsNpm() throws Exception {
        mockMvc.perform(get("/probe/version-exists-npm"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_CONFLICT_VERSION_EXISTS"))
                .andExpect(jsonPath("$.details.sourceType").value("npm"))
                .andExpect(jsonPath("$.details.guidance").value("BUMP_VERSION"));
    }

    @Test
    @DisplayName("413: oversized archive")
    void archiveTooLarge() throws Exception {
        mockMvc.perform(get("/probe/archive-too-large"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_ARCHIVE_TOO_LARGE"))
                .andExpect(jsonPath("$.details.actualBytes").value(52428801))
                .andExpect(jsonPath("$.details.limitBytes").value(52428800))
                .andExpect(jsonPath("$.details.guidance").value("FIX_ARCHIVE"));
    }

    @Test
    @DisplayName("422: invalid package")
    void invalidPackage() throws Exception {
        mockMvc.perform(get("/probe/invalid-package"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING"))
                .andExpect(jsonPath("$.details.sourceType").value("zip"))
                .andExpect(jsonPath("$.details.guidance").value("FIX_PACKAGE_JSON"));
    }

    @Test
    @DisplayName("the plugin error body is not wrapped in the ApiResponse envelope")
    void noEnvelope() throws Exception {
        mockMvc.perform(get("/probe/publish-disabled"))
                .andExpect(jsonPath("$.code").doesNotExist())
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.details").isMap());
    }

    /** 探针端点：只抛异常，绝不手写错误体（硬规则 1 的正例）。 */
    @RestController
    static class PluginProbeController {

        @GetMapping("/probe/visibility-invalid")
        void visibilityInvalid() {
            throw new PluginApiException("PLUGIN_VALIDATION_VISIBILITY_INVALID",
                    "plugin.error.visibilityInvalid",
                    details("NONE", "field", "visibility",
                            "allowedValues", List.of("PUBLIC", "NAMESPACE_ONLY", "PRIVATE")));
        }

        @GetMapping("/probe/git-field-not-supported")
        void gitFieldNotSupported() {
            throw new PluginApiException("PLUGIN_GIT_FIELD_NOT_SUPPORTED",
                    "plugin.error.gitFieldNotSupported",
                    details("NONE", "forbiddenFields", List.of("path")));
        }

        @GetMapping("/probe/npm-version-field-not-supported")
        void npmVersionFieldNotSupported() {
            throw new PluginApiException("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED",
                    "plugin.error.versionFieldNotSupported",
                    details("NONE", "forbiddenFields", List.of("version")));
        }

        @GetMapping("/probe/unauthenticated")
        void unauthenticated() {
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated",
                    details("NONE"));
        }

        @GetMapping("/probe/publish-disabled")
        void publishDisabled() {
            throw new PluginApiException("PLUGIN_AUTH_PUBLISH_DISABLED",
                    "plugin.error.uploadSourceDisabled",
                    details("CONTACT_ADMIN", "reasonCode", "publishDisabled"));
        }

        @GetMapping("/probe/review-not-ready")
        void reviewNotReady() {
            throw new PluginApiException("PLUGIN_AUTH_REVIEW_NOT_READY",
                    "plugin.error.uploadSourceDisabled",
                    details("NONE", "reasonCode", "reviewNotReady"));
        }

        @GetMapping("/probe/version-exists-git")
        void versionExistsGit() {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS",
                    "plugin.error.versionExists",
                    details("BUMP_VERSION", "packageName", "demo", "version", "1.0.0",
                            "sourceType", "git", "existingStatus", "LISTED"));
        }

        @GetMapping("/probe/version-exists-npm")
        void versionExistsNpm() {
            throw new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS",
                    "plugin.error.versionExists",
                    details("BUMP_VERSION", "packageName", "demo", "version", "1.0.0",
                            "sourceType", "npm", "existingStatus", "LISTED"));
        }

        @GetMapping("/probe/archive-too-large")
        void archiveTooLarge() {
            throw new PluginApiException("PLUGIN_ARCHIVE_TOO_LARGE", "plugin.error.archiveTooLarge",
                    details("FIX_ARCHIVE", "actualBytes", 52428801L, "limitBytes", 52428800L));
        }

        @GetMapping("/probe/invalid-package")
        void invalidPackage() {
            throw new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                    "plugin.error.invalidPackage", details("FIX_PACKAGE_JSON", "sourceType", "zip"));
        }

        private static Map<String, Object> details(String guidance, Object... pairs) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (int index = 0; index < pairs.length; index += 2) {
                map.put(String.valueOf(pairs[index]), pairs[index + 1]);
            }
            map.put("guidance", guidance);
            return map;
        }
    }
}
