package com.iflytek.dshhub.repository;

import com.iflytek.dshhub.dto.PluginReportSummaryResponse;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

@Repository
public class PluginReportQueryRepository {
    private final EntityManager entityManager;

    public PluginReportQueryRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public Page<PluginReportSummaryResponse> list(Long pluginId, Instant since, Pageable pageable) {
        String where = " where 1=1";
        if (pluginId != null) {
            where += " and r.pluginId = :pluginId";
        }
        if (since != null) {
            where += " and r.createdAt >= :since";
        }
        var rows = entityManager.createQuery("""
                select new com.iflytek.dshhub.dto.PluginReportSummaryResponse(
                    r.id, r.pluginId, p.packageName, r.pluginVersion, r.reporterId, r.reasonCode, r.createdAt)
                from PluginReport r join Plugin p on p.id = r.pluginId
                """ + where + " order by r.createdAt desc, r.id desc", PluginReportSummaryResponse.class);
        var count = entityManager.createQuery("select count(r) from PluginReport r" + where, Long.class);
        if (pluginId != null) {
            rows.setParameter("pluginId", pluginId);
            count.setParameter("pluginId", pluginId);
        }
        if (since != null) {
            rows.setParameter("since", since);
            count.setParameter("since", since);
        }
        long total = count.getSingleResult();
        List<PluginReportSummaryResponse> results = pageable.getOffset() >= total
                ? List.of() : rows.setFirstResult(Math.toIntExact(pageable.getOffset()))
                        .setMaxResults(pageable.getPageSize()).getResultList();
        return new PageImpl<>(results, pageable, total);
    }
}
