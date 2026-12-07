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
 * <p>隐藏只有 {@code hidden} 布尔一档（与技能侧同构）；rows 与 count 共用同一段谓词，
 * offset/limit 由 Spring Data 的 Pageable 提供。
 */
@Repository
public class JpaHiddenPluginQueryRepository implements HiddenPluginQueryRepository {

    private static final String HIDDEN_FROM_WHERE = """
            FROM plugin p
            WHERE p.hidden = TRUE
              AND (CAST(:namespaceId AS BIGINT) IS NULL OR p.namespace_id = :namespaceId)
              AND (:keyword = '' OR POSITION(:keyword IN LOWER(COALESCE(p.package_name, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.slug, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.display_name, ''))) > 0
                   OR POSITION(:keyword IN LOWER(COALESCE(p.summary, ''))) > 0)
            """;

    private final EntityManager entityManager;

    public JpaHiddenPluginQueryRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<Plugin> search(String keyword, Long namespaceId, Pageable pageable) {
        String normalized = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        // -1 是「无可见空间」哨兵：交给 SQL 自然是空集。原写法把判断塞进三元，
        // 而三元的 else 分支会把 null 拆箱成 long，不筛空间时反 NPE，故显式判空。
        Long resolvedNamespaceId = namespaceId;
        if (resolvedNamespaceId != null && resolvedNamespaceId == -1L) {
            resolvedNamespaceId = -1L;
        }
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
