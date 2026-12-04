package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.review.ReviewTask;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** Cross-source pending-work projection; writes are serialized by the plugin lock. */
@Repository
public class PluginVisibilityQueryRepository {
    private final EntityManager entities;
    public PluginVisibilityQueryRepository(EntityManager entities) { this.entities = entities; }

    public Optional<ReviewTask> pending(Long pluginId) {
        return entities.createQuery("""
                select r from ReviewTask r where r.subjectType = 'PLUGIN_VERSION'
                and r.subjectId = :id and r.status = 'PENDING'
                and r.pluginRequestedVisibility is not null
                """, ReviewTask.class).setParameter("id", pluginId).getResultStream().findFirst();
    }

    public boolean hasPendingContent(Plugin plugin) {
        return entities.createQuery("""
                select count(s) from PluginSubmit s where s.packageName = :name
                and s.status in ('RECEIVED','MATERIALIZING','SCANNING','PENDING_REVIEW','PUBLISHING')
                """, Long.class).setParameter("name", plugin.getPackageName()).getSingleResult() > 0
                || entities.createQuery("""
                select count(v) from PluginVersion v where v.pluginId = :id
                and v.status in ('SCAN_PASSED','PENDING_REVIEW','APPROVED','PUBLISHING')
                """, Long.class).setParameter("id", plugin.getId()).getSingleResult() > 0;
    }

    public boolean hasPendingWork(Plugin plugin) {
        return pending(plugin.getId()).isPresent() || hasPendingContent(plugin);
    }
}
