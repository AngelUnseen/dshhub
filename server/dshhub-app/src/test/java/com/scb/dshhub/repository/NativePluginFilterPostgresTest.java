package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.support.PostgresTestImage;
import java.sql.Timestamp;
import java.time.Instant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 两条原生分页 SQL 的真实 PostgreSQL 验证（LATERAL、count/rows 同谓词、offset/limit、
 * {@code SELECT p.*} 对含 generated search_vector 列的实体映射、hidden 并集与跨 owner）。
 *
 * <p>本机没有 Docker 时通过 {@code disabledWithoutDocker} 明确跳过，不伪装成通过。
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@Import({JpaMyPluginQueryRepository.class, JpaHiddenPluginQueryRepository.class,
        PluginNamespaceContexts.class, PluginOwnerDisplayNames.class,
        NativePluginFilterPostgresTest.ProjectionConfig.class})
class NativePluginFilterPostgresTest {

    /**
     * 摘要投影是 {@code JpaMyPluginQueryRepository} 的构造依赖；{@code @DataJpaTest} 切片只装配
     * JPA 仓储，不会扫描 domain 层的 {@code @Service}，也不带 Jackson 自动配置，因此显式给一份。
     */
    @TestConfiguration
    static class ProjectionConfig {
        @Bean
        PluginLifecycleProjectionService pluginLifecycleProjectionService(PluginVersionRepository versions) {
            return new PluginLifecycleProjectionService(versions,
                    new com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository() {
                        @Override
                        public java.util.Optional<com.scb.dshhub.domain.plugin.PluginPublicationTask> findByVersionId(Long versionId) {
                            return java.util.Optional.empty();
                        }

                        @Override
                        public java.util.List<com.scb.dshhub.domain.plugin.PluginPublicationTask> findByVersionIdIn(java.util.List<Long> versionIds) {
                            return java.util.List.of();
                        }

                        @Override
                        public java.util.List<com.scb.dshhub.domain.plugin.PluginPublicationTask> findClaimable(java.time.Instant now, int limit) {
                            return java.util.List.of();
                        }

                        @Override
                        public com.scb.dshhub.domain.plugin.PluginPublicationTask save(com.scb.dshhub.domain.plugin.PluginPublicationTask task) {
                            return task;
                        }

                        @Override
                        public void flush() {
                        }
                    }, org.mockito.Mockito.mock(
                            com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository.class),
                    new ObjectMapper());
        }
    }

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @MockBean
    private PluginQueryService queryService;

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JpaMyPluginQueryRepository pendingQueries;

    @Autowired
    private JpaHiddenPluginQueryRepository hiddenQueries;

    @Test
    void pendingSqlUsesLateralPredicatesAndConsistentDatabasePagination() {
        var team = namespace("team-native");
        var other = namespace("other-native");
        Instant base = Instant.parse("2026-01-01T00:00:00Z");

        // published + 更新的 PENDING_REVIEW 工作版本 -> PENDING（preview 分支）
        long preview = plugin("preview", "owner", team.getId(), PluginStatus.ACTIVE, false, base);
        version(preview, "1.0.0", PluginVersionStatus.PUBLISHED, PluginSubmitSource.NPM, base, base);
        version(preview, "1.1.0", PluginVersionStatus.PENDING_REVIEW, PluginSubmitSource.ZIP, base.plusSeconds(10), null);

        // APPROVED + zip 来源的等待发布版本 -> PENDING（awaiting 分支，无 preview）
        long awaiting = plugin("awaiting", "owner", team.getId(), PluginStatus.ACTIVE, false, base.plusSeconds(20));
        version(awaiting, "2.0.0", PluginVersionStatus.PUBLISH_FAILED, PluginSubmitSource.ZIP, base.plusSeconds(20), null);

        // PUBLISHING 工作版本 -> PENDING（preview 分支）
        long publishing = plugin("publishing", "owner", other.getId(), PluginStatus.ACTIVE, false,
                base.plusSeconds(30));
        version(publishing, "3.0.0", PluginVersionStatus.PUBLISHING, PluginSubmitSource.FOLDER,
                base.plusSeconds(30), null);

        // 负样本：只有已上架版本、hidden=true、容器已归档、别的 owner
        long listed = plugin("listed", "owner", team.getId(), PluginStatus.ACTIVE, false, base.plusSeconds(40));
        version(listed, "4.0.0", PluginVersionStatus.PUBLISHED, PluginSubmitSource.NPM, base.plusSeconds(40), base.plusSeconds(40));
        long flagged = plugin("flagged", "owner", team.getId(), PluginStatus.ACTIVE, true, base.plusSeconds(50));
        version(flagged, "5.0.0", PluginVersionStatus.PENDING_REVIEW, PluginSubmitSource.ZIP,
                base.plusSeconds(50), null);
        // 归档是唯一终态：容器归档后即使有待审版本也不再进「待上架」。
        long archived = plugin("archived", "owner", team.getId(), PluginStatus.ARCHIVED, false,
                base.plusSeconds(70));
        version(archived, "7.0.0", PluginVersionStatus.PENDING_REVIEW, PluginSubmitSource.ZIP,
                base.plusSeconds(70), null);
        long foreign = plugin("foreign", "someone-else", team.getId(), PluginStatus.ACTIVE, false,
                base.plusSeconds(80));
        version(foreign, "8.0.0", PluginVersionStatus.PENDING_REVIEW, PluginSubmitSource.ZIP,
                base.plusSeconds(80), null);

        Page<Plugin> first = pendingQueries.findPendingPlugins("owner", "", null, PageRequest.of(0, 1));
        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getContent()).extracting(Plugin::getSlug).containsExactly("publishing");
        assertThat(first.getContent().getFirst().getOwnerId()).isEqualTo("owner");
        assertThat(first.getContent().getFirst().getPackageName()).isNotBlank();

