package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginAvatarUpload;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.infra.jpa.PluginAvatarUploadJpaRepository;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.SkillAvatarImageProcessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 插件头像生命周期，与技能侧 {@code SkillAvatarAppService} 同一分工：
 * 所有权与锁、公开图标落盘、替换/清除、审计与索引刷新都在这里；审批流程按插件侧约定省略。
 *
 * <p>公开图标使用新的不可变对象键，替换只切 {@code plugin.active_avatar_id}：事务回滚删新对象，
 * 提交后删被替换的旧图标与已消费的私有暂存；删除失败进入插件对象清理补偿通道。
 * 随版本上架的头像仍在版本上架点生效，包内图标只在插件尚无头像时兜底。
 */
@Service
public class PluginAvatarAppService {

    private static final Logger log = LoggerFactory.getLogger(PluginAvatarAppService.class);
    private static final String STORED_CONTENT_TYPE = "image/png";

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entities;

    private final PluginRepository plugins;
    private final PluginOwnerAccessPolicy ownerAccess;
    private final PluginAvatarUploadJpaRepository uploads;
    private final ObjectStorageService storage;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final PluginIndexService index;
    private final PluginStorageDeletionCompensationService cleanup;
    private final NamespaceRepository namespaces;

    public PluginAvatarAppService(PluginRepository plugins, PluginOwnerAccessPolicy ownerAccess,
            PluginAvatarUploadJpaRepository uploads, ObjectStorageService storage, AuditLogService audit,
            RequestIdAccessor requestIds, PluginIndexService index,
            PluginStorageDeletionCompensationService cleanup, NamespaceRepository namespaces) {
        this.plugins = plugins;
        this.ownerAccess = ownerAccess;
        this.uploads = uploads;
        this.storage = storage;
        this.audit = audit;
        this.requestIds = requestIds;
        this.index = index;
        this.cleanup = cleanup;
        this.namespaces = namespaces;
    }

    @Transactional
    public void save(String namespace, String slug, String actor, String uploadId,
            Set<String> platformRoles, AuditRequestContext context) {
        Plugin plugin = lockOwned(namespace, slug, actor, platformRoles);
        PluginAvatarUpload upload = uploads.findLockedById(uploadId)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.avatar.notFound"));
        requireUploader(upload, actor);
        if (upload.getPluginVersionId() != null || upload.getObjectKey() == null) {
            throw new DomainConflictException("error.plugin.avatar.invalidUpload");
        }
        if (!upload.getExpiresAt().isAfter(Instant.now())) {
            throw new DomainBadRequestException("error.plugin.avatar.uploadExpired");
        }
        String sourceKey = upload.getObjectKey();
        if (!storage.exists(sourceKey)) {
            throw new DomainBadRequestException("error.plugin.avatar.invalidUpload");
        }
        byte[] bytes = PluginAvatarUploadService.readObject(storage, sourceKey);
        String key = publishNewIcon(plugin, namespace, bytes, STORED_CONTENT_TYPE);
        String previous = plugin.getActiveAvatarId();
        upload.clearObjectKey();
        plugin.setActiveAvatarId(key);
        plugins.save(plugin);
        List<String> obsolete = new ArrayList<>();
        if (previous != null && !previous.equals(key)) {
            obsolete.add(previous);
        }
        obsolete.add(sourceKey);
        deleteOnCommit(plugin, namespace, obsolete);
        record(plugin, actor, AuditAction.SUBMIT_PLUGIN_AVATAR, context);
        index.rebuild();
    }

    @Transactional
    public void delete(String namespace, String slug, String actor, Set<String> platformRoles,
            AuditRequestContext context) {
        Plugin plugin = lockOwned(namespace, slug, actor, platformRoles);
        String previous = plugin.getActiveAvatarId();
        if (previous == null) return;
        plugin.setActiveAvatarId(null);
        plugins.save(plugin);
        deleteOnCommit(plugin, namespace, List.of(previous));
        record(plugin, actor, AuditAction.DELETE_PLUGIN_AVATAR, context);
        index.rebuild();
    }

