package com.scb.dshhub.db;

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
    void publicationRetryScheduleOnlyBelongsToPublishingVersions() throws IOException {
        String sql = Files.readString(migrationDir().resolve("V10002__plugin_version_runtime_foundation.sql"));
        assertThat(sql).contains("ALTER TABLE plugin_version DROP CONSTRAINT ck_plugin_version_publish_retry_coherence")
                .contains("next_attempt_at IS NULL OR status = 'PUBLISHING'");
    }

    @Test
    void pluginTableKeepsSingleLanguageMetadataAndNoArchiveColumns() throws IOException {
        String sql = migration();

        // 单语元数据：中英双列与作者冗余列已删除；仓库地址只记在版本上。
        assertThat(sql).doesNotContain("title_zh", "title_en", "summary_zh", "summary_en",
                "author_display", "repository_url");
        assertThat(sql).contains("display_name        VARCHAR(200)")
                .contains("summary             TEXT");

        // 归档不再有独立列：时间与操作人分别由 updated_at / updated_by 承载，理由只进审计。
        assertThat(sql).doesNotContain("archived_at", "archived_by", "archive_reason",
                "removed_at", "removed_by", "remove_reason",
                "name_released_at", "name_released_by", "blocked_at", "blocked_by", "block_reason");
    }

    @Test
    void pluginColumnsFollowTheEntityFieldOrder() throws IOException {
        String sql = migration();
        String block = sql.substring(sql.indexOf("CREATE TABLE plugin ("),
                sql.indexOf("COMMENT ON TABLE plugin IS"));

        List<String> orderedColumns = List.of("id ", "namespace_id", "slug", "package_name", "display_name",
                "summary", "owner_id", "visibility", "status", "latest_version_id", "active_avatar_id", "hidden ",
                "hidden_at", "hidden_by", "prompt_copy_count", "created_by",
                "created_at", "updated_by", "updated_at", "search_vector");
        int previous = -1;
        for (String column : orderedColumns) {
            int current = block.indexOf(column);
            assertThat(current).as("column %s must exist in CREATE TABLE plugin", column).isGreaterThan(-1);
            assertThat(current).as("column %s must keep the entity field order", column)
                    .isGreaterThan(previous);
            previous = current;
        }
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
