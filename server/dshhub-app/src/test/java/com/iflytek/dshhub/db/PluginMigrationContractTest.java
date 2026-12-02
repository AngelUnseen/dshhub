package com.iflytek.dshhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T02 单文件 Flyway 迁移的静态契约（design §6.2）。
 *
 * <p>空库 V1 → V10001 的运行时迁移由 {@link FlywayMigrationGuardrailTest} 守卫；
 * 本测试冻结后续任务依赖的 schema 形态，防止 T01 留下的骨架被削弱。
 */
class PluginMigrationContractTest {

    private static final List<String> EXPECTED_TABLES = List.of(
            "plugin", "plugin_label", "plugin_version", "plugin_scan_report", "plugin_submission",
            "plugin_scan_waiver", "plugin_stat_event", "plugin_stat_daily", "plugin_index_state",
            "plugin_report");

    @Test
    void migrationIsSingleFileWithTenTablesInFrozenOrder() throws IOException {
        assertThat(migrationFiles()).containsExactly("V10001__plugin_market.sql");
        String sql = migration();

        int previous = -1;
        for (String table : EXPECTED_TABLES) {
            int current = sql.indexOf("CREATE TABLE " + table + " (");
            assertThat(current)
                    .as("CREATE TABLE %s must exist", table)
                    .isGreaterThan(-1);
            assertThat(current)
                    .as("CREATE TABLE %s must follow the frozen order", table)
                    .isGreaterThan(previous);
            previous = current;
        }
    }

    @Test
    void circularForeignKeysAreAddedAfterBothTablesExist() throws IOException {
        String sql = migration();

        assertThat(sql).contains("ALTER TABLE plugin_version")
                .contains("ADD CONSTRAINT fk_plugin_version_scan_report")
                .contains("FOREIGN KEY (scan_report_id) REFERENCES plugin_scan_report(id)");
        assertThat(sql).contains("ALTER TABLE plugin_scan_report")
                .contains("ADD CONSTRAINT fk_plugin_scan_report_submission")
                .contains("FOREIGN KEY (plugin_submission_id) REFERENCES plugin_submission(id) ON DELETE CASCADE");

        assertThat(sql.indexOf("CREATE TABLE plugin_scan_report ("))
                .isLessThan(sql.indexOf("CREATE TABLE plugin_submission ("));
        assertThat(sql.indexOf("fk_plugin_version_scan_report"))
                .isGreaterThan(sql.indexOf("CREATE TABLE plugin_scan_report ("));
        assertThat(sql.indexOf("fk_plugin_scan_report_submission"))
                .isGreaterThan(sql.indexOf("CREATE TABLE plugin_submission ("));
    }

    @Test
    void pluginHasNoCategoryColumnOrConstraint() throws IOException {
        String sql = migration();
        assertThat(sql).doesNotContain("category VARCHAR");
        assertThat(sql).doesNotContain("category_id");
        assertThat(sql).doesNotContain("ck_plugin_category");
    }

    @Test
    void pluginLabelUsesTheManyToManyUniqueKey() throws IOException {
        assertThat(migration()).contains("CONSTRAINT uq_plugin_label UNIQUE (plugin_id, label_id)");
    }

    @Test
    void approvedVersionsRequireANextAttemptAt() throws IOException {
        String sql = migration();
        assertThat(sql).contains("CONSTRAINT ck_plugin_version_publish_retry_coherence CHECK (");
        assertThat(sql).contains("AND (status <> 'APPROVED' OR next_attempt_at IS NOT NULL)");
    }

    @Test
    void removedFieldsConstraintReferencesTheRealColumnName() throws IOException {
        String sql = migration();

        // 防止把 remove_reason 写成 removed_reason：后者在建表阶段就会让整份迁移失败。
        assertThat(sql).doesNotContain("removed_reason");
        assertThat(sql).contains("(removed_at IS NULL AND removed_by IS NULL AND remove_reason IS NULL)");
        assertThat(sql).contains("OR (removed_at IS NOT NULL AND removed_by IS NOT NULL AND remove_reason IS NOT NULL)");
    }

    @Test
    void visibilityHasNeitherIndexNorDefault() throws IOException {
        String sql = migration();

        List<String> columnLines = sql.lines()
                .filter(line -> line.trim().startsWith("visibility "))
                .toList();
        assertThat(columnLines).containsExactly("    visibility          VARCHAR(16)    NOT NULL,");
        assertThat(sql.lines())
                .noneMatch(line -> line.toUpperCase().contains("INDEX")
                        && line.contains("(visibility"));
    }

    @Test
    void indexStateSeedAndReviewTaskPartialIndexArePresent() throws IOException {
        String sql = migration();
        assertThat(sql).contains("INSERT INTO plugin_index_state (id, dirty) VALUES (1, TRUE);");
        assertThat(sql).contains("CREATE UNIQUE INDEX uq_review_task_plugin_version_pending")
                .contains("ON review_task (subject_type, subject_version_id)")
                .contains("WHERE subject_type = 'PLUGIN_VERSION' AND status = 'PENDING'");
        assertThat(sql.indexOf("uq_review_task_plugin_version_pending"))
                .isGreaterThan(sql.indexOf("CREATE TABLE plugin_report ("));
    }

    @Test
    void pluginReportTableHasNoDispositionFields() throws IOException {
        String sql = migration();
        int start = sql.indexOf("CREATE TABLE plugin_report (");
        assertThat(start).isNotNegative();
        int end = sql.indexOf(");", start);
        assertThat(end).isGreaterThan(start);
        assertThat(sql.substring(start, end))
                .contains("plugin_id", "reporter_id", "reason_code", "created_at")
                .doesNotContainPattern("(?im)^\\s*(status|handled_by|handled_at|resolution)\\s");
    }

    @Test
    void generatedSearchVectorUsesExplicitRegConfig() throws IOException {
        String sql = migration();
        assertThat(sql).contains("setweight(to_tsvector('simple', coalesce(package_name, '')), 'A')");
        assertThat(sql).contains("GENERATED ALWAYS AS (");
    }

    private static Path migrationDir() {
        return repoRoot().resolve("server").resolve("dshhub-app").resolve("src/main/resources/db/migration");
    }

    private static Path repoRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static List<String> migrationFiles() throws IOException {
        try (var stream = Files.list(migrationDir())) {
            return stream.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("V10001") && name.endsWith(".sql"))
                    .sorted()
                    .toList();
        }
    }

    private static String migration() throws IOException {
        return Files.readString(migrationDir().resolve("V10001__plugin_market.sql"));
    }
}
