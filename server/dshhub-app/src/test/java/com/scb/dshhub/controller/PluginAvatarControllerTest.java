package com.scb.dshhub.controller;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.portal.PluginAvatarController;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginAvatarSubmitRequest;
import com.scb.dshhub.exception.UnauthorizedException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.PluginAvatarAppService;
import com.scb.dshhub.service.plugin.PluginAvatarUploadService;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PluginAvatarControllerTest {
    private final PluginAvatarAppService avatars = mock(PluginAvatarAppService.class);
    private final PluginAvatarController controller = new PluginAvatarController(mock(PluginAvatarUploadService.class), avatars,
            new ApiResponseFactory(new StaticMessageSource(), Clock.systemUTC(), mock(RequestIdAccessor.class)));

    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }

    @Test void authenticatedOwnerRequestsUseTrustedIdentityAndBothApiPrefixes() throws Exception {
        var principal = new PlatformPrincipal("owner", "Owner", null, null, "local", Set.of());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
        for (String prefix : new String[] {"/api/web", "/api/v1"}) {
            mvc.perform(post(prefix + "/plugins/team/demo/avatar").contentType("application/json")
                    .content("{\"uploadId\":\"private-ref\",\"userId\":\"other\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
            mvc.perform(delete(prefix + "/plugins/team/demo/avatar"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        }
        verify(avatars, times(2)).save(eq("team"), eq("demo"), eq("owner"), eq("private-ref"), eq(Set.of()), any());
        verify(avatars, times(2)).delete(eq("team"), eq("demo"), eq("owner"), eq(Set.of()), any());
        mvc.perform(post("/api/web/plugins/team/demo/avatar").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test void anonymousRequestsAreRejectedBeforeServiceCalls() {
        assertThatThrownBy(() -> controller.save("team", "demo", new PluginAvatarSubmitRequest("ref"), null, new MockHttpServletRequest()))
                .isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> controller.delete("team", "demo", null, new MockHttpServletRequest()))
                .isInstanceOf(UnauthorizedException.class);
        verifyNoInteractions(avatars);
    }
}
