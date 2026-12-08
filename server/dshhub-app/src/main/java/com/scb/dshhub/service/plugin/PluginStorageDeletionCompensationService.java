package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensation;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationRepository;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationStatus;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件硬删除后对象存储清理的补偿通道，与 {@code SkillStorageDeletionCompensationService} 同构。
 *
 * <p>放在 app 层而非 domain：本服务需要 {@link ObjectStorageService}，而领域到存储的依赖
 * 是既有偏差（见 AGENTS.md），不再扩大；插件硬删除同样在 app 层，二者位置一致。</p>
 */
@Service
public class PluginStorageDeletionCompensationService {

    private static final TypeReference<List<String>> STORAGE_KEYS_TYPE = new TypeReference<>() {};

    private final PluginStorageDeletionCompensationRepository repository;
    private final ObjectStorageService objectStorageService;
    private final ObjectMapper objectMapper;

    public PluginStorageDeletionCompensationService(PluginStorageDeletionCompensationRepository repository,
                                                     ObjectStorageService objectStorageService,
                                                     ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectStorageService = objectStorageService;
        this.objectMapper = objectMapper;
    }

    /**
     * 记录一次清理失败，待定时任务重试。
     *
     * <p>固定使用 {@link Propagation#REQUIRES_NEW}：调用点是事务提交后的
     * {@code afterCommit} 回调，此时业务事务已提交但资源仍绑定在线程上。
     * 若用默认传播，插入会并入那个已提交的事务而不会被再次提交，补偿记录静默丢失。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Long pluginId,
                              String namespace,
                              String slug,
                              List<String> storageKeys,
                              String lastError) {
        repository.save(new PluginStorageDeletionCompensation(
                pluginId,
                namespace,
                slug,
                serialize(storageKeys),
                lastError
        ));
    }

    /** 重试一轮 PENDING 记录；单轮最多 100 条，返回本轮处理条数。 */
    @Transactional
    public int retryPendingCleanup() {
        List<PluginStorageDeletionCompensation> records =
                repository.findTop100ByStatusOrderByCreatedAtAsc(PluginStorageDeletionCompensationStatus.PENDING);
        for (PluginStorageDeletionCompensation record : records) {
            try {
                objectStorageService.deleteObjects(deserialize(record.getStorageKeysJson()));
                record.markCompleted();
            } catch (RuntimeException ex) {
                record.markAttempt(ex.getMessage());
            }
        }
        return records.size();
    }

    private String serialize(List<String> storageKeys) {
        try {
            return objectMapper.writeValueAsString(storageKeys);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize plugin storage deletion compensation keys", e);
        }
    }

    private List<String> deserialize(String storageKeysJson) {
        try {
            return objectMapper.readValue(storageKeysJson, STORAGE_KEYS_TYPE);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize plugin storage deletion compensation keys", e);
        }
    }
}
