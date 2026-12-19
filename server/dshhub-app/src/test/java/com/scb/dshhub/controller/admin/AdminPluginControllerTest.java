package com.scb.dshhub.controller.admin;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.auth.device.DeviceAuthService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.service.plugin.PluginLifecycleAppService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 与 {@code AdminSkillControllerTest} 对等：同一组端点的响应形状与角色闸门。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminPluginControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PluginLifecycleAppService pluginLifecycleAppService;

    @MockBean
    private NamespaceMemberRepository namespaceMemberRepository;

    @MockBean
    private DeviceAuthService deviceAuthService;

    @Test
    void hidePlugin_returnsUpdatedResponse() throws Exception {
        Plugin plugin = plugin();
        given(pluginLifecycleAppService.hidePlugin(
                org.mockito.ArgumentMatchers.eq(2L),
                org.mockito.ArgumentMatchers.eq("policy"),
                org.mockito.ArgumentMatchers.eq("root"),
                org.mockito.ArgumentMatchers.any()))
                .willReturn(plugin);

        mockMvc.perform(post("/api/v1/admin/plugins/2/hide")
                .with(authentication(as("root", "SUPER_ADMIN")))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"policy\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.resourceId").value(2))
            .andExpect(jsonPath("$.data.action").value("HIDE"))
            .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @Test
    void hidePlugin_withSkillAdminRole_returns403() throws Exception {
        mockMvc.perform(post("/api/v1/admin/plugins/2/hide")
                .with(authentication(as("admin", "SKILL_ADMIN")))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"policy\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void unhidePlugin_returnsUpdatedResponse() throws Exception {
        given(pluginLifecycleAppService.unhidePlugin(
                org.mockito.ArgumentMatchers.eq(2L),
                org.mockito.ArgumentMatchers.eq("root"),
                org.mockito.ArgumentMatchers.any()))
                .willReturn(plugin());

        mockMvc.perform(post("/api/v1/admin/plugins/2/unhide")
                .with(authentication(as("root", "SUPER_ADMIN")))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.resourceId").value(2))
            .andExpect(jsonPath("$.data.action").value("UNHIDE"));
    }

    @Test
    void yankVersion_allowsSkillAdminAndReturnsVersionScope() throws Exception {
        PluginVersion version = PluginVersion.newSubmission(2L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
        ReflectionTestUtils.setField(version, "id", 4L);
        ReflectionTestUtils.setField(version, "status", PluginVersionStatus.YANKED);
        given(pluginLifecycleAppService.yankVersionById(
                org.mockito.ArgumentMatchers.eq(4L),
                org.mockito.ArgumentMatchers.eq("broken"),
                org.mockito.ArgumentMatchers.eq("admin"),
                org.mockito.ArgumentMatchers.any()))
                .willReturn(version);

        mockMvc.perform(post("/api/v1/admin/plugins/versions/4/yank")
                .with(authentication(as("admin", "SKILL_ADMIN")))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"broken\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.resourceId").value(2))
            .andExpect(jsonPath("$.data.versionId").value(4))
            .andExpect(jsonPath("$.data.action").value("YANK"))
            .andExpect(jsonPath("$.data.status").value("YANKED"));
    }

    private static Plugin plugin() {
        Plugin plugin = new Plugin(1L, "demo", "dsh-plugin-demo", "author", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        return plugin;
    }

    private static UsernamePasswordAuthenticationToken as(String userId, String role) {
        PlatformPrincipal principal = new PlatformPrincipal(userId, userId, userId + "@example.com", "",
                "github", Set.of(role));
        return new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }
}
