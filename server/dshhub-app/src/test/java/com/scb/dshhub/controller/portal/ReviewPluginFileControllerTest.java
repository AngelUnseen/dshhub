package com.scb.dshhub.controller.portal;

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

import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.GovernanceWorkflowAppService;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 审核页单文件接口（{@code GET /api/web/reviews/{id}/file}）的插件分支。
 *
 * <p>与技能侧共用同一路径与 {@code path}/{@code preview} 参数；插件预览需要区分二进制文件。
 */
class ReviewPluginFileControllerTest {

    private static final Long REVIEW_ID = 11L;
    private static final String PATH = "evil.html";
    private static final byte[] TEXT = "<html>review text</html>".getBytes(StandardCharsets.UTF_8);

    private final GovernanceWorkflowAppService workflow = mock(GovernanceWorkflowAppService.class);
    private final ApiResponseFactory responses = new ApiResponseFactory(new StaticMessageSource(),
            Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC), mock(RequestIdAccessor.class));
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        var controller = new ReviewController(workflow, responses);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void pluginPreviewReturnsTextBytesWithSecurityHeaders() throws Exception {
        StagedFileEntry entry = new StagedFileEntry(PATH, TEXT.length, false, false);
        when(workflow.getReviewFile(eq(REVIEW_ID), eq(PATH), eq("admin"), any(), eq(true)))
                .thenReturn(new GovernanceWorkflowAppService.ReviewFileResult(
                        new ReviewPluginDetailAppService.StagedFilePayload(entry, TEXT, false, "text/plain"), null));

        mockMvc.perform(get("/api/web/reviews/11/file").param("path", PATH).param("preview", "true")
                        .requestAttr("userId", "admin").requestAttr("userNsRoles", Map.of()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(TEXT));
    }

    @Test
    void pluginPreviewReturnsBinaryMetadataInsteadOfBytes() throws Exception {
        StagedFileEntry entry = new StagedFileEntry("logo.png", 4, true, false);
        when(workflow.getReviewFile(eq(REVIEW_ID), eq("logo.png"), eq("admin"), any(), eq(true)))
                .thenReturn(new GovernanceWorkflowAppService.ReviewFileResult(
                        new ReviewPluginDetailAppService.StagedFilePayload(
                                entry, new byte[]{1, 2, 3, 4}, true, "application/octet-stream"), null));

        mockMvc.perform(get("/api/web/reviews/11/file").param("path", "logo.png").param("preview", "true")
                        .requestAttr("userId", "admin").requestAttr("userNsRoles", Map.of()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.binary").value(true))
                .andExpect(jsonPath("$.detectedType").value("application/octet-stream"))
                .andExpect(jsonPath("$.path").value("logo.png"))
                .andExpect(jsonPath("$.size").value(4))
                .andExpect(jsonPath("$.sensitive").doesNotExist());
    }

    @Test
    void pluginDownloadReturnsRawBytesAtTheSameEndpoint() throws Exception {
        StagedFileEntry entry = new StagedFileEntry("logo.png", 4, true, false);
        byte[] bytes = new byte[]{1, 2, 3, 4};
        when(workflow.getReviewFile(eq(REVIEW_ID), eq("logo.png"), eq("admin"), any(), eq(false)))
                .thenReturn(new GovernanceWorkflowAppService.ReviewFileResult(
                        new ReviewPluginDetailAppService.StagedFilePayload(
                                entry, bytes, true, "application/octet-stream"), null));

        byte[] body = mockMvc.perform(get("/api/web/reviews/11/file").param("path", "logo.png")
                        .requestAttr("userId", "admin").requestAttr("userNsRoles", Map.of()))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(body).isEqualTo(bytes);
    }
}
