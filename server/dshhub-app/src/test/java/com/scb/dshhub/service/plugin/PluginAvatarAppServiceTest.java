package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PluginAvatarAppServiceTest {
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginOwnerAccessPolicy access = mock(PluginOwnerAccessPolicy.class);
    private final PluginAvatarUploadService uploads = mock(PluginAvatarUploadService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final PluginStorageDeletionCompensationService cleanup = mock(PluginStorageDeletionCompensationService.class);
    private final PluginAvatarAppService service = new PluginAvatarAppService(plugins, access, uploads, audit, requestIds, index, cleanup);
    private Plugin plugin;

    @BeforeEach void setUp() {
        plugin = new Plugin(1L, "demo", "@team/demo", "owner", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        when(plugins.findByNamespaceSlugAndSlug("team", "demo")).thenReturn(Optional.of(plugin));
        when(plugins.findLockedById(2L)).thenReturn(Optional.of(plugin));
    }

    @Test void ownerCanSaveWithoutCreatingAVersion() {
        service.save("team", "demo", "owner", "upload", Set.of(), null);
        verify(uploads).applyIndependent(plugin, "team", "owner", "upload", cleanup);
        verify(audit).record(eq("owner"), eq(AuditAction.PLUGIN_AVATAR_SAVED), eq("PLUGIN"), eq(2L), isNull(), isNull(), isNull(), isNull());
        verify(index).rebuild();
    }

    @Test void deletionClearsThePointerAndAuditsOnce() {
        plugin.setActiveAvatarId("dsh/icons/test.png");
        service.delete("team", "demo", "owner", Set.of(), null);
        service.delete("team", "demo", "owner", Set.of(), null);
        assertThat(plugin.getActiveAvatarId()).isNull();
        verify(audit).record(eq("owner"), eq(AuditAction.PLUGIN_AVATAR_REMOVED), eq("PLUGIN"), eq(2L), isNull(), isNull(), isNull(), isNull());
        verify(index).rebuild();
    }

    @Test void nonOwnersCannotSaveOrDelete() {
        assertThatThrownBy(() -> service.save("team", "demo", "other", "upload", Set.of(), null)).isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> service.delete("team", "demo", "other", Set.of(), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(uploads, audit, index);
    }

    @Test void formerTeamMembersCannotWrite() {
        doThrow(new DomainForbiddenException("error.plugin.owner.readOnly")).when(access).assertCanWrite(plugin, "owner", Set.of());
        assertThatThrownBy(() -> service.save("team", "demo", "owner", "upload", Set.of(), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(uploads, audit, index);
    }
}
