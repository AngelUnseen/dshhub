package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.preview.PluginPreview;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 过期预检行的回收（决策定稿 §五）。
 *
 * <p>三条语义，缺一条就会删错东西：
 * <ol>
 *   <li><b>引用即保留</b>：{@code plugin_version.staged_tarball_key} 命中该 key 就跳过，
 *       与 {@code expires_at} 无关。一个 3 天前 preview、昨天才 publish 的包，
 *       它的对象仍被版本引用着，删掉等于删掉可代发的制品；</li>
 *   <li><b>先删库后删对象</b>：对象删除挂在 {@code afterCommit} 上。顺序反过来的话，
 *       事务回滚会留下「行还在、对象已没了」的预检行，用户 publish 时才炸；</li>
 *   <li><b>删除失败落补偿</b>：对象删除失败不能只写一行日志——行已经删了，
 *       没有补偿记录就意味着这个对象永久成为孤儿。</li>
 * </ol>
 */
@Service
public class PluginPreviewCleanupService {

    private static final Logger log = LoggerFactory.getLogger(PluginPreviewCleanupService.class);

    /** 单轮上限：清理是后台任务，不需要一次扫完整张表。 */
    static final int BATCH_SIZE = 200;

    private final PluginPreviewRepository previews;
    private final PluginVersionRepository versions;
    private final NamespaceRepository namespaces;
    private final ObjectStorageService objectStorage;
    private final PluginStorageDeletionCompensationService compensationService;
    private final Clock clock;

    public PluginPreviewCleanupService(PluginPreviewRepository previews,
                                       PluginVersionRepository versions,
                                       NamespaceRepository namespaces,
                                       ObjectStorageService objectStorage,
                                       PluginStorageDeletionCompensationService compensationService,
                                       Clock clock) {
        this.previews = previews;
        this.versions = versions;
        this.namespaces = namespaces;
        this.objectStorage = objectStorage;
        this.compensationService = compensationService;
        this.clock = clock;
    }

    /**
     * 回收一轮过期且未被引用的预检行，返回本轮删除的行数。
     *
     * <p>整个方法是一个事务：取批（{@code for update skip locked}）→ 判引用 → 删行 → flush，
     * 对象删除排到提交之后。多实例同时运行时 {@code skip locked} 保证每个实例取到不同的批。
     */
    @Transactional
    public int purgeExpired() {
        List<PluginPreview> expired = previews.findExpiredForUpdate(Instant.now(clock), BATCH_SIZE);
        if (expired.isEmpty()) {
            return 0;
        }
        Map<Long, String> namespaceSlugs = new HashMap<>();
        List<PurgedObject> purged = new ArrayList<>();
        for (PluginPreview preview : expired) {
            if (versions.existsByStagedTarballKey(preview.getTarballKey())) {
                // 引用即保留：这一行的 TTL 已经过期，但它承载的制品仍是某个版本的全部。
                continue;
            }
            // 补偿记录需要 namespace slug，而删行之后就没法再查了，所以在删之前取。
            String namespaceSlug = namespaceSlugs.computeIfAbsent(preview.getNamespaceId(),
                    id -> namespaces.findById(id).map(Namespace::getSlug)
                            .orElseGet(() -> String.valueOf(id)));
            purged.add(new PurgedObject(preview.getTarballKey(), namespaceSlug,
                    preview.getPackageName()));
            previews.delete(preview);
        }
        if (purged.isEmpty()) {
            return 0;
        }
        // 先删库：flush 让 DB 侧先落地，对象删除在提交后执行。
        previews.flush();
        deleteObjectsAfterCommit(purged);
        return purged.size();
    }

    /**
     * 撤销一次尚未被引用的预检（{@code DELETE /plugins/preview?fileId=}）。
     *
     * <p>让用户能把「传错了、包里含密钥」的那个包立刻收回，而不是等 TTL。
     * 两条拒绝：
     * <ul>
     *   <li><b>不是本人的行</b>：别人的 fileId 不能被撤销，否则知道 key 就能删别人的预检；</li>
     *   <li><b>已被版本引用</b>：那时对象已经是某个版本的全部，撤销语义不存在。</li>
     * </ul>
     *
     * @return {@code true} 已删除；{@code false} 行不存在（幂等，视为已撤销）
     */
    @Transactional
    public boolean revoke(String tarballKey, String actorId) {
        PluginPreview preview = previews.findByTarballKeyForUpdate(tarballKey).orElse(null);
        if (preview == null) {
            return false;
        }
        if (!preview.getActorId().equals(actorId)) {
            throw new DomainBadRequestException("plugin.error.previewOwnershipMismatch",
                    "PLUGIN_PREVIEW_OWNERSHIP_MISMATCH", Map.of("field", "fileId"));
        }
        if (versions.existsByStagedTarballKey(preview.getTarballKey())) {
            throw new DomainConflictException("plugin.error.previewReferenced",
                    "PLUGIN_PREVIEW_REFERENCED", Map.of("field", "fileId"));
        }
        String namespaceSlug = namespaces.findById(preview.getNamespaceId())
                .map(Namespace::getSlug).orElseGet(() -> String.valueOf(preview.getNamespaceId()));
        previews.delete(preview);
        previews.flush();
        deleteObjectsAfterCommit(List.of(new PurgedObject(preview.getTarballKey(), namespaceSlug,
                preview.getPackageName())));
        return true;
    }

    /** 对象删除排在事务提交之后；没有事务上下文时（单测/直调）就地执行。 */
    private void deleteObjectsAfterCommit(List<PurgedObject> purged) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deleteObjects(purged);
                }
            });
            return;
        }
        deleteObjects(purged);
    }

    /** 逐个删除；失败落补偿，绝不只写日志。 */
    private void deleteObjects(List<PurgedObject> purged) {
        for (PurgedObject item : purged) {
            try {
                objectStorage.deleteObject(item.tarballKey());
            } catch (RuntimeException e) {
                log.warn("Failed to delete expired plugin preview object; recorded for compensation");
                compensationService.recordFailure(null, item.namespaceSlug(), item.packageName(),
                        List.of(item.tarballKey()), e.getMessage());
            }
        }
    }

    /** 一条待删对象及其补偿上下文。 */
    private record PurgedObject(String tarballKey, String namespaceSlug, String packageName) {
    }
}
