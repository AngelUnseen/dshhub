package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginAvatarUpload;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginAvatarUploadResponse;
import com.scb.dshhub.infra.jpa.PluginAvatarUploadJpaRepository;
import com.scb.dshhub.service.SkillAvatarImageProcessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 插件头像私有暂存与生效。
 *
 * <p>三段职责，边界与技能侧 {@code SkillAvatarUploadService} + {@code SkillAvatarAppService} 对齐：
 * <ol>
 *   <li>{@link #upload}：重新编码成 512 内的方图，写私有键 {@code plugin-avatars/uploads/{uuid}.png}，
 *       24 小时过期；对象先写、行后写，事务回滚时删对象；</li>
 *   <li>{@link #bind}：受理时把上传绑定到版本（写 {@code plugin_version.avatar_upload_id}），
 *       归属人与消费状态在这一步校验；</li>
 *   <li>{@link #activate}：版本真正上架时把私有图复制进 {@code dsh/icons/{pluginKey}.png}
 *       并写 {@code plugin.active_avatar_id}。</li>
 * </ol>
 *
 * <p>随版本提交的头像在上架后生效；作者也可独立保存或删除当前头像，直接生效，
 * 不创建新版本或审核任务。
 */
@Service
public class PluginAvatarUploadService {

    private static final Logger log = LoggerFactory.getLogger(PluginAvatarUploadService.class);

    public static final String UPLOAD_KEY_PREFIX = "plugin-avatars/uploads/";
    /** 与技能侧同一口径：24 小时未消费即作废。 */
    private static final long TTL_SECONDS = 24 * 60 * 60;
    private static final String STORED_CONTENT_TYPE = "image/png";

    private final PluginAvatarUploadJpaRepository uploads;
    private final SkillAvatarImageProcessor images;
    private final ObjectStorageService storage;
    private final PluginIconStorePort iconStore;

    public PluginAvatarUploadService(PluginAvatarUploadJpaRepository uploads,
                                     SkillAvatarImageProcessor images,
                                     ObjectStorageService storage,
                                     PluginIconStorePort iconStore) {
        this.uploads = uploads;
        this.images = images;
        this.storage = storage;
        this.iconStore = iconStore;
    }

    /** 暂存一张头像：入参是用户裁剪后的最终方图，服务端仍重新编码，不信任客户端像素。 */
    @Transactional
    public PluginAvatarUploadResponse upload(String actor, byte[] image) {
        requireAuthenticated(actor);
        byte[] normalized = images.normalize(image);
        String id = UUID.randomUUID().toString();
        String key = privateObjectKey(id);
        storage.putObject(key, new ByteArrayInputStream(normalized), normalized.length, STORED_CONTENT_TYPE);
        // 事务回滚时删掉刚写出的对象；没有活动事务（单测 / 非事务调用）时跳过注册。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int result) {
                    if (result != STATUS_COMMITTED) {
                        storage.deleteObject(key);
                    }
                }
            });
        }
        Instant expiresAt = Instant.now().plusSeconds(TTL_SECONDS);
        uploads.saveAndFlush(new PluginAvatarUpload(id, actor, key, sha256(normalized), expiresAt));
        return new PluginAvatarUploadResponse(id,
                "/api/web/plugins/avatar-uploads/" + id + "/image", expiresAt);
    }

    /** 只有上传者本人能看自己的暂存图；预览页在受理前用它回显。 */
    @Transactional(readOnly = true)
    public InputStream preview(String id, String actor) {
        PluginAvatarUpload upload = uploads.findById(id).orElseThrow(this::notFound);
        requireUploader(upload, actor);
        if (upload.getObjectKey() == null || !upload.getExpiresAt().isAfter(Instant.now())) {
            throw notFound();
        }
        return storage.getObject(upload.getObjectKey());
    }

    /**
     * 受理时消费一次暂存：把票据 id 写到版本上，并把上传标记为已绑定。
     *
     * <p>版本只引用票据，不复制对象键——与技能侧 {@code skill_avatar_upload.candidate_id} 同一角色；
     * 私有图的对象键仍由票据行唯一持有（{@link #privateObjectKey}）。
     *
     * <p>幂等由调用方保证（受理本身按 fileId 重放）；这里只处理「同一上传被另一个版本抢用」，
     * 那是 409 而不是覆盖——两个版本共用一个私有键会让清理与审计都说不清归属。
     */
    @Transactional
    public void bind(PluginVersion version, String actor, String uploadId) {
        PluginAvatarUpload upload = uploads.findLockedById(uploadId).orElseThrow(this::notFound);
        requireUploader(upload, actor);
        if (upload.getPluginVersionId() != null
                && !upload.getPluginVersionId().equals(version.getId())) {
            throw new DomainConflictException("error.plugin.avatar.invalidUpload");
        }
        if (upload.getObjectKey() == null || !upload.getExpiresAt().isAfter(Instant.now())) {
            throw new DomainBadRequestException("error.plugin.avatar.uploadExpired");
        }
        if (!storage.exists(upload.getObjectKey())) {
            throw new DomainBadRequestException("error.plugin.avatar.invalidUpload");
        }
        version.setAvatarUploadId(upload.getId());
        upload.consume(version.getId());
    }

    /** 私有暂存图的唯一键规则；票据 id 就是 uuid，键由它推导，版本行不再复制一份。 */
    static String privateObjectKey(String uploadId) {
        return UPLOAD_KEY_PREFIX + uploadId + ".png";
    }

    /**
     * 上架时把私有头像复制进公开图标存储，并写入 {@code plugin.active_avatar_id}。
     *
     * <p>调用点只有三个版本上架落点（同步上架 / 审核通过 / 代发完成），顺序固定在
     * {@code pointToLatestVersion} 之后、包内图标兜底之前。
     *
     * <p>私有图丢失（被误清理、外部删除）只记 warn 并跳过：头像缺失不该阻断一个已经合格的版本上架，
     * 前端对无图插件本来就有首字母占位。
     */
    public void activate(PluginVersion version, Plugin plugin) {
        if ("REMOVE".equals(version.getSourcePayload().get("avatarAction"))) {
            plugin.setActiveAvatarId(null);
            return;
        }
        String uploadId = version.getAvatarUploadId();
        if (uploadId == null || uploadId.isBlank()) {
            return;
        }
        // 票据行是耐久记录：键仍从行上取，行被误清理时按 id 推导规则兜底。
        String sourceKey = uploads.findById(uploadId)
                .map(PluginAvatarUpload::getObjectKey)
                .orElse(null);
        if (sourceKey == null || sourceKey.isBlank()) {
            sourceKey = privateObjectKey(uploadId);
        }
        if (!storage.exists(sourceKey)) {
            log.warn("Plugin avatar object is missing before listing: {}", sourceKey);
            return;
        }
        byte[] bytes;
        try (InputStream stream = storage.getObject(sourceKey)) {
            bytes = stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read the staged plugin avatar", e);
        }
        if (bytes.length == 0 || bytes.length > SkillAvatarImageProcessor.MAX_BYTES) {
            log.warn("Plugin avatar object has an unexpected size: {}", sourceKey);
            return;
        }
        String stored = iconStore.put(PluginMarketContract.pluginKey(plugin.getPackageName()),
                bytes, STORED_CONTENT_TYPE);
        plugin.setActiveAvatarId(stored);
    }

    /** Consume an upload directly; immutable keys avoid changing the old image on rollback. */
    @Transactional
    public void applyIndependent(Plugin plugin, String namespace, String actor, String uploadId,
            PluginStorageDeletionCompensationService cleanup) {
        PluginAvatarUpload upload = uploads.findLockedById(uploadId).orElseThrow(this::notFound);
        requireUploader(upload, actor);
        if (upload.getPluginVersionId() != null || upload.getObjectKey() == null)
            throw new DomainConflictException("error.plugin.avatar.invalidUpload");
        if (!upload.getExpiresAt().isAfter(Instant.now()))
            throw new DomainBadRequestException("error.plugin.avatar.uploadExpired");
        String source = upload.getObjectKey();
        byte[] bytes;
        try (InputStream stream = storage.getObject(source)) {
            bytes = stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String key = iconStore.put(PluginMarketContract.pluginKey("avatar:" + UUID.randomUUID()),
                bytes, STORED_CONTENT_TYPE);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    String obsolete = status == STATUS_COMMITTED ? source : key;
                    try {
                        storage.deleteObject(obsolete);
                    } catch (RuntimeException failure) {
                        try {
                            cleanup.recordFailure(plugin.getId(), namespace, plugin.getSlug(),
                                    java.util.List.of(obsolete), "Avatar object cleanup failed");
                        } catch (RuntimeException compensationFailure) {
                            log.error("Plugin avatar cleanup compensation failed for plugin {}", plugin.getId());
                        }
                    }
                }
            });
        }
        upload.clearObjectKey();
        plugin.setActiveAvatarId(key);
    }

    private void requireAuthenticated(String actor) {
        if (actor == null || actor.isBlank()) {
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        }
    }

    private void requireUploader(PluginAvatarUpload upload, String actor) {
        requireAuthenticated(actor);
        if (!upload.getUploadedBy().equals(actor)) {
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        }
    }

    private String sha256(byte[] image) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.plugin.avatar.notFound");
    }
}
