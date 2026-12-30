package com.scb.dshhub.controller.admin;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.dto.dshaudit.DshReparseResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionListResponse;
import com.scb.dshhub.dto.dshaudit.DshSessionListStatsResponse;
import com.scb.dshhub.service.dshaudit.DshSessionAuditAppService;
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
class DshSessionAuditControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DshSessionAuditAppService service;

    private UsernamePasswordAuthenticationToken auth(String... roles) {
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "User One", "u@example.com", "", "local", Set.of());
        List<SimpleGrantedAuthority> authorities = java.util.Arrays.stream(roles)
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
        return new UsernamePasswordAuthenticationToken(principal, null, authorities);
    }

    @Test
    void onlyAuditRolesCanReadTheCompleteEventStream() throws Exception {
        String path = "/api/v1/admin/dsh-sessions/1/event-stream";
        mockMvc.perform(get(path).with(authentication(auth()))).andExpect(status().isForbidden());
        verify(service, never()).eventStream(1L);
        given(service.eventStream(1L)).willReturn(new com.scb.dshhub.dto.dshaudit.DshEventStreamResponse(List.of(), List.of(), false));
        for (String role : List.of("AUDITOR", "SUPER_ADMIN")) {
            mockMvc.perform(get(path).with(authentication(auth(role))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.events").isArray());
        }
    }

    @Test
    void attachmentContractUsesTheSharedSnapshot() throws Exception {
        var bytes = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/admin/dsh-sessions/{id}/attachments']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/admin/dsh-sessions/{id}/attachments/preview'].get").exists())
                .andExpect(jsonPath("$.components.schemas.DshEventStreamResponse.properties.attachments").exists())
                .andReturn().getResponse().getContentAsByteArray();
        String output = System.getProperty("dshhub.test.audit-openapi-output");
        if (output != null && !output.isBlank()) java.nio.file.Files.write(java.nio.file.Path.of(output), bytes);
    }

    @Test
    void previewRequiresAuditRoleAndClosesStream() throws Exception {
        String path = "/api/v1/admin/dsh-sessions/1/attachments/preview";
        mockMvc.perform(get(path).param("entryPath", "media/a.png").with(authentication(auth())))
                .andExpect(status().isForbidden());
        byte[] signature = java.util.HexFormat.of().parseHex("89504e470d0a1a0a");
        var bytes = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(bytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("media/a.png"));
            zip.write(signature);
        }
        var storage = org.mockito.Mockito.mock(com.scb.dshhub.storage.ObjectStorageService.class);
        given(storage.exists("archive")).willReturn(true);
        given(storage.getObject("archive")).willReturn(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        var reader = new com.scb.dshhub.service.dshaudit.DshArchiveReader(storage,
                new com.fasterxml.jackson.databind.ObjectMapper());
        try {
            var stream = reader.extractAttachment("archive", "media/a.png");
            org.assertj.core.api.Assertions.assertThat(stream.isImage()).isTrue();
            given(service.preview(1L, "media/a.png")).willReturn(stream);
            mockMvc.perform(get(path).param("entryPath", "media/a.png").with(authentication(auth("AUDITOR"))))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Content-Disposition", "inline"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .bytes(signature));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> stream.open().read())
                    .isInstanceOf(java.io.IOException.class);
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void auditorCanListSessions() throws Exception {
        given(service.list(any(), any(), any(), any(), any(), eq(0), eq(20)))
                .willReturn(new DshSessionListResponse(List.of(), 0, 0, 20,
                        new DshSessionListStatsResponse(0, 0, 0)));

        mockMvc.perform(get("/api/v1/admin/dsh-sessions").with(authentication(auth("AUDITOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stats.sessionCount").value(0));
    }

    @Test
    void regularUserCannotAccessAuditEndpoints() throws Exception {
        mockMvc.perform(get("/api/v1/admin/dsh-sessions").with(authentication(auth())))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/dsh-sessions/1").with(authentication(auth())))
                .andExpect(status().isForbidden());
        verify(service, never()).list(any(), any(), any(), any(), any(), any(Integer.class), any(Integer.class));
    }

    @Test
    void anonymousCannotAccessAuditEndpoints() throws Exception {
        mockMvc.perform(get("/api/v1/admin/dsh-sessions"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reparseRequiresSuperAdmin() throws Exception {
        mockMvc.perform(post("/api/v1/admin/dsh-sessions/1/reparse")
                        .with(authentication(auth("AUDITOR"))).with(csrf()))
                .andExpect(status().isForbidden());
        verify(service, never()).reparse(any(), any(), any());

        given(service.reparse(eq(1L), eq("user-1"), any()))
                .willReturn(new DshReparseResponse(1L, "PARSED", 180L));
        mockMvc.perform(post("/api/v1/admin/dsh-sessions/1/reparse")
                        .with(authentication(auth("SUPER_ADMIN"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parseStatus").value("PARSED"));
    }
}
