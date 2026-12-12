package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginAvatarUpload;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginAvatarUploadResponse;
import com.scb.dshhub.infra.jpa.PluginAvatarUploadJpaRepository;
import com.scb.dshhub.service.SkillAvatarImageProcessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 插件头像暂存的三段边界：上传、受理绑定、上架生效。 */
class PluginAvatarUploadServiceTest {

    private static final String ACTOR = "author";
    private static final String UPLOAD_ID = "upload-1";
    private static final String OBJECT_KEY = PluginAvatarUploadService.UPLOAD_KEY_PREFIX + UPLOAD_ID + ".png";
    private static final byte[] IMAGE = new byte[] {1, 2, 3};

    private PluginAvatarUploadJpaRepository uploads;
    private SkillAvatarImageProcessor images;
    private ObjectStorageService storage;
    private PluginIconStorePort iconStore;
    private PluginAvatarUploadService service;

    @BeforeEach
    void setUp() {
        uploads = mock(PluginAvatarUploadJpaRepository.class);
        images = mock(SkillAvatarImageProcessor.class);
        storage = mock(ObjectStorageService.class);
        iconStore = mock(PluginIconStorePort.class);
        lenient().when(images.normalize(any())).thenReturn(new byte[] {9, 9, 9});
        service = new PluginAvatarUploadService(uploads, images, storage, iconStore);
    }

    @Test
    @DisplayName("upload：重新编码后写私有键，返回值与技能侧同形（uploadId/previewUrl/expiresAt）")
    void uploadStagesAPrivateCopy() {
        PluginAvatarUploadResponse response = service.upload(ACTOR, IMAGE);

        verify(storage).putObject(eq(PluginAvatarUploadService.UPLOAD_KEY_PREFIX
                + response.uploadId() + ".png"), any(InputStream.class), eq(3L), eq("image/png"));
        verify(uploads).saveAndFlush(any(PluginAvatarUpload.class));
        assertThat(response.previewUrl())
                .isEqualTo("/api/web/plugins/avatar-uploads/" + response.uploadId() + "/image");
        assertThat(response.expiresAt()).isAfter(Instant.now());
    }

    @Test
    @DisplayName("upload：未登录（actor 为空）直接 403，不落对象也不建行")
    void uploadRequiresAnAuthenticatedActor() {
        assertThatThrownBy(() -> service.upload(null, IMAGE))
                .isInstanceOf(DomainForbiddenException.class);

        verify(storage, never()).putObject(anyString(), any(InputStream.class), anyLong(), anyString());
        verify(uploads, never()).saveAndFlush(any(PluginAvatarUpload.class));
    }

    @Test
    @DisplayName("preview：只有上传者本人可读；别人读 403，过期读 404")
    void previewIsOwnerScopedAndExpires() {
        when(uploads.findById(UPLOAD_ID)).thenReturn(Optional.of(upload(ACTOR,
                Instant.now().plusSeconds(60))));

        assertThatThrownBy(() -> service.preview(UPLOAD_ID, "someone-else"))
                .isInstanceOf(DomainForbiddenException.class);

        when(uploads.findById(UPLOAD_ID)).thenReturn(Optional.of(upload(ACTOR,
                Instant.now().minusSeconds(1))));
        assertThatThrownBy(() -> service.preview(UPLOAD_ID, ACTOR))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    @DisplayName("bind：把暂存票据 id 记到版本上（不复制对象键），并把上传标记为已消费")
    void bindFreezesTheUploadOntoTheVersion() {
        PluginVersion version = version(42L);
        PluginAvatarUpload upload = upload(ACTOR, Instant.now().plusSeconds(60));
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload));
        when(storage.exists(OBJECT_KEY)).thenReturn(true);

        service.bind(version, ACTOR, UPLOAD_ID);

