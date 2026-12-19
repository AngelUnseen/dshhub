package com.scb.dshhub.repository;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.infra.jpa.SkillSearchDocumentEntity;
import com.scb.dshhub.search.SearchQuery;
import com.scb.dshhub.search.SearchVisibilityScope;
import com.scb.dshhub.search.postgres.PostgresSkillFullTextQueryService;
import com.scb.dshhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves search authorization reads the current Skill aggregate rather than a stale index row.
 *
 * <p>Was named after the removed source filter; the surviving value is that current visibility
 * and hidden state, not the indexed snapshot, decide what a caller may see.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
class SkillSearchSourcePostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name())
            .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withMemory(256L * 1024 * 1024));

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private EntityManager em;
    private PostgresSkillFullTextQueryService query;
    private Namespace team;
    private Skill platform;
    private Skill namespaceOnly;
    private Skill hidden;

    @BeforeEach
    void setup() {
        query = new PostgresSkillFullTextQueryService(em);
        em.persist(new UserAccount("source-owner", "Owner", null, null));
        team = new Namespace("source-team", "Source team", "source-owner");
        em.persist(team);
        em.flush();
        platform = fixture("platform", SkillVisibility.PUBLIC, false);
        fixture("platform-two", SkillVisibility.PUBLIC, false);
        namespaceOnly = fixture("internal", SkillVisibility.NAMESPACE_ONLY, false);
        hidden = fixture("hidden", SkillVisibility.PUBLIC, true);
        fixture("private", SkillVisibility.PRIVATE, false);
        em.flush();
    }

    @Test
    void visibilityFilteringPrecedesPaginationCountAndKeywordRanking() {
        for (String sort : List.of("newest", "downloads", "relevance")) {
            var first = search(sort, 0, SearchVisibilityScope.anonymous());
            var second = search(sort, 1, SearchVisibilityScope.anonymous());
            var beyond = search(sort, 2, SearchVisibilityScope.anonymous());
            assertThat(first.total()).isEqualTo(2);
            assertThat(second.total()).isEqualTo(2);
            assertThat(first.ids()).hasSize(1);
            assertThat(second.ids()).hasSize(1).doesNotContainAnyElementsOf(first.ids());
            assertThat(beyond.ids()).isEmpty();
            assertThat(beyond.total()).isEqualTo(2);
        }
    }

    @Test
    void largeOffsetsRemainEmptyWithoutChangingAuthorizedTotals() {
        for (int page : List.of(107_374_183, Integer.MAX_VALUE)) {
            for (String sort : List.of("newest", "downloads", "relevance")) {
                var result = query.search(new SearchQuery("shared", team.getId(),
                        SearchVisibilityScope.anonymous(), sort, page, 20, List.of(), false));
                assertThat(result.ids()).isEmpty();
                assertThat(result.total()).isEqualTo(2);
                assertThat(result.page()).isEqualTo(page);
            }
        }
    }

    @Test
    void currentVisibilityAndPermissionsOverrideStaleSearchDocuments() {
        var member = new SearchVisibilityScope("member", Set.of(team.getId()), Set.of(), false);
        assertThat(search("newest", 0, member).total()).isEqualTo(3);
        assertThat(search("newest", 0, SearchVisibilityScope.anonymous()).total()).isEqualTo(2);
        namespaceOnly.setVisibility(SkillVisibility.PRIVATE);
        hidden.setHidden(false);
        em.flush();
        assertThat(search("newest", 0, member).total()).isEqualTo(3);
        assertThat(search("newest", 0, SearchVisibilityScope.anonymous()).total()).isEqualTo(3);
    }

    private com.scb.dshhub.search.SearchResult search(
            String sort, int page, SearchVisibilityScope scope) {
        return query.search(new SearchQuery("shared", team.getId(), scope, sort, page, 1, List.of(), false));
    }

    private Skill fixture(String slug, SkillVisibility visibility, boolean hiddenFlag) {
        Skill skill = new Skill(team.getId(), slug, "source-owner", visibility);
        skill.setDisplayName("Shared skill");
        skill.setSummary("Shared content from distinct sources");
        skill.setHidden(hiddenFlag);
        em.persist(skill);
        em.flush();
        // 市场口径要求「有已上架版本」才可见（SearchQuery.includeUnpublished=false 时按
        // latest_version_id 判定，未上架只对作者本人开放）。没有版本的技能一律查不出来。
        SkillVersion published = new SkillVersion(skill.getId(), "1.0.0", "source-owner");
        published.setStatus(SkillVersionStatus.PUBLISHED);
        published.setPublishedAt(Instant.parse("2026-07-28T00:00:00Z"));
        published.setDownloadReady(true);
        em.persist(published);
        em.flush();
        skill.setLatestVersionId(published.getId());
        em.flush();
        // Deliberately identical titles and stale PUBLIC index visibility: current Skill must authorize.
        em.persist(new SkillSearchDocumentEntity(skill.getId(), team.getId(), team.getSlug(), "source-owner",
                "Shared skill", "Shared content", "shared", "shared skill", null, "PUBLIC", "ACTIVE"));
        return skill;
    }
}
