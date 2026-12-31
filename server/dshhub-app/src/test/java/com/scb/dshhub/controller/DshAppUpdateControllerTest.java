package com.scb.dshhub.controller;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.AppUpdateCheckResponse;
import com.scb.dshhub.service.ClientDownloadAppService;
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
class DshAppUpdateControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private ClientDownloadAppService clientDownloads;

    @Test
    void anonymousClientCanCheckForUpdates() throws Exception {
        when(clientDownloads.checkAppUpdate("windows", "1.2.3"))
                .thenReturn(new AppUpdateCheckResponse(true, "1.2.4",
                        "https://dshhub.example.com/api/v1/client-downloads/12/file",
                        "a".repeat(64), "dsh-1.2.4.exe", 184549376L));

        mvc.perform(get("/api/v1/dsh/app/update/check")
                        .param("platformId", "windows")
                        .param("currentVersion", "1.2.3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.version").value("1.2.4"))
                .andExpect(jsonPath("$.data.downloadUrl")
                        .value("https://dshhub.example.com/api/v1/client-downloads/12/file"))
                .andExpect(jsonPath("$.data.sha256").value("a".repeat(64)))
                .andExpect(jsonPath("$.data.fileName").value("dsh-1.2.4.exe"))
                .andExpect(jsonPath("$.data.sizeBytes").value(184549376L));
    }

    @Test
    void missingPlatformIdIsRejected() throws Exception {
        mvc.perform(get("/api/v1/dsh/app/update/check").param("currentVersion", "1.2.3"))
                .andExpect(status().isBadRequest());
        verify(clientDownloads, never()).checkAppUpdate(anyString(), anyString());
    }

    @Test
    void blankCurrentVersionIsRejected() throws Exception {
        when(clientDownloads.checkAppUpdate("windows", ""))
                .thenThrow(new DomainBadRequestException("error.badRequest"));

        mvc.perform(get("/api/v1/dsh/app/update/check")
                        .param("platformId", "windows")
                        .param("currentVersion", ""))
                .andExpect(status().isBadRequest());
    }
}
