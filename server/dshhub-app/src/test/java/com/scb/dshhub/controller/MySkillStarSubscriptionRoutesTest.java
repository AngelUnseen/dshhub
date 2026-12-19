package com.scb.dshhub.controller;

import com.scb.dshhub.TestRedisConfig;
import com.scb.dshhub.auth.device.DeviceAuthService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.SkillLifecycleVersionResponse;
import com.scb.dshhub.dto.SkillSummaryResponse;
import com.scb.dshhub.service.MySkillAppService;
import com.scb.dshhub.service.plugin.MyPluginAppService;
import com.scb.dshhub.dto.PluginSummaryResponse;
import static org.mockito.Mockito.verify;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
class MySkillStarSubscriptionRoutesTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @MockBean
    private NamespaceMemberRepository namespaceMemberRepository;

    @MockBean
    private DeviceAuthService deviceAuthService;

    @MockBean
    private MySkillAppService mySkillAppService;

    @MockBean
    private MyPluginAppService myPluginAppService;

    @Test
    void openApiDocumentsPersonalRoutesUnderBothPrefixes() throws Exception {
        byte[] document = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var paths = mapper.readTree(document).path("paths");
        var skillSearchParameters = paths.path("/api/web/skills").path("get").path("parameters");
        assertThat(skillSearchParameters.size()).isEqualTo(7);
        var pluginSearchParameters = skillSearchParameters.deepCopy();
        for (var parameter : pluginSearchParameters) {
            if ("sort".equals(parameter.path("name").asText())) {
                ((ObjectNode) parameter).put("name", "sortBy");
            }
        }
        // 市场列表两边同参数（技能侧只有 web 前缀；插件侧单段别名 /api/v1/plugins 已下线）。
        for (String path : List.of("/api/web/plugins")) {
            assertThat(paths.path(path).path("get").path("parameters")).as(path).isEqualTo(pluginSearchParameters);
        }
        assertThat(paths.has("/api/v1/plugins")).as("/api/v1/plugins").isFalse();
        for (String prefix : List.of("/api/v1/me", "/api/web/me")) {
            for (String suffix : List.of("/skills", "/stars", "/subscriptions", "/plugins")) {
                assertThat(paths.path(prefix + suffix).has("get")).as(prefix + suffix).isTrue();
            }
            assertThat(paths.has(prefix + "/namespaces/{slug}/plugins")).isFalse();
        }
        assertThat(paths.has("/api/v1/dashboard/plugins")).isFalse();
        assertThat(paths.has("/api/v1/dashboard/namespaces/{slug}/plugins")).isFalse();

        String output = System.getProperty("dshhub.test.openapi-output");
        if (output != null && !output.isBlank()) {
            Files.write(Path.of(output), document);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1", "/api/web"})
    void listMySkills_returns_paginated_items(String prefix) throws Exception {
        PlatformPrincipal principal = new PlatformPrincipal(
                "user-42", "tester", "tester@example.com", "", "github", Set.of("USER")
        );
        var auth = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))
        );

        given(mySkillAppService.listMySkills("user-42", 1, 5, null, null, null, Set.of("USER")))
                .willReturn(new PageResponse<>(
                        List.of(new SkillSummaryResponse(
                                7L,
                                "copilot",
                                "Copilot",
                                "Assist with code review",
                                "PUBLIC",
                                "ACTIVE",
                                12L,
                                3,
                                null,
                                0,
                                "team-ai",
                                Instant.parse("2026-03-17T12:00:00Z"),
                                null,
                                null,
                                false,
                                new SkillLifecycleVersionResponse(11L, "1.0.0", "PUBLISHED"),
                                new SkillLifecycleVersionResponse(11L, "1.0.0", "PUBLISHED"),
                                null,
                                "PUBLISHED",
                                null
                        )),
                        9,
                        1,
                        5
                ));

        mockMvc.perform(get(prefix + "/me/skills")
                        .with(authentication(auth))
                        .param("page", "1")
                        .param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.items[0].slug").value("copilot"))
                .andExpect(jsonPath("$.data.total").value(9))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(5));
    }

    @Test
    void listMySkills_forwardsFilterAndRoles() throws Exception {
        PlatformPrincipal principal = new PlatformPrincipal(
                "user-42", "tester", "tester@example.com", "", "github", Set.of("SUPER_ADMIN")
        );
        var auth = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))
        );

        given(mySkillAppService.listMySkills("user-42", 0, 10, "HIDDEN", null, null, Set.of("SUPER_ADMIN")))
                .willReturn(new PageResponse<>(List.of(), 0, 0, 10));

        mockMvc.perform(get("/api/v1/me/skills")
                        .with(authentication(auth))
                        .param("filter", "HIDDEN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1", "/api/web"})
    void listMyStars_returns_paginated_items(String prefix) throws Exception {
        PlatformPrincipal principal = new PlatformPrincipal(
                "user-42", "tester", "tester@example.com", "", "github", Set.of("USER")
        );
        var auth = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))
        );

        given(mySkillAppService.listMyStars("user-42", 0, 12, java.util.Map.of(), Set.of("USER")))
                .willReturn(new PageResponse<>(List.of(), 0, 0, 12));

        mockMvc.perform(get(prefix + "/me/stars").with(authentication(auth)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(12));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1", "/api/web"})
    void listMySubscriptions_returns_paginated_items(String prefix) throws Exception {
        var principal = new PlatformPrincipal(
                "user-42", "tester", "tester@example.com", "", "github", Set.of("USER")
        );
        var auth = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))
        );
        given(mySkillAppService.listMySubscriptions("user-42", 0, 12))
                .willReturn(new PageResponse<>(List.of(), 0, 0, 12));

        mockMvc.perform(get(prefix + "/me/subscriptions").with(authentication(auth)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.size").value(12));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/me/plugins", "/api/web/me/plugins"})
    void listMyPluginsUsesSharedSummaryAndDefaultPagination(String path) throws Exception {
        given(myPluginAppService.listMyPlugins("owner", 0, 10, null, null, null, Set.of("USER")))
                .willReturn(new PageResponse<PluginSummaryResponse>(List.of(), 0, 0, 10));
        var principal = new PlatformPrincipal("owner", "Owner", "owner@example.com", null, "session", Set.of("USER"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        mockMvc.perform(get(path).with(authentication(auth)).param("userId", "someone-else"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(10));
        verify(myPluginAppService).listMyPlugins("owner", 0, 10, null, null, null, Set.of("USER"));

        given(myPluginAppService.listMyPlugins("owner", 0, 10,
                "PUBLISHED", "hello", "sample", Set.of("USER")))
                .willReturn(new PageResponse<PluginSummaryResponse>(List.of(), 0, 0, 10));
        mockMvc.perform(get(path).with(authentication(auth))
                        .param("filter", "PUBLISHED").param("q", "hello").param("namespace", "sample"))
                .andExpect(status().isOk());
        verify(myPluginAppService).listMyPlugins("owner", 0, 10,
                "PUBLISHED", "hello", "sample", Set.of("USER"));
    }
}
