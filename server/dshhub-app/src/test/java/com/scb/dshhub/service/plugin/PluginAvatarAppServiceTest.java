package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginAvatarUpload;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.infra.jpa.PluginAvatarUploadJpaRepository;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PluginAvatarAppServiceTest {

    private static final String UPLOAD_ID = "upload-1";
    private static final String SOURCE_KEY = PluginAvatarUploadService.UPLOAD_KEY_PREFIX + UPLOAD_ID + ".png";
    private static final byte[] IMAGE = new byte[] {1, 2, 3};

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginOwnerAccessPolicy access = mock(PluginOwnerAccessPolicy.class);
    private final PluginAvatarUploadJpaRepository uploads = mock(PluginAvatarUploadJpaRepository.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final PluginStorageDeletionCompensationService cleanup =
            mock(PluginStorageDeletionCompensationService.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginAvatarAppService service = new PluginAvatarAppService(plugins, access, uploads, storage,
            audit, requestIds, index, cleanup, namespaces);
    private Plugin plugin;
    private PluginAvatarUpload upload;

    @BeforeEach
    void setUp() {
        plugin = new Plugin(1L, "demo", "@team/demo", "owner", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        upload = new PluginAvatarUpload(UPLOAD_ID, "owner", SOURCE_KEY, "sha", Instant.now().plusSeconds(60));
        when(plugins.findByNamespaceSlugAndSlug("team", "demo")).thenReturn(Optional.of(plugin));
        when(plugins.findLockedById(2L)).thenReturn(Optional.of(plugin));
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload));
        when(uploads.findById(UPLOAD_ID)).thenReturn(Optional.of(upload));
        when(storage.exists(SOURCE_KEY)).thenReturn(true);
        when(storage.getObject(SOURCE_KEY)).thenReturn(new ByteArrayInputStream(IMAGE));
    }

    @Test
    void ownerCanSaveWithoutCreatingAVersionAndReplacesOldIconOnCommit() {
        plugin.setActiveAvatarId("dsh/icons/old.png");
        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<String>> deletedCap = ArgumentCaptor.forClass(List.class);
        initSynchronization();
        try {
            service.save("team", "demo", "owner", UPLOAD_ID, Set.of(), null);
            verify(storage).putObject(keyCap.capture(), any(InputStream.class), eq((long) IMAGE.length),
                    eq("image/png"));
            assertThat(keyCap.getValue())
                    .matches("plugin-avatars/2/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.png");
            assertThat(plugin.getActiveAvatarId()).isEqualTo(keyCap.getValue());
            assertThat(upload.getObjectKey()).isNull();
            verify(storage, never()).deleteObjects(anyList());
            synchronizations().forEach(callback -> callback.afterCompletion(0));
            verify(storage).deleteObjects(deletedCap.capture());
            assertThat(deletedCap.getValue()).containsExactlyInAnyOrder("dsh/icons/old.png", SOURCE_KEY);
        } finally {
            clearSynchronization();
        }
        verify(audit).record(eq("owner"), eq(AuditAction.SUBMIT_PLUGIN_AVATAR), eq("PLUGIN"), eq(2L),
                isNull(), isNull(), isNull(), isNull());
        verify(index).rebuild();
    }

    @Test
    void saveDeletesTheNewIconOnRollback() {
        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<String>> deletedCap = ArgumentCaptor.forClass(List.class);
        initSynchronization();
        try {
            service.save("team", "demo", "owner", UPLOAD_ID, Set.of(), null);
            verify(storage).putObject(keyCap.capture(), any(InputStream.class), eq((long) IMAGE.length),
                    eq("image/png"));
            synchronizations().forEach(callback -> callback.afterCompletion(1));
            verify(storage).deleteObjects(deletedCap.capture());
            assertThat(deletedCap.getValue()).containsExactly(keyCap.getValue());
        } finally {
            clearSynchronization();
        }
    }

    @Test
    void saveRejectsOtherUploadersExpiredAndConsumedUploads() {
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(
                new PluginAvatarUpload(UPLOAD_ID, "other", SOURCE_KEY, "sha", Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.save("team", "demo", "owner", UPLOAD_ID, Set.of(), null))
                .isInstanceOf(DomainForbiddenException.class);

        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(
                new PluginAvatarUpload(UPLOAD_ID, "owner", SOURCE_KEY, "sha", Instant.now().minusSeconds(1))));
        assertThatThrownBy(() -> service.save("team", "demo", "owner", UPLOAD_ID, Set.of(), null))
                .isInstanceOf(DomainBadRequestException.class);

        PluginAvatarUpload consumed = new PluginAvatarUpload(UPLOAD_ID, "owner", SOURCE_KEY, "sha",
                Instant.now().plusSeconds(60));
        consumed.consume(9L);
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(consumed));
        assertThatThrownBy(() -> service.save("team", "demo", "owner", UPLOAD_ID, Set.of(), null))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainConflictException.class);

        verify(storage, never()).putObject(anyString(), any(InputStream.class), anyLong(), anyString());
    }

    @Test
    void deletionClearsThePointerAuditsOnceAndDeletesTheIconOnCommit() {
        plugin.setActiveAvatarId("dsh/icons/old.png");
        ArgumentCaptor<List<String>> deletedCap = ArgumentCaptor.forClass(List.class);
        initSynchronization();
        try {
            service.delete("team", "demo", "owner", Set.of(), null);
            service.delete("team", "demo", "owner", Set.of(), null);
            assertThat(plugin.getActiveAvatarId()).isNull();
            synchronizations().forEach(callback -> callback.afterCompletion(0));
            verify(storage).deleteObjects(deletedCap.capture());
            assertThat(deletedCap.getValue()).containsExactly("dsh/icons/old.png");
        } finally {
            clearSynchronization();
        }
        verify(audit).record(eq("owner"), eq(AuditAction.DELETE_PLUGIN_AVATAR), eq("PLUGIN"), eq(2L),
                isNull(), isNull(), isNull(), isNull());
        verify(index).rebuild();
    }

    @Test
    void avatarCleanupFailureIsRecordedForCompensation() {
        plugin.setActiveAvatarId("dsh/icons/old.png");
        doThrow(new IllegalStateException("storage down")).when(storage).deleteObjects(anyList());
        initSynchronization();
        try {
            service.delete("team", "demo", "owner", Set.of(), null);
            synchronizations().forEach(callback -> callback.afterCompletion(0));
            verify(cleanup).recordFailure(2L, "team", "demo", List.of("dsh/icons/old.png"),
                    "Avatar object cleanup failed");
        } finally {
            clearSynchronization();
        }
    }

    @Test
    void nonOwnersCannotSaveOrDelete() {
        assertThatThrownBy(() -> service.save("team", "demo", "other", UPLOAD_ID, Set.of(), null))
                .isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> service.delete("team", "demo", "other", Set.of(), null))
                .isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(uploads, storage, audit, index);
    }

    @Test
    void formerTeamMembersCannotWrite() {
        doThrow(new DomainForbiddenException("error.plugin.owner.readOnly"))
                .when(access).assertCanWrite(plugin, "owner", Set.of());
        assertThatThrownBy(() -> service.save("team", "demo", "owner", UPLOAD_ID, Set.of(), null))
                .isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(uploads, storage, audit, index);
    }

    @Test
    void activatePublishesTheVersionUploadAsANewImmutableIcon() {
        PluginVersion version = version(42L);
        version.setAvatarUploadId(UPLOAD_ID);
        ArgumentCaptor<String> keyCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<String>> deletedCap = ArgumentCaptor.forClass(List.class);
        initSynchronization();
        try {
            service.activate(version, plugin, null);
            verify(storage).putObject(keyCap.capture(), any(InputStream.class), eq((long) IMAGE.length),
                    eq("image/png"));
            assertThat(keyCap.getValue())
                    .matches("plugin-avatars/2/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.png");
            assertThat(plugin.getActiveAvatarId()).isEqualTo(keyCap.getValue());
            assertThat(upload.getObjectKey()).isNull();
            synchronizations().forEach(callback -> callback.afterCompletion(0));
            verify(storage).deleteObjects(deletedCap.capture());
            assertThat(deletedCap.getValue()).containsExactly(SOURCE_KEY);
        } finally {
            clearSynchronization();
        }
    }

    @Test
    void activateSkipsWhenTheStagedObjectIsMissing() {
        PluginVersion version = version(42L);
        version.setAvatarUploadId(UPLOAD_ID);
        when(storage.exists(SOURCE_KEY)).thenReturn(false);

        service.activate(version, plugin, null);

        assertThat(plugin.getActiveAvatarId()).isNull();
        verify(storage, never()).putObject(anyString(), any(InputStream.class), anyLong(), anyString());
    }

    @Test
    void activateRemovesTheCurrentAvatarAndSuppressesThePackageIcon() {
        PluginVersion version = version(42L);
        version.setSourcePayload(java.util.Map.of("avatarAction", "REMOVE"));
        plugin.setActiveAvatarId("dsh/icons/old.png");
        ArgumentCaptor<List<String>> deletedCap = ArgumentCaptor.forClass(List.class);
        initSynchronization();
        try {
            service.activate(version, plugin, staged("image/svg+xml", new byte[] {1}));
            assertThat(plugin.getActiveAvatarId()).isNull();
            synchronizations().forEach(callback -> callback.afterCompletion(0));
            verify(storage).deleteObjects(deletedCap.capture());
            assertThat(deletedCap.getValue()).containsExactly("dsh/icons/old.png");
        } finally {
            clearSynchronization();
        }
        verify(storage, never()).putObject(anyString(), any(InputStream.class), anyLong(), anyString());
    }

    @Test
    void activateFallsBackToThePackageIconOnlyWhenNoAvatarExists() {
        PluginVersion version = version(42L);
        service.activate(version, plugin, staged("image/svg+xml", new byte[] {1}));
        assertThat(plugin.getActiveAvatarId())
                .matches("plugin-avatars/2/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.svg");
        verify(storage).putObject(eq(plugin.getActiveAvatarId()), any(InputStream.class), eq(1L),
                eq("image/svg+xml"));

        Plugin pluginWithAvatar = new Plugin(1L, "demo", "@team/demo", "owner", PluginVisibility.PUBLIC);
        pluginWithAvatar.setActiveAvatarId("dsh/icons/existing.png");
        service.activate(version(43L), pluginWithAvatar, staged("image/svg+xml", new byte[] {1}));
        assertThat(pluginWithAvatar.getActiveAvatarId()).isEqualTo("dsh/icons/existing.png");
    }

    private static List<org.springframework.transaction.support.TransactionSynchronization> synchronizations() {
        return TransactionSynchronizationManager.getSynchronizations();
    }

    private static void initSynchronization() {
        TransactionSynchronizationManager.initSynchronization();
    }

    private static void clearSynchronization() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    private static PluginVersion version(Long id) {
        PluginVersion version = new PluginVersion(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "owner");
        ReflectionTestUtils.setField(version, "id", id);
        return version;
    }

    private static StagedPackage staged(String contentType, byte[] icon) {
        return new StagedPackage(1L, "@team/demo", "1.0.0", PluginSourceType.NPM, PluginSubmitSource.ZIP,
                null, "tarball", 1L, "sha512", null, null, icon, "svg", contentType);
    }
}
