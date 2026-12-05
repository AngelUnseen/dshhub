package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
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
    @Mock PluginVersionRepository versions;
    @Mock PluginSubmitRepository submits;
    @Mock ReviewTaskRepository reviews;
    @Mock PluginIndexService index;
    @Mock AuditLogService audit;
    @Mock RequestIdAccessor requestId;
    @Mock ObjectStorageService storage;

    private PluginDeleteAppService service;

    @BeforeEach
    void setUp() {
        service = new PluginDeleteAppService(namespaces, plugins, versions, submits, reviews,
                index, audit, requestId, storage);
    }

    @Test
    void deleteByNameReturnsNotDeletedWhenNamespaceIsMissing() {
        when(namespaces.findBySlug("global")).thenReturn(Optional.empty());

        var result = service.deletePlugin("@global", "missing", "admin", null);

        assertThat(result).isEqualTo(new PluginDeleteAppService.DeleteResult(null, "global", "missing", false));
        verifyNoInteractions(plugins, versions, submits, reviews, index, audit, storage);
    }

    @Test
    void portalDeleteReturnsNotDeletedWhenPluginIsMissing() {
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespaces.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "missing")).thenReturn(List.of());

        var result = service.deletePluginFromPortal("global", "missing", "owner", Set.of(), null);

        assertThat(result.deleted()).isFalse();
        verifyNoInteractions(versions, submits, reviews, index, audit, storage);
    }

    @Test
    void skillAdminCannotDeleteAnotherOwnersPluginFromPortal() {
        Namespace namespace = org.mockito.Mockito.mock(Namespace.class);
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(namespace.getId()).thenReturn(1L);
        when(namespaces.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(plugin));
        when(plugin.getOwnerId()).thenReturn("owner");

        assertThatThrownBy(() -> service.deletePluginFromPortal("global", "demo", "admin",
                Set.of("SKILL_ADMIN"), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(versions, submits, reviews, index, audit, storage);
    }

    @Test
    void portalDeleteByIdRejectsMissingNamespaceBeforeWriting() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(plugins.findById(7L)).thenReturn(Optional.of(plugin));
        when(plugin.getOwnerId()).thenReturn("owner");
        when(plugin.getNamespaceId()).thenReturn(1L);
        when(namespaces.findById(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deletePluginByIdFromPortal(7L, "owner", Set.of(), null))
                .isInstanceOf(DomainNotFoundException.class);
        verifyNoInteractions(versions, submits, reviews, index, audit, storage);
    }
}
