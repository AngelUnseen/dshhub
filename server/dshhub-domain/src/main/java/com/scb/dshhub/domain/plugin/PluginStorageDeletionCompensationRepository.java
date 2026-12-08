package com.scb.dshhub.domain.plugin;

import java.util.List;

public interface PluginStorageDeletionCompensationRepository {
    PluginStorageDeletionCompensation save(PluginStorageDeletionCompensation compensation);
    List<PluginStorageDeletionCompensation> findTop100ByStatusOrderByCreatedAtAsc(
            PluginStorageDeletionCompensationStatus status);
}
