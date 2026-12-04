package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.support.PostgresTestImage;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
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
@Import({JpaMyPluginQueryRepository.class, JpaHiddenPluginQueryRepository.class, PluginNamespaceContexts.class})
class NativePluginFilterPostgresTest {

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

        // published + 更新的 REVIEW_PENDING 工作版本 -> PENDING（preview 分支）
        long preview = plugin("preview", "owner", team.getId(), PluginStatus.PENDING, false, base);
        version(preview, "1.0.0", PluginVersionStatus.LISTED, PluginSubmitSource.NPM, base, 100L);
        version(preview, "1.1.0", PluginVersionStatus.REVIEW_PENDING, PluginSubmitSource.ZIP, base.plusSeconds(10), null);

        // APPROVED + zip 来源的等待发布版本 -> PENDING（awaiting 分支，无 preview）
        long awaiting = plugin("awaiting", "owner", team.getId(), PluginStatus.PENDING, false, base.plusSeconds(20));
        version(awaiting, "2.0.0", PluginVersionStatus.APPROVED, PluginSubmitSource.ZIP, base.plusSeconds(20), null);

        // PUBLISHING 工作版本 -> PENDING（preview 分支）
        long publishing = plugin("publishing", "owner", other.getId(), PluginStatus.PENDING, false,
                base.plusSeconds(30));
        version(publishing, "3.0.0", PluginVersionStatus.PUBLISHING, PluginSubmitSource.FOLDER,
                base.plusSeconds(30), null);

        // 负样本：只有已上架版本、hidden=true、旧状态 HIDDEN/REMOVED、别的 owner
        long listed = plugin("listed", "owner", team.getId(), PluginStatus.LISTED, false, base.plusSeconds(40));
        version(listed, "4.0.0", PluginVersionStatus.LISTED, PluginSubmitSource.NPM, base.plusSeconds(40), 400L);
        long flagged = plugin("flagged", "owner", team.getId(), PluginStatus.PENDING, true, base.plusSeconds(50));
        version(flagged, "5.0.0", PluginVersionStatus.REVIEW_PENDING, PluginSubmitSource.ZIP,
                base.plusSeconds(50), null);
        long legacyHidden = plugin("legacy-hidden", "owner", team.getId(), PluginStatus.HIDDEN, false,
                base.plusSeconds(60));
        version(legacyHidden, "6.0.0", PluginVersionStatus.REVIEW_PENDING, PluginSubmitSource.ZIP,
                base.plusSeconds(60), null);
        long removed = plugin("removed", "owner", team.getId(), PluginStatus.REMOVED, false, base.plusSeconds(70));
        version(removed, "7.0.0", PluginVersionStatus.REVIEW_PENDING, PluginSubmitSource.ZIP,
                base.plusSeconds(70), null);
        long foreign = plugin("foreign", "someone-else", team.getId(), PluginStatus.PENDING, false,
                base.plusSeconds(80));
        version(foreign, "8.0.0", PluginVersionStatus.REVIEW_PENDING, PluginSubmitSource.ZIP,
                base.plusSeconds(80), null);

        Page<Plugin> first = pendingQueries.findPendingPlugins("owner", "", null, PageRequest.of(0, 1));
        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getContent()).extracting(Plugin::getSlug).containsExactly("publishing");
        assertThat(first.getContent().getFirst().getOwnerId()).isEqualTo("owner");
        assertThat(first.getContent().getFirst().getPackageName()).isNotBlank();

        Page<Plugin> second = pendingQueries.findPendingPlugins("owner", "", null, PageRequest.of(1, 2));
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
    void hiddenSqlUnionsFlagAndLegacyStatusAcrossOwners() {
        var team = namespace("hidden-team-native");
        var other = namespace("hidden-other-native");
        Instant base = Instant.parse("2026-02-01T00:00:00Z");

        long flagged = plugin("flag-hidden", "owner", team.getId(), PluginStatus.LISTED, true, base);
        long legacy = plugin("status-hidden", "owner", team.getId(), PluginStatus.HIDDEN, false,
                base.plusSeconds(10));
        long crossOwner = plugin("cross-owner-hidden", "another-owner", other.getId(), PluginStatus.PENDING, true,
                base.plusSeconds(20));
        plugin("visible", "owner", team.getId(), PluginStatus.LISTED, false, base.plusSeconds(30));

        Page<Plugin> page = hiddenQueries.search("", null, PageRequest.of(0, 2));
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getContent()).extracting(Plugin::getSlug)
                .containsExactly("cross-owner-hidden", "status-hidden");
        assertThat(page.getContent().getFirst().getOwnerId()).isEqualTo("another-owner");
        assertThat(page.getContent().getFirst().isHidden()).isTrue();
        assertThat(flagged).isPositive();
        assertThat(legacy).isPositive();

        Page<Plugin> tail = hiddenQueries.search("", null, PageRequest.of(1, 2));
        assertThat(tail.getContent()).extracting(Plugin::getSlug).containsExactly("flag-hidden");

        assertThat(hiddenQueries.search("cross-owner", null, PageRequest.of(0, 10))
                .getContent()).extracting(Plugin::getSlug).containsExactly("cross-owner-hidden");
        assertThat(hiddenQueries.search("", other.getId(), PageRequest.of(0, 10))
                .getTotalElements()).isEqualTo(1);
    }

    private Namespace namespace(String slug) {
        Namespace persisted = entityManager.persistFlushFind(new Namespace(slug, slug, "owner"));
        entityManager.clear();
        return persisted;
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
                         Instant createdAt, Long publishTimestamp) {
        PluginVersion version = new PluginVersion(pluginId, number, PluginSourceType.NPM, source, "owner");
        entityManager.persistAndFlush(version);
        jdbc.update("update plugin_version set status = ?, created_at = ?, updated_at = ?, publish_timestamp = ? "
                        + "where id = ?",
                status.name(), Timestamp.from(createdAt), Timestamp.from(createdAt),
                new SqlParameterValue(Types.BIGINT, publishTimestamp), version.getId());
        entityManager.clear();
    }
}
