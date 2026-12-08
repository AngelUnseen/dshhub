package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensation;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface PluginStorageDeletionCompensationJpaRepository
        extends JpaRepository<PluginStorageDeletionCompensation, Long> {

    List<PluginStorageDeletionCompensation> findTop100ByStatusOrderByCreatedAtAsc(
            PluginStorageDeletionCompensationStatus status);
}
