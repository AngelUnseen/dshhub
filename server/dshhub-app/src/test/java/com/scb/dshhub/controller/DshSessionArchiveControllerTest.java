package com.scb.dshhub.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.dto.DshArchiveUploadResponse;
import com.scb.dshhub.service.dshaudit.DshArchiveUploadService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DshSessionArchiveControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DshArchiveUploadService uploadService;

    private UsernamePasswordAuthenticationToken auth() {
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "User One", "u@example.com", "", "local", Set.of());
        return new UsernamePasswordAuthenticationToken(principal, null, List.of());
    }

    @Test
    void shouldAcceptZipUploadWithSessionAndCsrf() throws Exception {
        String sha = "a".repeat(64);
        given(uploadService.upload(eq("user-1"), eq("sess-1"), eq(sha), eq("0.2.2-rc.5"), any()))
                .willReturn(new DshArchiveUploadResponse(1L, "sess-1", sha, false, "PARSED",
                        Instant.parse("2026-12-28T10:00:00Z")));

        mockMvc.perform(post("/api/v1/dsh/sessions/archive")
                        .with(authentication(auth()))
                        .with(csrf())
                        .session(new MockHttpSession())
                        .header("X-DSH-Session-Id", "sess-1")
                        .header("X-DSH-Content-Sha256", sha)
                        .header("X-DSH-Client-Version", "0.2.2-rc.5")
                        .contentType("application/zip")
                        .content("zip-bytes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value("sess-1"))
                .andExpect(jsonPath("$.data.sha256").value(sha))
                .andExpect(jsonPath("$.data.duplicate").value(false))
                .andExpect(jsonPath("$.data.parseStatus").value("PARSED"));
    }

    @Test
    void shouldRejectMissingHeaders() throws Exception {
        mockMvc.perform(post("/api/v1/dsh/sessions/archive")
                        .with(authentication(auth()))
                        .with(csrf())
                        .session(new MockHttpSession())
                        .contentType("application/zip")
                        .content("zip-bytes"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("Invalid DSH archive upload request"));
    }

    @Test
    void shouldRejectNonZipContentType() throws Exception {
        mockMvc.perform(post("/api/v1/dsh/sessions/archive")
                        .with(authentication(auth()))
                        .with(csrf())
                        .session(new MockHttpSession())
                        .header("X-DSH-Session-Id", "sess-1")
                        .header("X-DSH-Content-Sha256", "a".repeat(64))
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.msg").value("DSH archive must be uploaded as application/zip"));
    }

    @Test
    void shouldRejectAnonymousUpload() throws Exception {
        mockMvc.perform(post("/api/v1/dsh/sessions/archive")
                        .with(csrf())
                        .header("X-DSH-Session-Id", "sess-1")
                        .header("X-DSH-Content-Sha256", "a".repeat(64))
                        .contentType("application/zip")
                        .content("zip-bytes"))
                .andExpect(status().isUnauthorized());
    }
}
