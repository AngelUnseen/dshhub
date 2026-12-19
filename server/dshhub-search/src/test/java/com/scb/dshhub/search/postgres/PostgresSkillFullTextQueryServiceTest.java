package com.scb.dshhub.search.postgres;

import com.scb.dshhub.infra.jpa.SkillSearchDocumentEntity;
import com.scb.dshhub.infra.jpa.SkillSearchDocumentJpaRepository;
import com.scb.dshhub.search.HashingSearchEmbeddingService;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchTextTokenizer;
import com.scb.dshhub.search.SearchVisibilityScope;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PostgresSkillFullTextQueryServiceTest {

    @Test
    void searchSqlMustNotReferenceRetiredGithubSyncColumns() {
        EntityManager entityManager = mock(EntityManager.class);
        Query rows = mock(Query.class);
        Query total = mock(Query.class);
        when(entityManager.createNativeQuery(anyString())).thenReturn(rows, total);
        when(rows.getResultList()).thenReturn(List.of(7L));
        when(total.getSingleResult()).thenReturn(3L);

        var result = new PostgresSkillFullTextQueryService(entityManager).search(new SearchQuery(
                null, null, SearchVisibilityScope.anonymous(), "newest", 1, 1,
                List.of(), false));

        var sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sql.capture());
        for (String statement : sql.getAllValues()) {
            assertThat(statement).contains("s.visibility = 'PUBLIC'", "s.hidden = FALSE");
            // V10000 drops skill.github_sync_managed, so any surviving predicate would fail at runtime.
            assertThat(statement).doesNotContain("github_sync_managed", "github_sync");
        }
        assertThat(sql.getAllValues().get(1)).doesNotContain("LIMIT", "OFFSET", "ORDER BY");
        assertThat(result.total()).isEqualTo(3L);
        assertThat(result.ids()).containsExactly(7L);
    }

    @Test
    void shortKeywordsShouldUsePrefixTsQuery() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of(1L));
        when(countQuery.getSingleResult()).thenReturn(1L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "ai",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        verify(nativeQuery).setParameter("tsQuery", "ai:*");
        verify(countQuery).setParameter("tsQuery", "ai:*");
        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("to_tsvector('simple', coalesce(title, '')) @@ to_tsquery('simple', :tsQuery)");
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("LOWER(title) LIKE :titleLike");
    }

    @Test
    void longerKeywordsShouldUsePrefixTsQuery() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of(1L));
        when(countQuery.getSingleResult()).thenReturn(1L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "agent",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        verify(nativeQuery).setParameter("tsQuery", "agent:*");
        verify(countQuery).setParameter("tsQuery", "agent:*");
    }

    @Test
    void prefixSearchSqlShouldUseVectorRanking() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "sel",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("search_vector @@ to_tsquery('simple', :tsQuery)");
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("ts_rank_cd(d.search_vector, to_tsquery('simple', :tsQuery))");
    }

    @Test
    void shortPrefixRelevanceShouldRankUsingTitleVectorWithoutDuplicateOrderBy() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "x",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("ts_rank_cd(to_tsvector('simple', coalesce(title, '')), to_tsquery('simple', :tsQuery))");
        assertThat(sqlCaptor.getAllValues().getFirst()).doesNotContain("ORDER BY ORDER BY");
    }

    @Test
    void shortChineseKeywordsShouldStillUseSearchVectorInsteadOfTitlePrefixOptimization() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "中文",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("d.search_vector @@ to_tsquery('simple', :tsQuery)");
        assertThat(sqlCaptor.getAllValues().getFirst()).doesNotContain("ts_rank_cd(to_tsvector('simple', coalesce(title, '')), to_tsquery('simple', :tsQuery))");
    }

    @Test
    void multipleTermsShouldBuildPrefixQueryForEachLexeme() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "self improving",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        verify(nativeQuery).setParameter("tsQuery", "self:* & improving:*");
        verify(countQuery).setParameter("tsQuery", "self:* & improving:*");
    }

    @Test
    void chineseKeywordsShouldUseSegmentedTermsWithoutAsciiPrefixSuffix() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "中文技能搜索",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        verify(nativeQuery).setParameter("tsQuery", "中文 & 技能 & 搜索");
        verify(countQuery).setParameter("tsQuery", "中文 & 技能 & 搜索");
    }

    @Test
    void numericKeywordsShouldFallbackToTitleLikeSearchWithoutTsQuery() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "122222222222222222222222",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20
        ));

        verify(nativeQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("tsQuery"), anyString());
        verify(countQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("tsQuery"), anyString());

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).doesNotContain("to_tsquery('simple', :tsQuery)");
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("LOWER(title) LIKE :titleLike");
    }

    @Test
    void labelFiltersShouldBeAppliedToSearchAndCountQueries() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "review",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20,
                List.of("code-generation", "official")
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("JOIN label_definition ld ON ld.id = sl.label_id");
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("WHERE LOWER(ld.slug) IN :labelSlugs");
        verify(nativeQuery).setParameter("labelSlugs", List.of("code-generation", "official"));
        verify(countQuery).setParameter("labelSlugs", List.of("code-generation", "official"));
    }

    @Test
    void downloadsSortShouldNotBindRelevanceOnlyParameters() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "51222222333",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "downloads",
                0,
                12
        ));

        verify(nativeQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("titleExact"), anyString());
        verify(nativeQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("titlePrefix"), anyString());
        verify(nativeQuery).setParameter("titleLike", "%51222222333%");

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .contains("JOIN skill s ON s.id = d.skill_id")
                .contains("JOIN namespace n ON n.id = d.namespace_id")
                .contains("AND s.hidden = FALSE")
                .contains("AND (n.status <> 'ARCHIVED' ")
                .contains("ORDER BY s.download_count DESC, s.updated_at DESC, d.skill_id DESC");
    }

    @Test
    void emptyKeywordRelevanceShouldUseStableNewestOrdering() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                12
        ));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .contains("ORDER BY s.updated_at DESC, d.skill_id DESC");
    }

    @Test
    void anonymousSearchSqlShouldOnlyReadPublicActiveVisibleNonArchivedSkills() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "newest",
                0,
                12
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .contains("AND (s.visibility = 'PUBLIC' )")
                .contains("AND d.status = 'ACTIVE'")
                .contains("AND s.status = 'ACTIVE'")
                .contains("AND s.hidden = FALSE")
                .contains("AND (n.status <> 'ARCHIVED' )")
                .doesNotContain("memberNamespaceIds");
        verify(nativeQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("memberNamespaceIds"), org.mockito.ArgumentMatchers.any());
        verify(countQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("memberNamespaceIds"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unpublishedSkillsShouldStayOutOfTheMarketForAnonymousCallers() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "newest",
                0,
                12
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        // 没有已上架版本的技能不进市场；匿名调用方没有 owner_id 分支。
        assertThat(sqlCaptor.getAllValues().getFirst())
                .contains("AND (s.latest_version_id IS NOT NULL )")
                .doesNotContain("s.owner_id");
        verify(nativeQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("ownerId"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void signedInCallersKeepTheirOwnUnpublishedSkillsInTheMarket() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope("author-1", Set.of(), Set.of()),
                "newest",
                0,
                12
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .contains("AND (s.latest_version_id IS NOT NULL OR s.owner_id = :ownerId )");
        // 分页查询与计数查询必须绑同一个作者参数，否则 total 与实际条目会打架。
        verify(nativeQuery).setParameter("ownerId", "author-1");
        verify(countQuery).setParameter("ownerId", "author-1");
    }

    @Test
    void platformReviewersGetTheUnpublishedPredicateDropped() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope("reviewer-1", Set.of(), Set.of()),
                "newest",
                0,
                12,
                List.of(),
                false,
                true
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .doesNotContain("latest_version_id IS NOT NULL")
                .doesNotContain(":ownerId");
        verify(nativeQuery, never()).setParameter(org.mockito.ArgumentMatchers.eq("ownerId"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void installableLatestFilterShouldApplyToSearchAndCountQueries() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of(2L));
        when(countQuery.getSingleResult()).thenReturn(1L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        var result = service.search(new SearchQuery(
                "demo",
                null,
                SearchVisibilityScope.anonymous(),
                "newest",
                0,
                1,
                List.of(),
                true
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .contains("JOIN skill_version latest ON latest.id = s.latest_version_id")
                .contains("AND latest.status = 'PUBLISHED'")
                .contains("AND latest.download_ready = TRUE")
                .contains("AND latest.yanked_at IS NULL")
                .contains("LIMIT :limit OFFSET :offset");
        assertThat(sqlCaptor.getAllValues().get(1))
                .contains("JOIN skill_version latest ON latest.id = s.latest_version_id")
                .contains("AND latest.status = 'PUBLISHED'")
                .contains("AND latest.download_ready = TRUE")
                .contains("AND latest.yanked_at IS NULL")
                .doesNotContain("LIMIT :limit")
                .doesNotContain("ORDER BY");
        assertThat(result.ids()).containsExactly(2L);
        assertThat(result.total()).isEqualTo(1L);
    }

    @Test
    void authenticatedQueriesShouldAllowArchivedNamespacesForMembers() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope("user-1", Set.of(7L), Set.of()),
                "newest",
                0,
                12
        ));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("OR d.namespace_id IN :memberNamespaceIds");
    }

    @Test
    void authenticatedQueriesShouldNotBindUnusedAdminNamespaceIdsParameter() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "issue331",
                null,
                new SearchVisibilityScope("user-1", Set.of(7L), Set.of(9L)),
                "relevance",
                0,
                20
        ));

        verify(nativeQuery, never()).setParameter("adminNamespaceIds", Set.of(9L));
        verify(countQuery, never()).setParameter("adminNamespaceIds", Set.of(9L));
    }

    @Test
    void platformWideAccessShouldNotBypassVisibilityInPortalSearch() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope("admin-1", Set.of(), Set.of(), true),
                "newest",
                0,
                12
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        // Portal search should not include platformWideAccess bypass logic
        assertThat(sqlCaptor.getAllValues().getFirst())
                .doesNotContain("platformWideAccess")
                .doesNotContain("PRIVATE");
        verify(nativeQuery, never()).setParameter("platformWideAccess", true);
        verify(countQuery, never()).setParameter("platformWideAccess", true);
    }

    @Test
    void maliciousKeywordShouldBeBoundAsParameterInsteadOfInlinedIntoSql() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);
        String payload = "x%' OR 1=1 --";

        service.search(new SearchQuery(
                payload,
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                12
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).doesNotContain(payload);
        verify(nativeQuery).setParameter("titleLike", "%" + payload.toLowerCase() + "%");
        verify(countQuery).setParameter("titleLike", "%" + payload.toLowerCase() + "%");
    }

    @Test
    void maliciousSortShouldFallBackWithoutBeingInlinedIntoSql() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);
        String payload = "newest desc; drop table skill; --";

        service.search(new SearchQuery(
                null,
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                payload,
                0,
                12
        ));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst())
                .doesNotContain(payload)
                .contains("ORDER BY s.updated_at DESC, d.skill_id DESC");
    }

    @Test
    void semanticRerankShouldPromoteSemanticallyRelevantCandidate() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        SkillSearchDocumentJpaRepository repository = mock(SkillSearchDocumentJpaRepository.class);
        HashingSearchEmbeddingService embeddingService = new HashingSearchEmbeddingService();
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of(2L, 1L));
        when(countQuery.getSingleResult()).thenReturn(2L);
        when(repository.findBySkillIdIn(List.of(2L, 1L))).thenReturn(List.of(
                new SkillSearchDocumentEntity(1L, 1L, "global", "user-1", "Self Improvement Coach",
                        "Build better habits", "habits,self improvement", "habit tracker and self improvement guide",
                        embeddingService.embed("habit tracker and self improvement guide"), "PUBLIC", "ACTIVE"),
                new SkillSearchDocumentEntity(2L, 1L, "global", "user-2", "Web Search Exa",
                        "Research assistant", "keywords,search", "web search keywords company research",
                        embeddingService.embed("web search keywords company research"), "PUBLIC", "ACTIVE")
        ));

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(
                entityManager,
                repository,
                embeddingService,
                new SearchTextTokenizer(),
                true,
                0.6D,
                8,
                120
        );

        var result = service.search(new SearchQuery(
                "self improvement",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                2
        ));

        verify(nativeQuery).setParameter("limit", 16);
        verify(nativeQuery).setParameter("offset", 0L);
        assertThat(result.ids()).containsExactly(1L, 2L);
    }

    @Test
    void deepSemanticPagesShouldFallBackToDatabasePagination() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        SkillSearchDocumentJpaRepository repository = mock(SkillSearchDocumentJpaRepository.class);
        HashingSearchEmbeddingService embeddingService = new HashingSearchEmbeddingService();
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of(201L, 202L));
        when(countQuery.getSingleResult()).thenReturn(1000L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(
                entityManager,
                repository,
                embeddingService,
                new SearchTextTokenizer(),
                true,
                0.6D,
                8,
                120
        );

        var result = service.search(new SearchQuery(
                "self improvement",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                20,
                10
        ));

        verify(nativeQuery).setParameter("limit", 10);
        verify(nativeQuery).setParameter("offset", 200L);
        verify(repository, never()).findBySkillIdIn(org.mockito.ArgumentMatchers.anyList());
        assertThat(result.ids()).containsExactly(201L, 202L);
        assertThat(result.total()).isEqualTo(1000L);
    }

    @Test
    void largePageOffsetShouldNotOverflowToNegativeDatabaseOffset() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        int page = 107_374_183;
        int size = 20;
        new PostgresSkillFullTextQueryService(entityManager).search(new SearchQuery(
                null, null, SearchVisibilityScope.anonymous(), "newest", page, size));

        ArgumentCaptor<Object> offset = ArgumentCaptor.forClass(Object.class);
        verify(nativeQuery).setParameter(org.mockito.ArgumentMatchers.eq("offset"), offset.capture());
        assertThat(((Number) offset.getValue()).longValue()).isEqualTo((long) page * size);
    }

    @Test
    void labelFiltersShouldAppendStructuredSqlConstraint() {
        EntityManager entityManager = mock(EntityManager.class);
        Query nativeQuery = mock(Query.class);
        Query countQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString()))
                .thenReturn(nativeQuery)
                .thenReturn(countQuery);
        when(nativeQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(nativeQuery);
        when(countQuery.setParameter(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(countQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of());
        when(countQuery.getSingleResult()).thenReturn(0L);

        PostgresSkillFullTextQueryService service = new PostgresSkillFullTextQueryService(entityManager);

        service.search(new SearchQuery(
                "agent",
                null,
                new SearchVisibilityScope(null, Set.of(), Set.of()),
                "relevance",
                0,
                20,
                List.of("official", "code-generation")
        ));

        verify(nativeQuery).setParameter("labelSlugs", List.of("official", "code-generation"));
        verify(countQuery).setParameter("labelSlugs", List.of("official", "code-generation"));
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, org.mockito.Mockito.times(2)).createNativeQuery(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("JOIN label_definition ld ON ld.id = sl.label_id");
        assertThat(sqlCaptor.getAllValues().getFirst()).contains("WHERE LOWER(ld.slug) IN :labelSlugs");
    }
}
