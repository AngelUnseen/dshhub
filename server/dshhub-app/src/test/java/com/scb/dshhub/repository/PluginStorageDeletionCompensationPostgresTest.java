package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.infra.jpa.JpaPluginFileRepository;
import com.scb.dshhub.infra.jpa.JpaPluginRepository;
import com.scb.dshhub.infra.jpa.JpaPluginStorageDeletionCompensationRepositoryAdapter;
import com.scb.dshhub.infra.jpa.JpaPluginVersionRepository;
import com.scb.dshhub.infra.jpa.NamespaceJpaRepository;
import com.scb.dshhub.infra.jpa.ReviewTaskJpaRepository;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.plugin.PluginHardDeleteService;
import com.scb.dshhub.service.plugin.PluginStorageDeletionCompensationService;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.support.PostgresTestImage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 插件硬删除的对象存储补偿在真实 PostgreSQL 上的验证。
 *
 * <p>重点是两件单测无法证明的事：</p>
 * <ol>
 *   <li>{@code V10001__plugin_market.sql} 能在真实库上执行，且列与
 *       {@code PluginStorageDeletionCompensation} 映射一致（{@code ddl-auto=validate}）；</li>
 *   <li>清理失败发生在业务事务提交之后（{@code afterCommit}），此时补偿记录仍能独立提交，
 *       不会因为并入那个已提交的事务而丢失。</li>
 * </ol>
 *
 * <p>本机没有 Docker 时通过 {@code disabledWithoutDocker} 明确跳过，不伪装成通过。</p>
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@Import({JpaPluginStorageDeletionCompensationRepositoryAdapter.class,
        PluginStorageDeletionCompensationService.class,
        PluginStorageDeletionCompensationPostgresTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PluginStorageDeletionCompensationPostgresTest {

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

    @TestConfiguration
    static class Config {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @Autowired private JpaPluginRepository plugins;
    @Autowired private JpaPluginVersionRepository versions;
    @Autowired private JpaPluginFileRepository files;
    @Autowired private ReviewTaskJpaRepository reviewTasks;
    @Autowired private NamespaceJpaRepository namespaces;
    @Autowired private PluginStorageDeletionCompensationService compensation;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @MockBean private ObjectStorageService storage;
    @MockBean private AuditLogService audit;
    @MockBean private RequestIdAccessor requestId;
    @MockBean private DSHHubMetrics metrics;
    @MockBean private com.scb.dshhub.domain.security.SecurityScanService securityScanService;

    private PluginHardDeleteService deletion;

    @BeforeEach
    void setUp() {
        deletion = new PluginHardDeleteService(plugins, versions, files, securityScanService,
                reviewTasks, audit, requestId, storage, compensation, metrics);
    }

    @Test
    void storageFailureAfterCommitLeavesRetriablePendingRecord() {
        Plugin plugin = fixture("comp-pending", "plugin-packages/1/package.tgz");
        Long pluginId = plugin.getId();
        doThrow(new RuntimeException("s3 down")).when(storage).deleteObjects(anyList());

        deleteInTransaction(pluginId);

        assertThat(plugins.existsById(pluginId)).isFalse();
        Map<String, Object> row = compensationRow(pluginId);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat((Integer) row.get("attempt_count")).isZero();
        assertThat((String) row.get("namespace")).isEqualTo("comp-comp-pending");
        assertThat((String) row.get("slug")).isEqualTo("comp-pending");
        assertThat((String) row.get("storage_keys_json"))
                .contains("plugin-packages/1/package.tgz")
                // 服务端构建的源码快照也必须一起清：它是构建输入，留着就是一份没人引用的源码副本。
                .contains("plugin-sources/1/package.tgz")
                .contains("plugin/icon/comp-pending.png")
                // 暂存键已下线：一个版本只有一个整包对象。
                .doesNotContain("staged");

        // 第二轮重试成功后记录完成，避免同一批键被无限重试。
        doNothing().when(storage).deleteObjects(anyList());
        assertThat(compensation.retryPendingCleanup()).isGreaterThanOrEqualTo(1);
        assertThat((String) compensationRow(pluginId).get("status")).isEqualTo("COMPLETED");
        // 首次提交后清理一次，重试再清理一次：同一批键，共两次。
        verify(storage, times(2)).deleteObjects(List.of(
                "plugin-packages/1/package.tgz",
                "plugin-sources/1/package.tgz",
                "plugin/icon/comp-pending.png"));
    }

    @Test
    void retryKeepsRecordPendingAndCountsAttemptWhenDeleteStillFails() {
        Plugin plugin = fixture("comp-retry", "plugin-packages/2/package.tgz");
        Long pluginId = plugin.getId();
        doThrow(new RuntimeException("s3 down")).when(storage).deleteObjects(anyList());

        deleteInTransaction(pluginId);
        assertThat(compensation.retryPendingCleanup()).isGreaterThanOrEqualTo(1);

        Map<String, Object> row = compensationRow(pluginId);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat((Integer) row.get("attempt_count")).isEqualTo(1);
        assertThat((String) row.get("last_error")).contains("s3 down");
    }

    /** 在真实事务里执行删除，使清理回调落在 afterCommit。 */
    private void deleteInTransaction(Long pluginId) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            // 领域接口与 CrudRepository 的 findById 同名，显式指定领域口径。
            Plugin managed = ((PluginRepository) plugins).findById(pluginId).orElseThrow();
            deletion.hardDeletePlugin(managed, "comp-" + managed.getSlug(), "owner", null, null);
        });
    }

    private Map<String, Object> compensationRow(Long pluginId) {
        return jdbc.queryForMap("SELECT plugin_id, namespace, slug, status, attempt_count, last_error, "
                + "storage_keys_json FROM plugin_storage_delete_compensation WHERE plugin_id = ?", pluginId);
    }

    private Plugin fixture(String slug, String tarballKey) {
        // namespace.created_by 是指向 user_account 的外键，先落账号再落空间。
        jdbc.update("insert into user_account(id, display_name) values (?, ?) on conflict (id) do nothing",
                "owner", "owner");
        Plugin created = new TransactionTemplate(transactions).execute(status -> {
            Namespace namespace = namespaces.saveAndFlush(new Namespace("comp-" + slug, slug, "owner"));
            Plugin plugin = plugins.saveAndFlush(new Plugin(namespace.getId(), slug, "dsh-" + slug,
                    "owner", PluginVisibility.PUBLIC));
            PluginVersion version = new PluginVersion(plugin.getId(), "1.0.0", PluginSourceType.NPM,
                    PluginSubmitSource.NPM, "owner");
            // ck_plugin_version_source_coherence：npm 来源必须带 registry 才算自洽。
            version.setNpmRegistry("https://registry.npmjs.org");
            version.setTarballKey(tarballKey);
            versions.saveAndFlush(version);
            plugin.pointToLatestVersion(version.getId());
            plugin.setActiveAvatarId("plugin/icon/" + slug + ".png");
            return plugins.saveAndFlush(plugin);
        });
        assertThat(created).isNotNull();
        return created;
    }
}