    /**
     * 版本上架落点：随版本提交的头像生效；{@code avatarAction=REMOVE} 清空当前头像并抑制包内图标兜底；
     * 插件尚无头像时才用包内声明的图标兜底。
     *
     * <p>私有图丢失只记 warn 并跳过：头像缺失不该阻断一个已经合格的版本上架，前端对无图插件
     * 本来就有首字母占位。
     */
    public void activate(PluginVersion version, Plugin plugin, StagedPackage staged) {
        String namespace = namespaceSlug(plugin);
        String previous = plugin.getActiveAvatarId();
        if ("REMOVE".equals(version.getSourcePayload().get("avatarAction"))) {
            if (previous != null && !previous.isBlank()) {
                plugin.setActiveAvatarId(null);
                deleteOnCommit(plugin, namespace, List.of(previous));
            }
            return;
        }
        String uploadId = version.getAvatarUploadId();
        if (uploadId != null && !uploadId.isBlank()) {
            // 票据行是耐久记录：键仍从行上取，行被误清理时按 id 推导规则兜底。
            PluginAvatarUpload upload = uploads.findById(uploadId).orElse(null);
            String sourceKey = upload == null ? null : upload.getObjectKey();
            if (sourceKey == null || sourceKey.isBlank()) {
                sourceKey = PluginAvatarUploadService.privateObjectKey(uploadId);
            }
            if (!storage.exists(sourceKey)) {
                log.warn("Plugin avatar object is missing before listing: {}", sourceKey);
                return;
            }
            byte[] bytes = PluginAvatarUploadService.readObject(storage, sourceKey);
            if (bytes.length == 0 || bytes.length > SkillAvatarImageProcessor.MAX_BYTES) {
                log.warn("Plugin avatar object has an unexpected size: {}", sourceKey);
                return;
            }
            String key = publishNewIcon(plugin, namespace, bytes, STORED_CONTENT_TYPE);
            plugin.setActiveAvatarId(key);
            if (upload != null) {
                upload.clearObjectKey();
            }
            List<String> obsolete = new ArrayList<>();
            if (previous != null && !previous.equals(key)) {
                obsolete.add(previous);
            }
            if (!sourceKey.equals(key)) {
                obsolete.add(sourceKey);
            }
            deleteOnCommit(plugin, namespace, obsolete);
            return;
        }
        if (staged != null && staged.hasIcon() && plugin.getActiveAvatarId() == null) {
            String contentType = staged.iconContentType();
            String key = PluginMarketContract.iconObjectKey(
                    PluginMarketContract.pluginKey(plugin.getPackageName()),
                    PluginMarketContract.iconExtension(contentType));
            byte[] bytes = staged.iconBytes();
            storage.putObject(key, new ByteArrayInputStream(bytes), bytes.length, contentType);
            deleteOnRollback(plugin, namespace, key);
            plugin.setActiveAvatarId(key);
        }
    }

    /** 写入新的不可变公开图标并登记回滚清理；事务未提交前旧头像不受影响。 */
    private String publishNewIcon(Plugin plugin, String namespace, byte[] bytes, String contentType) {
        String key = PluginMarketContract.newIconObjectKey(contentType);
        storage.putObject(key, new ByteArrayInputStream(bytes), bytes.length, contentType);
        deleteOnRollback(plugin, namespace, key);
        return key;
    }

    private void deleteOnCommit(Plugin plugin, String namespace, List<String> keys) {
        if (keys.isEmpty()) return;
        registerCleanup(plugin, namespace, true, () -> deleteObjectsQuietly(plugin, namespace, keys));
    }

    private void deleteOnRollback(Plugin plugin, String namespace, String key) {
        registerCleanup(plugin, namespace, false, () -> deleteObjectsQuietly(plugin, namespace, List.of(key)));
    }

    private void registerCleanup(Plugin plugin, String namespace, boolean onCommit, Runnable cleanupAction) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if ((status == STATUS_COMMITTED) == onCommit) {
                    cleanupAction.run();
                }
            }
        });
    }

    private void deleteObjectsQuietly(Plugin plugin, String namespace, List<String> keys) {
        try {
            storage.deleteObjects(keys);
        } catch (RuntimeException failure) {
            try {
                cleanup.recordFailure(plugin.getId(), namespace, plugin.getSlug(), keys,
                        "Avatar object cleanup failed");
            } catch (RuntimeException compensationFailure) {
                log.error("Plugin avatar cleanup compensation failed for plugin {}", plugin.getId());
            }
        }
    }

    private Plugin lockOwned(String namespace, String slug, String actor, Set<String> roles) {
        Plugin found = plugins.findByNamespaceSlugAndSlug(namespace, slug)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.avatar.notFound"));
        Plugin plugin = plugins.findLockedById(found.getId())
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.avatar.notFound"));
        if (entities != null) entities.refresh(plugin);
        if (actor == null || !Objects.equals(actor, plugin.getOwnerId()))
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        ownerAccess.assertCanWrite(plugin, actor, roles == null ? Set.of() : roles);
        if (plugin.getStatus() != PluginStatus.ACTIVE || plugin.isHidden())
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        return plugin;
    }

    private void requireUploader(PluginAvatarUpload upload, String actor) {
        if (actor == null || actor.isBlank() || !upload.getUploadedBy().equals(actor)) {
            throw new DomainForbiddenException("error.plugin.avatar.ownerOnly");
        }
    }

    private String namespaceSlug(Plugin plugin) {
        return namespaces.findById(plugin.getNamespaceId())
                .map(Namespace::getSlug)
                .orElse(String.valueOf(plugin.getNamespaceId()));
    }

    private void record(Plugin plugin, String actor, AuditAction action, AuditRequestContext context) {
        audit.record(actor, action, "PLUGIN", plugin.getId(), requestIds.current(),
                context == null ? null : context.clientIp(), context == null ? null : context.userAgent(), null);
    }
}
