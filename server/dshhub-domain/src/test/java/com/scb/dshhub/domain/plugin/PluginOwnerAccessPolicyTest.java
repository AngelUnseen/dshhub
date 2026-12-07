package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PluginOwnerAccessPolicyTest {
    @Test
    void formerTeamOwnerCannotWrite() {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        NamespaceMemberRepository members = mock(NamespaceMemberRepository.class);
        Plugin plugin = mock(Plugin.class);
        Namespace namespace = mock(Namespace.class);
        when(plugin.getOwnerId()).thenReturn("owner");
        when(plugin.getNamespaceId()).thenReturn(1L);
        when(namespaces.findById(1L)).thenReturn(Optional.of(namespace));
        when(namespace.getType()).thenReturn(NamespaceType.TEAM);
        when(members.findByNamespaceIdAndUserId(1L, "owner")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> new PluginOwnerAccessPolicy(namespaces, members)
                .assertCanWrite(plugin, "owner", Set.of("USER")))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void superAdminBypassesFormerOwnerMembershipCheck() {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        NamespaceMemberRepository members = mock(NamespaceMemberRepository.class);
        Plugin plugin = mock(Plugin.class);
        when(plugin.getOwnerId()).thenReturn("owner");

        new PluginOwnerAccessPolicy(namespaces, members)
                .assertCanWrite(plugin, "owner", Set.of("SUPER_ADMIN"));

        verifyNoInteractions(namespaces, members);
    }

    @Test
    void isReadOnlyIsTheQuerySideOfTheSameRule() {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        NamespaceMemberRepository members = mock(NamespaceMemberRepository.class);
        Plugin formerMemberOwned = mock(Plugin.class);
        Plugin activeMemberOwned = mock(Plugin.class);
        Namespace team = mock(Namespace.class);
        when(formerMemberOwned.getOwnerId()).thenReturn("former");
        when(formerMemberOwned.getNamespaceId()).thenReturn(1L);
        when(activeMemberOwned.getOwnerId()).thenReturn("member");
        when(activeMemberOwned.getNamespaceId()).thenReturn(1L);
        when(namespaces.findById(1L)).thenReturn(Optional.of(team));
        when(team.getType()).thenReturn(NamespaceType.TEAM);
        when(members.findByNamespaceIdAndUserId(1L, "former")).thenReturn(Optional.empty());
        when(members.findByNamespaceIdAndUserId(1L, "member"))
                .thenReturn(Optional.of(mock(com.scb.dshhub.domain.namespace.NamespaceMember.class)));
        PluginOwnerAccessPolicy policy = new PluginOwnerAccessPolicy(namespaces, members);

        assertThat(policy.isReadOnly(formerMemberOwned, "former", Set.of("USER"))).isTrue();
        assertThat(policy.isReadOnly(activeMemberOwned, "member", Set.of("USER"))).isFalse();
        // 非作者本人与超管恒为可写（读路径也要与写路径同一口径）。
        assertThat(policy.isReadOnly(formerMemberOwned, "someone-else", Set.of("USER"))).isFalse();
        assertThat(policy.isReadOnly(formerMemberOwned, "former", Set.of("SUPER_ADMIN"))).isFalse();
        assertThat(policy.isReadOnly(formerMemberOwned, null, Set.of())).isFalse();
    }
}
