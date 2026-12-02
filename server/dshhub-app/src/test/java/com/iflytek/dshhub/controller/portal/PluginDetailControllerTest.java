package com.iflytek.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginDetailResponse;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PluginDetailControllerTest {

    @Test
    void ignoresVersionQueryAndReturnsTheLatestPromptWithNoStore() throws Exception {
        var query = mock(PluginQueryService.class);
        var requestIds = mock(RequestIdAccessor.class);
        when(requestIds.current()).thenReturn("fixed-test-request");
        var clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        var responses = new ApiResponseFactory(new StaticMessageSource(), clock, requestIds);
        String prompt = "Install demo@2.0.0 using the document for 2.0.0";
        var detail = new PluginDetailResponse(
                "team", "demo", "demo", null, null, null, "author", null, null,
                "PUBLIC", true, "plugin.visibility.status.listed", null, 0, "2.0.0", prompt, null,
                null, null, null, List.of(), List.of(), false, null);
        when(query.detail(eq("team"), eq("demo"), any())).thenReturn(PluginQueryService.Lookup.found(detail));
        var mvc = MockMvcBuilders.standaloneSetup(new PluginController(query, null, null, null, responses))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();

        String path = "/api/v1/plugins/team/demo";
        byte[] body = mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsByteArray();
        byte[] bodyWithIgnoredVersion = mvc.perform(get(path).queryParam("version", "1.0.0"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.latestVersion").value("2.0.0"))
                .andExpect(jsonPath("$.data.installPrompt").value(prompt))
                .andReturn().getResponse().getContentAsByteArray();

        // Freeze the response envelope's timestamp and request ID to isolate the query parameter.
        var sha256 = MessageDigest.getInstance("SHA-256");
        assertThat(sha256.digest(bodyWithIgnoredVersion)).isEqualTo(sha256.digest(body));
    }
}
