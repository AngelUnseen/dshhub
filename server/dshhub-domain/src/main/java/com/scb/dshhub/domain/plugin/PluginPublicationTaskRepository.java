package com.scb.dshhub.domain.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PluginPublicationTaskRepository {
    Optional<PluginPublicationTask> findByVersionId(Long versionId);
    List<PluginPublicationTask> findByVersionIdIn(List<Long> versionIds);
    List<PluginPublicationTask> findClaimable(Instant now, int limit);
    PluginPublicationTask save(PluginPublicationTask task);
    void flush();
}
