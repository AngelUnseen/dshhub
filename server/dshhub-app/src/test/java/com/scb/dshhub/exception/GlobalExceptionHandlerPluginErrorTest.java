package com.scb.dshhub.exception;

import com.scb.dshhub.domain.shared.exception.DomainUnauthenticatedException;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.security.SensitiveLogSanitizer;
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
 *   <li>HTTP 状态由异常类型决定：400 / 401 / 403 / 409 / 413（原 422 桶已按语义拆到 400 与 502/503）；</li>
 *   <li>body 是统一的 {@code ApiResponse} 信封，{@code errorCode} 与 {@code details}
 *       落在信封字段上——插件侧不再有裸 {@code PluginError} 响应体；</li>
 *   <li><b>服务端不下发 {@code guidance}</b>：可自修动作由前端
 *       {@code plugin-error-codes.ts} 的码→动作表单一持有，服务端只给稳定码与业务明细。</li>
 *   <li>{@code msg} 只能是本地化文案：解析不到时为 {@code null}，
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
    @DisplayName("400: visibility missing/invalid -> PLUGIN_VALIDATION_VISIBILITY_INVALID")
    void visibilityInvalid() throws Exception {
        mockMvc.perform(get("/probe/visibility-invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_VALIDATION_VISIBILITY_INVALID"))
                .andExpect(jsonPath("$.details.field").value("visibility"))
                .andExpect(jsonPath("$.details.allowedValues.length()").value(3))
                // 没有翻译时 message 为 null：绝不回显 i18n key、堆栈或内部细节。
                .andExpect(jsonPath("$.msg").value(nullValue()))
                .andExpect(content().string(not(containsString("Exception"))));
    }

    @Test
    @DisplayName("400: git carries an unsupported field -> PLUGIN_GIT_FIELD_NOT_SUPPORTED (regression 8)")
    void gitFieldNotSupported() throws Exception {
        mockMvc.perform(get("/probe/git-field-not-supported"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_GIT_FIELD_NOT_SUPPORTED"))
                .andExpect(jsonPath("$.details.forbiddenFields[0]").value("path"));
    }

    @Test
    @DisplayName("400: npm carries a version -> PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED (regression 9)")
    void npmVersionFieldNotSupported() throws Exception {
        mockMvc.perform(get("/probe/npm-version-field-not-supported"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED"))
                .andExpect(jsonPath("$.details.forbiddenFields[0]").value("version"));
    }

    @Test
    @DisplayName("401: unauthenticated keeps the shared envelope")
    void unauthenticated() throws Exception {
        mockMvc.perform(get("/probe/unauthenticated"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_UNAUTHENTICATED"));
    }

    @Test
    @DisplayName("403: publishDisabled carries reasonCode=publishDisabled")
    void publishDisabled() throws Exception {
        mockMvc.perform(get("/probe/publish-disabled"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_PUBLISH_DISABLED"))
                .andExpect(jsonPath("$.details.reasonCode").value("publishDisabled"));
    }

    @Test
    @DisplayName("403: reviewNotReady carries reasonCode=reviewNotReady")
    void reviewNotReady() throws Exception {
        mockMvc.perform(get("/probe/review-not-ready"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_REVIEW_NOT_READY"))
                .andExpect(jsonPath("$.details.reasonCode").value("reviewNotReady"));
    }

    @Test
    @DisplayName("409: versionExists for git keeps sourceType=git and the git wording")
    void versionExistsGit() throws Exception {
        mockMvc.perform(get("/probe/version-exists-git"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_CONFLICT_VERSION_EXISTS"))
                .andExpect(jsonPath("$.details.sourceType").value("git"))
                .andExpect(jsonPath("$.details.existingStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.msg").value(VERSION_EXISTS_TEXT));
    }

    @Test
    @DisplayName("409: versionExists for npm keeps sourceType=npm so the npm wording is picked")
    void versionExistsNpm() throws Exception {
        mockMvc.perform(get("/probe/version-exists-npm"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_CONFLICT_VERSION_EXISTS"))
                .andExpect(jsonPath("$.details.sourceType").value("npm"));
    }

    @Test
    @DisplayName("413: oversized archive")
    void archiveTooLarge() throws Exception {
        mockMvc.perform(get("/probe/archive-too-large"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_ARCHIVE_TOO_LARGE"))
                .andExpect(jsonPath("$.details.actualBytes").value(52428801))
                .andExpect(jsonPath("$.details.limitBytes").value(52428800));
    }

    @Test
    @DisplayName("400: invalid package (was 422 before the bucket split)")
    void invalidPackage() throws Exception {
        mockMvc.perform(get("/probe/invalid-package"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING"))
                .andExpect(jsonPath("$.details.sourceType").value("zip"));
    }

    @Test
    @DisplayName("the plugin error body is the shared ApiResponse envelope, not a bare object")
    void wrappedInEnvelope() throws Exception {
        mockMvc.perform(get("/probe/publish-disabled"))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_PUBLISH_DISABLED"))
                .andExpect(jsonPath("$.details").isMap())
                // 停发 guidance：服务端再下发一份就等于维护第二份逐码表，两份漂移时
                // 前端会按服务端值渲染出自己不认识的按钮，且没有守卫能拦住这种漂移。
                .andExpect(jsonPath("$.details.guidance").doesNotExist())
                // 旧的裸错误体字段已彻底下线，前端不能再按 error 分支
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.message").doesNotExist());
    }

    /** 探针端点：只抛异常，绝不手写错误体（硬规则 1 的正例）。 */
    @RestController
    static class PluginProbeController {

        @GetMapping("/probe/visibility-invalid")
        void visibilityInvalid() {
            throw new DomainBadRequestException("plugin.error.visibilityInvalid", "PLUGIN_VALIDATION_VISIBILITY_INVALID", details("field", "visibility",
                            "allowedValues", List.of("PUBLIC", "NAMESPACE_ONLY", "PRIVATE")));
        }

        @GetMapping("/probe/git-field-not-supported")
        void gitFieldNotSupported() {
            throw new DomainBadRequestException("plugin.error.gitFieldNotSupported", "PLUGIN_GIT_FIELD_NOT_SUPPORTED", details("forbiddenFields", List.of("path")));
        }

        @GetMapping("/probe/npm-version-field-not-supported")
        void npmVersionFieldNotSupported() {
            throw new DomainBadRequestException("plugin.error.versionFieldNotSupported", "PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED", details("forbiddenFields", List.of("version")));
        }

        @GetMapping("/probe/unauthenticated")
        void unauthenticated() {
            throw new DomainUnauthenticatedException("plugin.error.unauthenticated", "PLUGIN_AUTH_UNAUTHENTICATED", Map.of());
        }

        @GetMapping("/probe/publish-disabled")
        void publishDisabled() {
            throw new DomainForbiddenException("plugin.error.uploadSourceDisabled", "PLUGIN_AUTH_PUBLISH_DISABLED", details("reasonCode", "publishDisabled"));
        }

        @GetMapping("/probe/review-not-ready")
        void reviewNotReady() {
            throw new DomainForbiddenException("plugin.error.uploadSourceDisabled", "PLUGIN_AUTH_REVIEW_NOT_READY", details("reasonCode", "reviewNotReady"));
        }

        @GetMapping("/probe/version-exists-git")
        void versionExistsGit() {
            throw new DomainConflictException("plugin.error.versionExists", "PLUGIN_CONFLICT_VERSION_EXISTS", details("packageName", "demo", "version", "1.0.0",
                            "sourceType", "git", "existingStatus", "PUBLISHED"));
        }

        @GetMapping("/probe/version-exists-npm")
        void versionExistsNpm() {
            throw new DomainConflictException("plugin.error.versionExists", "PLUGIN_CONFLICT_VERSION_EXISTS", details("packageName", "demo", "version", "1.0.0",
                            "sourceType", "npm", "existingStatus", "PUBLISHED"));
        }

        @GetMapping("/probe/archive-too-large")
        void archiveTooLarge() {
            throw new DomainPayloadTooLargeException("plugin.error.archiveTooLarge", "PLUGIN_ARCHIVE_TOO_LARGE", details("actualBytes", 52428801L, "limitBytes", 52428800L));
        }

        @GetMapping("/probe/invalid-package")
        void invalidPackage() {
            throw new DomainBadRequestException("plugin.error.invalidPackage", "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING", details("sourceType", "zip"));
        }

        private static Map<String, Object> details(Object... pairs) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (int index = 0; index < pairs.length; index += 2) {
                map.put(String.valueOf(pairs[index]), pairs[index + 1]);
            }
            return map;
        }
    }
}
