package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Locale;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 隐藏插件治理视图的原生分页查询。
 *
 * <p>{@code hidden = TRUE} 与存量 {@code status = 'HIDDEN'} 都算隐藏（决策 7）；
 * rows 与 count 共用同一段谓词，offset/limit 由 Spring Data 的 Pageable 提供。
 */
@Repository
public class JpaHiddenPluginQueryRepository implements HiddenPluginQueryRepository {

    private static final String HIDDEN_FROM_WHERE = """
            FROM plugin p
            WHERE (p.hidden = TRUE OR p.status = 'HIDDEN')
              AND (CAST(:namespaceId AS BIGINT) IS NULL OR p.namespace_id = :namespaceId)
              AND (:keyword = '' OR POSITION(:keyword IN LOWER(COALESCE(p.package_name, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.slug, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.title_zh, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.title_en, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.summary_zh, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.summary_en, ''))) > 0)
            """;

    private final EntityManager entityManager;

    public JpaHiddenPluginQueryRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<Plugin> search(String keyword, Long namespaceId, Pageable pageable) {
        String normalized = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        Long resolvedNamespaceId = namespaceId != null && namespaceId == -1L ? -1L : namespaceId;
        var rows = entityManager.createNativeQuery("SELECT p.* " + HIDDEN_FROM_WHERE
                + " ORDER BY p.updated_at DESC NULLS LAST, p.id DESC", Plugin.class);
        var count = entityManager.createNativeQuery("SELECT COUNT(*) " + HIDDEN_FROM_WHERE);
        for (var statement : List.of(rows, count)) {
            statement.setParameter("keyword", normalized).setParameter("namespaceId", resolvedNamespaceId);
        }
        @SuppressWarnings("unchecked")
        List<Plugin> items = rows.setFirstResult((int) pageable.getOffset())
                .setMaxResults(pageable.getPageSize()).getResultList();
        return new PageImpl<>(items, pageable, ((Number) count.getSingleResult()).longValue());
    }
}
