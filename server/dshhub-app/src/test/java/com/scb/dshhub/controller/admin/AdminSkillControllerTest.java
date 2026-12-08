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
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.domain.skill.service.SkillGovernanceService;
import com.scb.dshhub.service.SkillLifecycleAppService;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminSkillControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SkillLifecycleAppService skillLifecycleAppService;

    /** 领域服务仍被其他 bean 依赖，保持替身以免触碰真实持久化。 */
    @MockBean
    private SkillGovernanceService skillGovernanceService;

    @MockBean
    private NamespaceMemberRepository namespaceMemberRepository;

    @MockBean
    private DeviceAuthService deviceAuthService;

    @Test
    void hideSkill_returnsUpdatedResponse() throws Exception {
        Skill skill = new Skill(1L, "demo", "owner", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 10L);
        given(skillLifecycleAppService.hideSkill(
                org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq("policy"),
                org.mockito.ArgumentMatchers.eq("admin"),
                org.mockito.ArgumentMatchers.any()))
            .willReturn(skill);

        PlatformPrincipal principal = new PlatformPrincipal("admin", "admin", "a@example.com", "", "github", Set.of("SUPER_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));

        mockMvc.perform(post("/api/v1/admin/skills/10/hide")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"policy\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.resourceId").value(10))
            .andExpect(jsonPath("$.data.action").value("HIDE"));
    }

    @Test
    void unhideSkill_returnsUpdatedResponse() throws Exception {
        Skill skill = new Skill(1L, "demo", "owner", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 10L);
        given(skillLifecycleAppService.unhideSkill(
                org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq("admin"),
                org.mockito.ArgumentMatchers.any()))
            .willReturn(skill);

        PlatformPrincipal principal = new PlatformPrincipal("admin", "admin", "a@example.com", "", "github", Set.of("SUPER_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));

        mockMvc.perform(post("/api/v1/admin/skills/10/unhide")
                .with(authentication(auth))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.resourceId").value(10))
            .andExpect(jsonPath("$.data.action").value("UNHIDE"));
    }

    @Test
    void yankVersion_returnsUpdatedResponse() throws Exception {
        SkillVersion version = new SkillVersion(10L, "1.0.0", "owner");
        ReflectionTestUtils.setField(version, "id", 33L);
        version.setStatus(SkillVersionStatus.YANKED);
        given(skillLifecycleAppService.yankVersionById(
                org.mockito.ArgumentMatchers.eq(33L),
                org.mockito.ArgumentMatchers.eq("broken"),
                org.mockito.ArgumentMatchers.eq("admin"),
                org.mockito.ArgumentMatchers.any()))
            .willReturn(version);

        PlatformPrincipal principal = new PlatformPrincipal("admin", "admin", "a@example.com", "", "github", Set.of("SKILL_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_SKILL_ADMIN")));

        mockMvc.perform(post("/api/v1/admin/skills/versions/33/yank")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"broken\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.versionId").value(33))
            .andExpect(jsonPath("$.data.action").value("YANK"))
            .andExpect(jsonPath("$.data.status").value("YANKED"));
    }

    @Test
    void hideSkill_withUserAdminRole_returns403() throws Exception {
        PlatformPrincipal principal = new PlatformPrincipal("admin", "admin", "a@example.com", "", "github", Set.of("USER_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER_ADMIN")));

        mockMvc.perform(post("/api/v1/admin/skills/10/hide")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"policy\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void hideSkill_withSkillAdminRole_returns403() throws Exception {
        PlatformPrincipal principal = new PlatformPrincipal("admin", "admin", "a@example.com", "", "github", Set.of("SKILL_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_SKILL_ADMIN")));

        mockMvc.perform(post("/api/v1/admin/skills/10/hide")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"policy\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }
}
