package com.scb.dshhub.controller.portal;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.exception.GlobalExceptionHandler;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.security.SensitiveLogSanitizer;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * T12 的 HTTP 层断言（S1 / S2 / S3 / S8 / S9 的控制器面）：
 *
 * <ul>
 *   <li><b>S1</b>：三端点响应头三件套（nosniff + CSP sandbox + no-store）缺一即失败；</li>
 *   <li><b>S2</b>：{@code evil.html} 返回 {@code text/plain} 且 body 逐字节相等；</li>
 *   <li><b>S3</b>：下载端点 octet-stream + attachment + nosniff；</li>
 *   <li><b>S8（HTTP 层抽样）</b>：未登录 401、普通成员 403；</li>
 *   <li><b>S9</b>：篡改 → 409 + 空 body（§7.6.4：不返回任何字节）。</li>
 * </ul>
 */
class PluginSubmitFileControllerTest {

    private static final Long SUBMISSION_ID = 11L;
    private static final String PATH = "evil.html";
    private static final byte[] TEXT = "<html>review text</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private static final ArchiveLimits LIMITS = new ArchiveLimits(500, 10_000, 1000, 512, 100, 4096);
    private static final StagedFileEntry ENTRY = new StagedFileEntry(PATH, TEXT.length, false, false);

    private final ReviewPluginDetailAppService pluginReviewDetails = mock(ReviewPluginDetailAppService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        StaticMessageSource messageSource = new StaticMessageSource();
        var responses = new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC), new RequestIdAccessor());
        var handler = new GlobalExceptionHandler(responses, mock(SensitiveLogSanitizer.class),
                mock(DSHHubMetrics.class), new RequestIdAccessor());
        var controller = new PluginSubmitFileController(pluginReviewDetails, responses);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(handler)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void loginAsAdmin() {
        loginAs(new PlatformPrincipal("admin", "Admin", null, null, null, Set.of()), "admin");
    }

    private static void loginAs(PlatformPrincipal principal, String name) {
        SecurityContextHolder.getContext()
                .setAuthentication(new TestingAuthenticationToken(principal, null, "ROLE_USER"));
    }

    @Test
    @DisplayName("S1: the listing endpoint carries the security header trio")
    void listingCarriesSecurityHeaders() throws Exception {
        loginAsAdmin();
        when(pluginReviewDetails.listVersion(eq(SUBMISSION_ID), any(), any(), any())).thenReturn(new StagedFileListing(
                SUBMISSION_ID, "abc123", Instant.parse("2026-12-01T00:00:00Z"), 1, TEXT.length,
                LIMITS, List.of(ENTRY)));

        mockMvc.perform(get("/api/v1/plugins/versions/11/files"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.sha512").value("abc123"))
                .andExpect(jsonPath("$.limits.maxTextBytes").value(512))
                .andExpect(jsonPath("$.entries[0].path").value(PATH));
    }

    @Test
    @DisplayName("S2: evil.html is returned as text/plain with byte-identical body and the header trio")
    void htmlFileIsReturnedAsPlainTextWithIdenticalBytes() throws Exception {
        loginAsAdmin();
        when(pluginReviewDetails.readVersionText(eq(SUBMISSION_ID), eq(PATH), any(), any(), any())).thenReturn(
                new ReviewPluginDetailAppService.StagedFilePayload(ENTRY, TEXT, false, "text/plain"));

        byte[] body = mockMvc.perform(get("/api/v1/plugins/versions/11/files/content")
                        .queryParam("path", PATH))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/plain;charset=UTF-8"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(body).isEqualTo(TEXT);
    }

    @Test
    @DisplayName("S3: the download endpoint forces octet-stream + attachment + nosniff")
    void downloadForcesOctetStreamAndAttachment() throws Exception {
        loginAsAdmin();
        when(pluginReviewDetails.openVersionDownload(eq(SUBMISSION_ID), eq(PATH), any(), any(), any())).thenReturn(
                new ReviewPluginDetailAppService.StagedFilePayload(ENTRY, TEXT, true, "application/octet-stream"));

        mockMvc.perform(get("/api/v1/plugins/versions/11/files/download")
                        .queryParam("path", PATH))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename*=UTF-8''evil.html"));
    }

    @Test
    @DisplayName("S8: anonymous callers get 401 before the service is consulted")
    void anonymousCallersAreRejectedWith401() throws Exception {
        mockMvc.perform(get("/api/v1/plugins/versions/11/files"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.msg").value("error.auth.required"));
        org.mockito.Mockito.verifyNoInteractions(pluginReviewDetails);
    }

    @Test
    @DisplayName("S8: plain namespace members are rejected 403 by the service")
    void plainMembersAreRejectedWith403() throws Exception {
        loginAs(new PlatformPrincipal("member", "Member", null, null, null, Set.of()), "member");
        when(pluginReviewDetails.listVersion(eq(SUBMISSION_ID), any(), any(), any())).thenThrow(new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of()));

        mockMvc.perform(get("/api/v1/plugins/versions/11/files"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_AUTH_NO_PERMISSION"));
    }

    @Test
    @DisplayName("S9: tampered staged packages answer 409 with an empty body")
    void tamperedPackageAnswersEmptyBody409() throws Exception {
        loginAsAdmin();
        when(pluginReviewDetails.readVersionText(eq(SUBMISSION_ID), eq(PATH), any(), any(), any())).thenThrow(
                new DomainConflictException("plugin.error.stagedPackageMismatch", "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of("versionId", SUBMISSION_ID,
                                "expectedSha512Prefix", "aaaaaaaaaaaaaaaa",
                                "actualSha512Prefix", "bbbbbbbbbbbbbbbb")));

        String body = mockMvc.perform(get("/api/v1/plugins/versions/11/files/content")
                        .queryParam("path", PATH))
                .andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).isEmpty();
    }

    @Test
    @DisplayName("S5 at the HTTP layer: traversal query params answer 400 from the service guard")
    void traversalParamsAreRejectedWith400() throws Exception {
        loginAsAdmin();
        when(pluginReviewDetails.readVersionText(any(), eq("../../etc/passwd"), any(), any(), any())).thenThrow(
                new DomainBadRequestException("plugin.error.stagedFilePathInvalid", "PLUGIN_FILE_PATH_INVALID", Map.of()));

        mockMvc.perform(get("/api/v1/plugins/versions/11/files/content")
                        .queryParam("path", "../../etc/passwd"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PLUGIN_FILE_PATH_INVALID"));
    }
}
