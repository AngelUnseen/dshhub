package com.scb.dshhub.controller.portal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.TestRedisConfig;
import com.scb.dshhub.auth.device.DeviceAuthService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.service.plugin.PluginDeleteAppService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 门户插件删除端点的传输层契约测试。
 *
 * <p>与技能侧 {@code SkillLifecycleDeleteControllerTest} 保持同形：只验证统一 envelope、
 * 幂等语义（记录不存在时仍返回 200 + {@code deleted=false}）与主体透传，
 * 权限判定本身由 {@code PluginDeleteAppServiceTest} 覆盖。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
class PluginLifecycleDeleteControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PluginDeleteAppService pluginDeleteAppService;

    @MockBean
    private NamespaceMemberRepository namespaceMemberRepository;

    @MockBean
    private DeviceAuthService deviceAuthService;

    @Test
    void deletePluginById_allowsPortalOwnerAndReturnsUnifiedEnvelope() throws Exception {
        given(pluginDeleteAppService.deletePluginByIdFromPortal(
                eq(1L),
                any(),
                any()))
                .willReturn(new PluginDeleteAppService.DeleteResult(1L, "global", "demo-plugin", true));

        mockMvc.perform(delete("/api/web/plugins/id/1")
                        .with(authentication(portalAuth("usr_1", "USER")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.pluginId").value(1))
                .andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.slug").value("demo-plugin"));
    }

    @Test
    void deletePluginByNamespaceAndSlug_allowsPortalOwnerAndReturnsUnifiedEnvelope() throws Exception {
        given(pluginDeleteAppService.deletePluginFromPortal(
                eq("global"),
                eq("demo-plugin"),
                any(),
                any()))
                .willReturn(new PluginDeleteAppService.DeleteResult(1L, "global", "demo-plugin", true));

        mockMvc.perform(delete("/api/web/plugins/global/demo-plugin")
                        .with(authentication(portalAuth("usr_1", "USER")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.pluginId").value(1))
                .andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.namespace").value("global"));
    }

    @Test
    void deletePluginByNamespaceAndSlug_isIdempotentWhenPluginDoesNotExist() throws Exception {
        given(pluginDeleteAppService.deletePluginFromPortal(
                eq("global"),
                eq("missing-plugin"),
                any(),
                any()))
                .willReturn(new PluginDeleteAppService.DeleteResult(null, "global", "missing-plugin", false));

        mockMvc.perform(delete("/api/web/plugins/global/missing-plugin")
                        .with(authentication(portalAuth("usr_1", "USER")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.deleted").value(false))
                .andExpect(jsonPath("$.data.pluginId").doesNotExist())
                .andExpect(jsonPath("$.data.slug").value("missing-plugin"));
    }

    private UsernamePasswordAuthenticationToken portalAuth(String userId, String... roles) {
        PlatformPrincipal principal = new PlatformPrincipal(
                userId,
                userId,
                userId + "@example.com",
                "",
                "session",
                Set.of(roles)
        );
        List<SimpleGrantedAuthority> authorities = java.util.Arrays.stream(roles)
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
        return new UsernamePasswordAuthenticationToken(principal, null, authorities);
    }
}
