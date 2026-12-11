package com.scb.dshhub.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.support.PostgresTestImage;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end schema proof for the version-owned plugin runtime: V10001 baseline, V10002
 * foundation and the V10003 cutover are applied to an empty database, and only then is the
 * resulting shape asserted.
 *
 * <p>三条不能退化的形态在这里被钉住：
 * <ul>
 *   <li>报告只归版本：没有 {@code plugin_submission_id} 列，{@code plugin_version_id} 非空；</li>
 *   <li>过渡用的 {@code plugin_submission} 表与 {@code plugin_scan_waiver.first_submission_id} 已消失；</li>
 *   <li>代发队列以版本 ID 唯一，且同一版本不能被两个连接同时认领。</li>
 * </ul>
 *
 * <p>与仓库里其它 Testcontainers 用例同一约定：本机没有 Docker 时用
 * {@code disabledWithoutDocker} 明确跳过，不伪装成通过，也不把环境缺项当成回归。
 */
@Testcontainers(disabledWithoutDocker = true)
class PluginVersionRuntimeMigrationTest {

    @Test
    void versionRuntimeSchemaMigratesOnPostgres() throws Exception {
        try (var postgres = new PostgreSQLContainer<>(PostgresTestImage.name())) {
            postgres.start();
            var source = new DriverManagerDataSource(postgres.getJdbcUrl(),
                    postgres.getUsername(), postgres.getPassword());
            Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
            var jdbc = new JdbcTemplate(source);

            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_version'
                      AND column_name IN ('source_payload', 'tarball_key', 'scan_attempt',
                                          'scan_lease_owner', 'scan_lease_until')
                    """, Integer.class)).isEqualTo(5);
            assertThat(jdbc.queryForObject("""
                    SELECT pg_get_constraintdef(oid) FROM pg_constraint
                    WHERE conname = 'ck_plugin_version_status'
                    """, String.class)).contains("PUBLISH_FAILED", "UPLOADED", "SCANNING");

            // V10003：报告只有一个归属，且那个归属不能为空。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_scan_report' AND column_name = 'plugin_submission_id'
                    """, Integer.class)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT is_nullable FROM information_schema.columns
                    WHERE table_name = 'plugin_scan_report' AND column_name = 'plugin_version_id'
                    """, String.class)).isEqualTo("NO");
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.tables
                    WHERE table_name = 'plugin_submission'
                    """, Integer.class)).isZero();

            // V10013/V10014：逐文件清单与 skill_file 同列同形；预检存储与暂存键一并消失。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_file'
                      AND column_name IN ('version_id', 'file_path', 'file_size', 'content_type',
                                          'sha256', 'storage_key', 'created_at')
                    """, Integer.class)).isEqualTo(7);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_version' AND column_name = 'staged_tarball_key'
                    """, Integer.class)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.tables WHERE table_name = 'plugin_preview'
                    """, Integer.class)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_scan_waiver' AND column_name = 'first_submission_id'
                    """, Integer.class)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT column_default FROM information_schema.columns
                    WHERE table_name = 'plugin_version' AND column_name = 'status'
                    """, String.class)).contains("DRAFT");
            // 元数据快照与 skill_version.parsed_metadata_json 同口径：可空、无默认值。
            assertThat(jdbc.queryForObject("""
                    SELECT is_nullable FROM information_schema.columns
                    WHERE table_name = 'plugin_version' AND column_name = 'parsed_metadata_json'
                    """, String.class)).isEqualTo("YES");
            assertThat(jdbc.queryForObject("""
                    SELECT column_default FROM information_schema.columns
                    WHERE table_name = 'plugin_version' AND column_name = 'parsed_metadata_json'
                    """, String.class)).isNull();
            assertThat(jdbc.queryForObject("""
                    SELECT pg_get_constraintdef(oid) FROM pg_constraint
                    WHERE conname = 'fk_plugin_scan_report_version'
                    """, String.class)).contains("ON DELETE CASCADE");
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.tables
                    WHERE table_name = 'plugin_publication_task'
                    """, Integer.class)).isEqualTo(1);

            jdbc.update("INSERT INTO user_account(id, display_name) VALUES ('publisher', 'Publisher')");
            Long namespaceId = jdbc.queryForObject("""
                    INSERT INTO namespace(slug, display_name, type, created_by)
                    VALUES ('plugin-test', 'Plugin Test', 'TEAM', 'publisher') RETURNING id
                    """, Long.class);
            Long pluginId = jdbc.queryForObject("""
                    INSERT INTO plugin(namespace_id, slug, package_name, owner_id, visibility, created_by)
                    VALUES (?, 'package', 'package', 'publisher', 'PUBLIC', 'publisher') RETURNING id
                    """, Long.class, namespaceId);
            Long versionId = jdbc.queryForObject("""
                    INSERT INTO plugin_version(plugin_id, version, source_type, npm_registry,
                                               status, submission_source, created_by)
                    VALUES (?, '1.0.0', 'npm', 'internal', 'PUBLISHING', 'zip', 'publisher') RETURNING id
                    """, Long.class, pluginId);
            jdbc.update("""
                    INSERT INTO plugin_scan_report(plugin_version_id, attempt_no, status, verdict,
                                                   tool_version, schema_version)
                    VALUES (?, 1, 'SUCCESS', 'clear', 'test-scanner', 1)
                    """, versionId);
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO plugin_scan_report(plugin_version_id, attempt_no, status, verdict,
                                                   tool_version, schema_version)
                    VALUES (?, 1, 'SUCCESS', 'clear', 'test-scanner', 1)
                    """, versionId)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            jdbc.update("""
                    INSERT INTO plugin_scan_report(plugin_version_id, attempt_no, status, verdict,
                                                   tool_version, schema_version)
                    VALUES (?, 2, 'SUCCESS', 'review', 'test-scanner', 1)
                    """, versionId);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM plugin_scan_report WHERE plugin_version_id = ?
                    """, Integer.class, versionId)).isEqualTo(2);
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO plugin_scan_report(plugin_version_id, attempt_no, status, verdict,
                                                   tool_version, schema_version)
                    VALUES (?, 1, 'SUCCESS', 'clear', 'test-scanner', 1)
                    """, versionId + 9999)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            jdbc.update("INSERT INTO plugin_publication_task(plugin_version_id) VALUES (?)", versionId);
            assertThatThrownBy(() -> jdbc.update(
                    "INSERT INTO plugin_publication_task(plugin_version_id) VALUES (?)", versionId))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

            // A second worker cannot claim the row locked by the first transaction.
            String claim = """
                    SELECT id FROM plugin_publication_task WHERE status = 'READY'
                    FOR UPDATE SKIP LOCKED
                    """;
            try (var first = source.getConnection(); var second = source.getConnection()) {
                first.setAutoCommit(false);
                second.setAutoCommit(false);
                try (var statement = first.createStatement(); var rows = statement.executeQuery(claim)) {
                    assertThat(rows.next()).isTrue();
                }
                try (var statement = second.createStatement(); var rows = statement.executeQuery(claim)) {
                    assertThat(rows.next()).isFalse();
                }
                first.commit();
                try (var statement = second.createStatement(); var rows = statement.executeQuery(claim)) {
                    assertThat(rows.next()).isTrue();
                }
                second.rollback();
            }
        }
    }
}
