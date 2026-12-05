package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PluginDeleteAppServiceTest {
    @Mock NamespaceRepository namespaces;
    @Mock PluginRepository plugins;
    @Mock PluginIndexService index;
    @Mock PluginHardDeleteService hardDelete;
    @Mock PluginOwnerAccessPolicy ownerAccess;

    private PluginDeleteAppService service;

    @BeforeEach
    void setUp() {
        service = new PluginDeleteAppService(namespaces, plugins, index, hardDelete, ownerAccess);
    }

    @Test
    void deleteByNameReturnsNotDeletedWhenNamespaceIsMissing() {
        when(namespaces.findBySlug("global")).thenReturn(Optional.empty());

        var result = service.deletePlugin("@global", "missing", "admin", null);

        assertThat(result).isEqualTo(new PluginDeleteAppService.DeleteResult(null, "global", "missing", false));
        verifyNoInteractions(plugins, index, hardDelete);
    }

    @Test
    void portalDeleteReturnsNotDeletedWhenPluginIsMissing() {
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespaces.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "missing")).thenReturn(List.of());

        var result = service.deletePluginFromPortal("global", "missing", principal("owner", Set.of()), null);

        assertThat(result.deleted()).isFalse();
        verifyNoInteractions(index, hardDelete);
    }

    @Test
    void skillAdminCannotDeleteAnotherOwnersPluginFromPortal() {
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespaces.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(plugin));
        when(plugin.getOwnerId()).thenReturn("owner");

        assertThatThrownBy(() -> service.deletePluginFromPortal("global", "demo",
                principal("admin", Set.of("SKILL_ADMIN")), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(index, hardDelete);
    }

    @Test
    void portalDeleteByIdRejectsMissingNamespaceBeforeWriting() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(plugins.findById(7L)).thenReturn(Optional.of(plugin));
        when(plugin.getNamespaceId()).thenReturn(1L);
        when(namespaces.findById(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deletePluginByIdFromPortal(7L, principal("owner", Set.of()), null))
                .isInstanceOf(DomainNotFoundException.class);
        verifyNoInteractions(index, hardDelete);
    }

    @Test
    void deleteByIdReportsMissingPluginWithLocalizedPluginError() {
        when(plugins.findById(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deletePluginById(7L, "admin", null))
                .isInstanceOfSatisfying(DomainNotFoundException.class, error -> {
                    assertThat(error.messageCode()).isEqualTo("error.plugin.notFound");
                    assertThat(error.messageArgs()).containsExactly(7L);
                });
        verifyNoInteractions(namespaces, index, hardDelete);
    }

    @Test
    void deleteByIdMarksIndexDirtyAndDelegatesHardDelete() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        when(plugins.findById(7L)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(7L);
        when(plugin.getNamespaceId()).thenReturn(1L);
        when(plugin.getSlug()).thenReturn("demo");
        when(namespace.getSlug()).thenReturn("global");
        when(namespaces.findById(1L)).thenReturn(Optional.of(namespace));

        var result = service.deletePluginById(7L, "admin", null);

        assertThat(result).isEqualTo(new PluginDeleteAppService.DeleteResult(7L, "global", "demo", true));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(index, hardDelete);
        order.verify(index).markDirty();
        order.verify(hardDelete).hardDeletePlugin(plugin, "global", "admin", null, null);
        org.mockito.Mockito.verify(ownerAccess).assertCanWrite(plugin, "admin", Set.of());
    }

    @Test
    void portalOwnerWriteCheckRunsBeforeDeletion() {
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespaces.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(plugin));
        when(plugin.getOwnerId()).thenReturn("owner");
        org.mockito.Mockito.doThrow(new DomainForbiddenException("error.plugin.owner.readOnly"))
                .when(ownerAccess).assertCanWrite(plugin, "owner", Set.of("USER"));

        assertThatThrownBy(() -> service.deletePluginFromPortal("global", "demo",
                principal("owner", Set.of("USER")), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(index, hardDelete);
    }

    @Test
    void superAdminMayDeleteAnotherOwnersPlugin() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        when(plugins.findById(7L)).thenReturn(Optional.of(plugin));
        when(plugin.getNamespaceId()).thenReturn(1L);
        when(plugin.getId()).thenReturn(7L);
        when(plugin.getSlug()).thenReturn("demo");
        when(namespace.getSlug()).thenReturn("global");
        when(namespaces.findById(1L)).thenReturn(Optional.of(namespace));

        var result = service.deletePluginByIdFromPortal(7L,
                principal("admin", Set.of("SUPER_ADMIN")), null);

        assertThat(result.deleted()).isTrue();
        org.mockito.Mockito.verify(ownerAccess).assertCanWrite(plugin, "admin", Set.of("SUPER_ADMIN"));
        org.mockito.Mockito.verify(hardDelete).hardDeletePlugin(plugin, "global", "admin", null, null);
    }

    private PlatformPrincipal principal(String userId, Set<String> roles) {
        return new PlatformPrincipal(userId, userId, "test@example.com", "", "session", roles);
    }
}
