package com.scb.dshhub.repository;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Repository;

/** Queries scan drift for governance independently of list response projections. */
@Repository
public class NamespacePluginQueryRepository {
    private final EntityManager entities;
    public NamespacePluginQueryRepository(EntityManager entities) { this.entities = entities; }
    public Set<Long> loadDriftedPluginIds(List<Long> pluginIds) {
        if (pluginIds.isEmpty()) return Set.of();
        return Set.copyOf(entities.createQuery("""
                select distinct v.pluginId from PluginVersion v, PluginScanReport latest, PluginScanReport prior
                where v.pluginId in :pluginIds and latest.pluginVersionId = v.id
                  and prior.pluginVersionId = v.id
                  and latest.verdict = 'red' and prior.verdict = 'clear'
                  and latest.toolVersion <> prior.toolVersion
                  and latest.id = (select max(r.id) from PluginScanReport r
                                    where r.pluginVersionId = v.id and r.status = 'SUCCESS')
                  and prior.id = (select max(r.id) from PluginScanReport r
                                  where r.pluginVersionId = v.id and r.status = 'SUCCESS' and r.id < latest.id)
                """, Long.class).setParameter("pluginIds", pluginIds).getResultList());
    }

}
