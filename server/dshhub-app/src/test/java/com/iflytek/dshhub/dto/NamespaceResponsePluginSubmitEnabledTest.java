package com.iflytek.dshhub.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceAccessPolicy;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T04：空间侧 {@code pluginSubmitEnabled} 的三态。
 *
 * <p>规则（design §7.2 判定表）：个人空间恒 {@code true}；团队空间取
 * {@code DSHHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED}；非 {@code ACTIVE} 空间恒 {@code false}。
 * {@code /namespaces/{slug}}、{@code /namespaces}、{@code /me/namespaces} 三处共用同一判定，
 * 因此这里对两个 DTO 成对断言，防止其中一处退化成"默认 true"。
 */
class NamespaceResponsePluginSubmitEnabledTest {

    @Test
    @DisplayName("personal space is enabled regardless of the team flag")
    void personalSpaceIsEnabled() {
        Namespace namespace = namespace(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE);

        assertThat(NamespaceResponse.from(namespace, false).pluginSubmitEnabled()).isTrue();
        assertThat(NamespaceResponse.from(namespace, true).pluginSubmitEnabled()).isTrue();
    }

    @Test
    @DisplayName("team space follows the team flag")
    void teamSpaceFollowsTheFlag() {
        Namespace namespace = namespace(NamespaceType.TEAM, NamespaceStatus.ACTIVE);

        assertThat(NamespaceResponse.from(namespace, false).pluginSubmitEnabled()).isFalse();
        assertThat(NamespaceResponse.from(namespace, true).pluginSubmitEnabled()).isTrue();
    }

    @Test
    @DisplayName("non-ACTIVE space is disabled even when the team flag is on")
    void nonActiveSpaceIsDisabled() {
        Namespace frozen = namespace(NamespaceType.GLOBAL, NamespaceStatus.FROZEN);
        Namespace archived = namespace(NamespaceType.TEAM, NamespaceStatus.ARCHIVED);

        assertThat(NamespaceResponse.from(frozen, true).pluginSubmitEnabled()).isFalse();
        assertThat(NamespaceResponse.from(archived, true).pluginSubmitEnabled()).isFalse();
    }

    @Test
    @DisplayName("the legacy single-argument factory is fail-closed, never silently true for team spaces")
    void legacyFactoryIsFailClosed() {
        Namespace team = namespace(NamespaceType.TEAM, NamespaceStatus.ACTIVE);
        assertThat(NamespaceResponse.from(team).pluginSubmitEnabled()).isFalse();
    }

    @Test
    @DisplayName("MyNamespaceResponse computes the same value (three endpoints stay consistent)")
    void myNamespaceResponseMatches() {
        NamespaceAccessPolicy accessPolicy = mock(NamespaceAccessPolicy.class);
        Namespace personal = namespace(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE);
        Namespace team = namespace(NamespaceType.TEAM, NamespaceStatus.ACTIVE);

        assertThat(MyNamespaceResponse.from(personal, NamespaceRole.OWNER, accessPolicy, true, false)
                .pluginSubmitEnabled()).isTrue();
        assertThat(MyNamespaceResponse.from(team, NamespaceRole.OWNER, accessPolicy, true, false)
                .pluginSubmitEnabled()).isFalse();
        assertThat(MyNamespaceResponse.from(team, NamespaceRole.OWNER, accessPolicy, true, true)
                .pluginSubmitEnabled()).isTrue();

        assertThat(NamespaceResponse.from(personal, false).pluginSubmitEnabled())
                .isEqualTo(MyNamespaceResponse.from(personal, NamespaceRole.OWNER, accessPolicy, true, false)
                        .pluginSubmitEnabled());
        assertThat(NamespaceResponse.from(team, false).pluginSubmitEnabled())
                .isEqualTo(MyNamespaceResponse.from(team, NamespaceRole.OWNER, accessPolicy, true, false)
                        .pluginSubmitEnabled());
    }

    private Namespace namespace(NamespaceType type, NamespaceStatus status) {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespace.getSlug()).thenReturn("space");
        when(namespace.getDisplayName()).thenReturn("Space");
        when(namespace.getStatus()).thenReturn(status);
        when(namespace.getType()).thenReturn(type);
        return namespace;
    }
}
