package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginAvatarUpload;
import com.scb.dshhub.domain.plugin.PluginVersion;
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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 插件头像私有暂存，与技能侧 {@code SkillAvatarUploadService} 同职责：
 *
 * <ul>
 *   <li>{@link #upload}：重新编码成 512 内的方图，写私有键 {@code plugin-avatars/uploads/{uuid}.png}，
 *       24 小时过期；对象先写、行后写，事务回滚时删对象；</li>
 *   <li>{@link #preview}：仅上传者本人可看，过期或对象键已清空即 404；</li>
 *   <li>{@link #bind}：受理时把上传绑定到版本（写 {@code plugin_version.avatar_upload_id}），
 *       归属人与消费状态在这一步校验。</li>
 * </ul>
 *
 * <p>公开图标的落盘、替换、删除与补偿在 {@code PluginAvatarAppService}，本类不碰公开键。
 */
@Service
public class PluginAvatarUploadService {

    public static final String UPLOAD_KEY_PREFIX = "plugin-avatars/uploads/";
    /** 与技能侧同一口径：24 小时未消费即作废。 */
    private static final long TTL_SECONDS = 24 * 60 * 60;
    private static final String STORED_CONTENT_TYPE = "image/png";

    private final PluginAvatarUploadJpaRepository uploads;
    private final SkillAvatarImageProcessor images;
    private final ObjectStorageService storage;

    public PluginAvatarUploadService(PluginAvatarUploadJpaRepository uploads,
                                     SkillAvatarImageProcessor images,
                                     ObjectStorageService storage) {
        this.uploads = uploads;
        this.images = images;
        this.storage = storage;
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

    /** 读取私有暂存对象；读取失败按存储异常上抛。 */
    static byte[] readObject(ObjectStorageService storage, String key) {
        try (InputStream stream = storage.getObject(key)) {
            return stream.readAllBytes();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("failed to read the staged plugin avatar", e);
        }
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
