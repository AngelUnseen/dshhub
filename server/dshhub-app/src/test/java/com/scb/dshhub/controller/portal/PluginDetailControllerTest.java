package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.dto.PluginPage;
import com.scb.dshhub.dto.PluginScanReportResponse;
import com.scb.dshhub.dto.PluginScanSummaryResponse;
import com.scb.dshhub.repository.PluginPageQueryRepository;
import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.service.plugin.PluginScanSummaryService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PluginDetailControllerTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @MockBean private PluginQueryService query;
    @MockBean private PluginPageQueryRepository pageQueryRepository;
    @MockBean private PluginScanSummaryService scanSummaryService;

    @Test
    void ignoresVersionQueryAndReturnsTheLatestPromptWithNoStore() throws Exception {
        String prompt = "Install demo@2.0.0 using the document for 2.0.0";
        var detail = new PluginDetailResponse(
                "team", "demo", "demo", null, null, null, "author", null, null,
                "PUBLIC", true, "plugin.visibility.status.listed", null, 0, "2.0.0", prompt, null,
                null, null, null, List.of(), List.of(), false, null);
        when(query.detail(eq("team"), eq("demo"), any())).thenReturn(PluginQueryService.Lookup.found(detail));
        String path = "/api/v1/plugins/team/demo";
        byte[] body = mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andReturn().getResponse().getContentAsByteArray();
        byte[] bodyWithIgnoredVersion = mvc.perform(get(path).queryParam("version", "1.0.0"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andExpect(jsonPath("$.data.latestVersion").value("2.0.0"))
                .andExpect(jsonPath("$.data.installPrompt").value(prompt))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(mapper.readTree(bodyWithIgnoredVersion).path("data"))
                .isEqualTo(mapper.readTree(body).path("data"));
    }

    @Test
    void marketAndVersionListsUseTheGlobalNoStoreHeader() throws Exception {
        when(pageQueryRepository.loadMarketPage(any(), any(), any(), eq(0), eq(PluginPageQueryRepository.DEFAULT_MARKET_PAGE_SIZE)))
                .thenReturn(PluginPage.empty());
        when(query.versionList(eq("team"), eq("demo"), any()))
                .thenReturn(PluginQueryService.Lookup.found(List.of()));

        for (String path : List.of("/api/v1/plugins", "/api/v1/plugins/team/demo/versions")) {
            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))));
        }
    }

    @Test
    void scanSummaryAndReportUseTheGlobalNoStoreHeader() throws Exception {
        when(scanSummaryService.userSummary(eq("team"), eq("demo"), eq("2.0.0"), any()))
                .thenReturn(PluginQueryService.Lookup.found(PluginScanSummaryResponse.succeeded()));
        var evidence = new PluginScanReportResponse(9L, 501L, 77L, 1, "SUCCESS", "review",
                mapper.createArrayNode(), mapper.createArrayNode(), mapper.createObjectNode(), mapper.createObjectNode(),
                false, "dsh-trust-check", 2, "fingerprint", "sha512", 1200, null, Instant.EPOCH);
        when(scanSummaryService.governanceReport(eq(9L), eq("reviewer"), anySet(), anySet()))
                .thenReturn(PluginQueryService.Lookup.found(evidence));
        var principal = new PlatformPrincipal("reviewer", "Reviewer", "reviewer@example.com",
                null, "session", Set.of("SUPER_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));

        mvc.perform(get("/api/v1/plugins/team/demo/versions/2.0.0/security-scan"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andExpect(jsonPath("$.data.scanStatus").value(PluginScanSummaryResponse.SUCCEEDED));
        mvc.perform(get("/api/v1/plugins/scan-reports/9")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/plugins/scan-reports/9").with(authentication(auth)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andExpect(jsonPath("$.data.verdict").value("review"));
    }
}
