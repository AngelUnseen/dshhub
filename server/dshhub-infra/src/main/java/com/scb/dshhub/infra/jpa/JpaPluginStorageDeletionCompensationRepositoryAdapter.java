package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensation;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationRepository;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationStatus;
import java.util.List;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Repository;

@Repository
@Primary
public class JpaPluginStorageDeletionCompensationRepositoryAdapter
        implements PluginStorageDeletionCompensationRepository {

    private final PluginStorageDeletionCompensationJpaRepository delegate;

    public JpaPluginStorageDeletionCompensationRepositoryAdapter(
            PluginStorageDeletionCompensationJpaRepository delegate) {
        this.delegate = delegate;
    }

    @Override
    public PluginStorageDeletionCompensation save(PluginStorageDeletionCompensation compensation) {
        return delegate.save(compensation);
    }

    @Override
    public List<PluginStorageDeletionCompensation> findTop100ByStatusOrderByCreatedAtAsc(
            PluginStorageDeletionCompensationStatus status) {
        return delegate.findTop100ByStatusOrderByCreatedAtAsc(status);
    }
}