        // 第二页：offset=1、limit=1，与第一页同口径只翻一页，验证分页确实落在数据库侧。
        Page<Plugin> second = pendingQueries.findPendingPlugins("owner", "", null, PageRequest.of(1, 1));
        assertThat(second.getTotalElements()).isEqualTo(3);
        assertThat(second.getContent()).extracting(Plugin::getSlug).containsExactly("awaiting");

        assertThat(pendingQueries.findPendingPlugins("owner", "awaiting", null, PageRequest.of(0, 10))
                .getTotalElements()).isEqualTo(1);
        assertThat(pendingQueries.findPendingPlugins("owner", "awaiting", null, PageRequest.of(0, 10))
                .getContent()).extracting(Plugin::getSlug).containsExactly("awaiting");
        assertThat(pendingQueries.findPendingPlugins("owner", "", other.getId(), PageRequest.of(0, 10))
                .getContent()).extracting(Plugin::getSlug).containsExactly("publishing");
    }

    @Test
    void hiddenSqlSpansOwnersAndKeepsDatabasePagination() {
        var team = namespace("hidden-team-native");
        var other = namespace("hidden-other-native");
        Instant base = Instant.parse("2026-02-01T00:00:00Z");

        long flagged = plugin("flag-hidden", "owner", team.getId(), PluginStatus.ACTIVE, true, base);
        long alsoHidden = plugin("status-hidden", "owner", team.getId(), PluginStatus.ACTIVE, true,
                base.plusSeconds(10));
        long crossOwner = plugin("cross-owner-hidden", "another-owner", other.getId(), PluginStatus.ACTIVE, true,
                base.plusSeconds(20));
        plugin("visible", "owner", team.getId(), PluginStatus.ACTIVE, false, base.plusSeconds(30));

        Page<Plugin> page = hiddenQueries.search("", null, PageRequest.of(0, 2));
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getContent()).extracting(Plugin::getSlug)
                .containsExactly("cross-owner-hidden", "status-hidden");
        assertThat(page.getContent().getFirst().getOwnerId()).isEqualTo("another-owner");
        assertThat(page.getContent().getFirst().isHidden()).isTrue();
        assertThat(flagged).isPositive();
        assertThat(alsoHidden).isPositive();

        Page<Plugin> tail = hiddenQueries.search("", null, PageRequest.of(1, 2));
        assertThat(tail.getContent()).extracting(Plugin::getSlug).containsExactly("flag-hidden");

        assertThat(hiddenQueries.search("cross-owner", null, PageRequest.of(0, 10))
                .getContent()).extracting(Plugin::getSlug).containsExactly("cross-owner-hidden");
        assertThat(hiddenQueries.search("", other.getId(), PageRequest.of(0, 10))
                .getTotalElements()).isEqualTo(1);
    }

    /**
     * 「我的插件」owner 快查询：隐藏是平台裁决，任何作者维度筛选都不再吐出被隐藏的插件；
     * 归档只是作者治理终态，仍留在结果里交给应用服务按 filter 判定。
     * 与技能侧 {@code findVisibleByOwnerId} 同一口径。
     */
    @Test
    void ownerFilterKeepsArchivedButDropsHidden() {
        var team = namespace("owner-filter-native");
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        plugin("archived-visible", "owner", team.getId(), PluginStatus.ARCHIVED, false, base);
        plugin("archived-hidden", "owner", team.getId(), PluginStatus.ARCHIVED, true, base.plusSeconds(1));
        plugin("active-hidden", "owner", team.getId(), PluginStatus.ACTIVE, true, base.plusSeconds(2));
        plugin("active-visible", "owner", team.getId(), PluginStatus.ACTIVE, false, base.plusSeconds(3));

        assertThat(pendingQueries.findOwnPlugins("owner", null, null))
                .extracting(Plugin::getSlug)
                .containsExactlyInAnyOrder("archived-visible", "active-visible");
    }

    private Namespace namespace(String slug) {
        account("owner");
        Namespace persisted = entityManager.persistFlushFind(new Namespace(slug, slug, "owner"));
        entityManager.clear();
        return persisted;
    }

    /** namespace.created_by 是指向 user_account 的外键，先落账号再落空间。 */
    private void account(String userId) {
        jdbc.update("insert into user_account(id, display_name) values (?, ?) on conflict (id) do nothing",
                userId, userId);
    }

    private long plugin(String slug, String owner, Long namespaceId, PluginStatus status, boolean hidden,
                        Instant updatedAt) {
        Plugin plugin = new Plugin(namespaceId, slug, "dsh-" + slug, owner, PluginVisibility.PUBLIC);
        entityManager.persistAndFlush(plugin);
        jdbc.update("update plugin set status = ?, hidden = ?, owner_id = ?, updated_at = ? where id = ?",
                status.name(), hidden, owner, Timestamp.from(updatedAt), plugin.getId());
        entityManager.clear();
        return plugin.getId();
    }

    private void version(long pluginId, String number, PluginVersionStatus status, PluginSubmitSource source,
                         Instant createdAt, Instant publishedAt) {
        PluginVersion version = new PluginVersion(pluginId, number, PluginSourceType.NPM, source, "owner");
        // ck_plugin_version_source_coherence：npm 来源必须带 registry 才算自洽。
        version.setNpmRegistry("https://registry.npmjs.org");
        entityManager.persistAndFlush(version);
        jdbc.update("update plugin_version set status = ?, created_at = ?, updated_at = ?, published_at = ? "
                        + "where id = ?",
                status.name(), Timestamp.from(createdAt), Timestamp.from(createdAt),
                publishedAt == null ? null : Timestamp.from(publishedAt), version.getId());
        entityManager.clear();
    }
}
