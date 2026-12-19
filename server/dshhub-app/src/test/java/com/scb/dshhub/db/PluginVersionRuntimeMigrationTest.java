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
 * End-to-end schema proof for the plugin market: the whole migration chain (V1 → V10001) is applied
 * to an empty database, and only then is the resulting shape asserted.
 *
 * <p>插件市场把改稿史合并成了单个迁移，这里钉住"合并之后仍然是同一个最终形态"：
 * <ul>
 *   <li>版本是唯一的生命周期记录，整包与逐文件清单都挂在版本上，没有暂存键；</li>
 *   <li>过渡表（提交单、扫描镜像、预检暂存）不存在，扫描结论只在 {@code security_audit}；</li>
 *   <li>扫描运行时统一：{@code security_audit} / {@code scan_task_outbox} 都带 {@code subject_type}；</li>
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

            // 版本行自带制品坐标与逐文件汇总；暂存键与扫描镜像列都不存在。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_version'
                      AND column_name IN ('source_payload', 'tarball_key', 'file_count', 'total_size')
                    """, Integer.class)).isEqualTo(4);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_version'
                      AND column_name IN ('staged_tarball_key', 'scan_verdict', 'scan_report_id',
                                          'scan_waived', 'scan_attempt', 'scan_lease_owner',
                                          'scan_lease_until', 'scan_next_attempt_at')
                    """, Integer.class)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT pg_get_constraintdef(oid) FROM pg_constraint
                    WHERE conname = 'ck_plugin_version_status'
                    """, String.class)).contains("PUBLISH_FAILED", "UPLOADED", "SCANNING");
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

            // 逐文件清单与 skill_file 同列同形。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'plugin_file'
                      AND column_name IN ('version_id', 'file_path', 'file_size', 'content_type',
                                          'sha256', 'storage_key', 'created_at')
                    """, Integer.class)).isEqualTo(7);

            // 过渡态一个都不存在。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.tables
                    WHERE table_name IN ('plugin_submission', 'plugin_scan_report',
                                         'plugin_scan_waiver', 'plugin_preview')
                    """, Integer.class)).isZero();

            // 审核请求用插件自己的列；指向扫描报告的列随镜像表一起退役。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'review_task'
                      AND column_name IN ('plugin_previous_visibility', 'plugin_requested_visibility')
                    """, Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'review_task' AND column_name = 'plugin_visibility_scan_report_id'
                    """, Integer.class)).isZero();

            // 扫描运行时统一：结论表与投递表都按 subject_type 区分归属。
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'security_audit'
                      AND column_name IN ('version_id', 'subject_type', 'fingerprint')
                    """, Integer.class)).isEqualTo(3);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'security_audit' AND column_name = 'skill_version_id'
                    """, Integer.class)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT pg_get_constraintdef(oid) FROM pg_constraint
                    WHERE conname = 'ck_security_audit_subject_type'
                    """, String.class)).contains("PLUGIN_VERSION");
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'scan_task_outbox'
                      AND column_name IN ('package_path', 'subject_type')
                    """, Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_name = 'scan_task_outbox' AND column_name = 'skill_path'
                    """, Integer.class)).isZero();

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

            // 同一版本内路径唯一：清单不允许两行同路径。
            jdbc.update("""
                    INSERT INTO plugin_file(version_id, file_path, file_size, sha256, storage_key)
                    VALUES (?, 'package.json', 2, 'aa', 'plugins/1/package.json')
                    """, versionId);
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO plugin_file(version_id, file_path, file_size, sha256, storage_key)
                    VALUES (?, 'package.json', 2, 'bb', 'plugins/1/package.json.bak')
                    """, versionId)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

            // 代发队列：一个版本只能有一条任务。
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