        assertThat(version.getAvatarUploadId()).isEqualTo(UPLOAD_ID);
        assertThat(upload.getPluginVersionId()).isEqualTo(42L);
    }

    @Test
    @DisplayName("bind：同一上传被另一个版本抢用是 409，不是覆盖")
    void bindRejectsAConsumedUpload() {
        PluginVersion version = version(42L);
        PluginAvatarUpload upload = upload(ACTOR, Instant.now().plusSeconds(60));
        upload.consume(7L);
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload));

        assertThatThrownBy(() -> service.bind(version, ACTOR, UPLOAD_ID))
                .isInstanceOf(DomainConflictException.class);
        assertThat(version.getAvatarUploadId()).isNull();
    }

    @Test
    @DisplayName("bind：过期或对象已删的暂存不可受理（400）")
    void bindRejectsExpiredOrMissingObjects() {
        PluginVersion version = version(42L);
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload(ACTOR,
                Instant.now().minusSeconds(5))));
        assertThatThrownBy(() -> service.bind(version, ACTOR, UPLOAD_ID))
                .isInstanceOf(DomainBadRequestException.class);

        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload(ACTOR,
                Instant.now().plusSeconds(60))));
        when(storage.exists(OBJECT_KEY)).thenReturn(false);
        assertThatThrownBy(() -> service.bind(version, ACTOR, UPLOAD_ID))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    @DisplayName("activate：上架时复制进公开图标存储并写 active_avatar_id")
    void activateCopiesIntoThePublicIconStore() {
        PluginVersion version = version(42L);
        version.setAvatarUploadId(UPLOAD_ID);
        Plugin plugin = plugin();
        when(uploads.findById(UPLOAD_ID)).thenReturn(Optional.of(upload(ACTOR,
                Instant.now().plusSeconds(60))));
        when(storage.exists(OBJECT_KEY)).thenReturn(true);
        when(storage.getObject(OBJECT_KEY)).thenReturn(new ByteArrayInputStream(IMAGE));
        when(iconStore.put(anyString(), any(byte[].class), eq("image/png"))).thenReturn("dsh/icons/abc.png");

        service.activate(version, plugin);

        verify(iconStore).put(anyString(), eq(IMAGE), eq("image/png"));
        assertThat(plugin.getActiveAvatarId()).isEqualTo("dsh/icons/abc.png");
    }

    @Test
    @DisplayName("activate：票据行的对象键被清掉时按 id 推导规则兜底，头像不因此丢失")
    void activateFallsBackToTheDerivedKeyWhenTheTicketLostItsObjectKey() {
        PluginVersion version = version(42L);
        version.setAvatarUploadId(UPLOAD_ID);
        PluginAvatarUpload cleared = upload(ACTOR, Instant.now().plusSeconds(60));
        cleared.clearObjectKey();
        when(uploads.findById(UPLOAD_ID)).thenReturn(Optional.of(cleared));
        when(storage.exists(OBJECT_KEY)).thenReturn(true);
        when(storage.getObject(OBJECT_KEY)).thenReturn(new ByteArrayInputStream(IMAGE));
        when(iconStore.put(anyString(), any(byte[].class), eq("image/png"))).thenReturn("dsh/icons/abc.png");

        service.activate(version, plugin());

        verify(storage).exists(OBJECT_KEY);
    }

    @Test
    @DisplayName("activate：没有头像的版本不碰图标存储（包内图标兜底在调用方）")
    void activateWithoutAvatarLeavesTheIconAlone() {
        service.activate(version(42L), plugin());

        verify(iconStore, never()).put(anyString(), any(byte[].class), anyString());
    }

    @Test
    void independentSaveConsumesUploadAndUsesANewIconKey() {
        PluginAvatarUpload upload = upload(ACTOR, Instant.now().plusSeconds(60));
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload));
        when(storage.getObject(OBJECT_KEY)).thenReturn(new ByteArrayInputStream(IMAGE));
        when(iconStore.put(anyString(), any(byte[].class), eq("image/png"))).thenReturn("dsh/icons/new.png");
        Plugin plugin = plugin();
        service.applyIndependent(plugin, "team", ACTOR, UPLOAD_ID, mock(PluginStorageDeletionCompensationService.class));
        assertThat(plugin.getActiveAvatarId()).isEqualTo("dsh/icons/new.png");
        assertThat(upload.getObjectKey()).isNull();
        assertThatThrownBy(() -> service.applyIndependent(plugin, "team", ACTOR, UPLOAD_ID, mock(PluginStorageDeletionCompensationService.class)))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void independentSaveRejectsOtherUploadersAndExpiredUploads() {
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload("other", Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.applyIndependent(plugin(), "team", ACTOR, UPLOAD_ID, mock(PluginStorageDeletionCompensationService.class)))
                .isInstanceOf(DomainForbiddenException.class);
        when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload(ACTOR, Instant.now().minusSeconds(60))));
        assertThatThrownBy(() -> service.applyIndependent(plugin(), "team", ACTOR, UPLOAD_ID, mock(PluginStorageDeletionCompensationService.class)))
                .isInstanceOf(DomainBadRequestException.class);
        verify(iconStore, never()).put(anyString(), any(byte[].class), anyString());
    }

    @Test
    void independentSaveCleansNewObjectOnRollbackAndStagesOnCommit() {
        for (int status : new int[] {0, 1}) {
            PluginAvatarUpload upload = upload(ACTOR, Instant.now().plusSeconds(60));
            when(uploads.findLockedById(UPLOAD_ID)).thenReturn(Optional.of(upload));
            when(storage.getObject(OBJECT_KEY)).thenReturn(new ByteArrayInputStream(IMAGE));
            when(iconStore.put(anyString(), any(byte[].class), eq("image/png"))).thenReturn("dsh/icons/new.png");
            org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
            try {
                service.applyIndependent(plugin(), "team", ACTOR, UPLOAD_ID, mock(PluginStorageDeletionCompensationService.class));
                verify(storage, never()).deleteObject(status == 0 ? OBJECT_KEY : "dsh/icons/new.png");
                var callbacks = org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
                callbacks.forEach(callback -> callback.afterCompletion(status));
                verify(storage).deleteObject(status == 0 ? OBJECT_KEY : "dsh/icons/new.png");
            } finally {
                org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
                org.mockito.Mockito.clearInvocations(storage);
            }
        }
    }

    @Test
    void listedVersionCanRemoveTheCurrentAvatarWithoutConsumingAnUpload() {
        PluginVersion version = version(42L);
        version.setSourcePayload(java.util.Map.of("avatarAction", "REMOVE"));
        Plugin plugin = plugin();
        plugin.setActiveAvatarId("dsh/icons/old.png");
        service.activate(version, plugin);
        assertThat(plugin.getActiveAvatarId()).isNull();
        verify(iconStore, never()).put(anyString(), any(byte[].class), anyString());
    }

    private static PluginAvatarUpload upload(String actor, Instant expiresAt) {
        return new PluginAvatarUpload(UPLOAD_ID, actor, OBJECT_KEY, "sha", expiresAt);
    }

    private static PluginVersion version(Long id) {
        PluginVersion version = new PluginVersion(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, ACTOR);
        ReflectionTestUtils.setField(version, "id", id);
        return version;
    }

    private static Plugin plugin() {
        return new Plugin(1L, "demo", "@team/demo", ACTOR, PluginVisibility.PUBLIC);
    }
}
