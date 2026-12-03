package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.dto.PluginPage;
import com.scb.dshhub.repository.PluginPageQueryRepository;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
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
}
