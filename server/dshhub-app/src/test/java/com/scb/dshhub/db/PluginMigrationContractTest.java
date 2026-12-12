package com.scb.dshhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 插件市场 Flyway 迁移的静态契约（design §6.2 / backend/11）。
 *
 * <p>空库 V1 → V10001 的运行时迁移由 {@link PluginVersionRuntimeMigrationTest} 在真实 PostgreSQL 上守卫；
 * 本测试冻结最终 schema 形态，防止合并回单文件后又被追加成多个版本。
 *
 * <p>本变更只占一个迁移号：插件市场是一个需求，过渡态（提交单、扫描镜像、预检暂存）从未在任何长期
 * 环境里存在过，写成多个迁移等于把改稿史固化成多个版本——空库会先建出那些表再由后续迁移删掉。
 */
class PluginMigrationContractTest {

    private static final String MIGRATION = "V10001__plugin_market.sql";

    /** 建表顺序即本文件的分段顺序：被引用的表必须在前。 */
    private static final List<String> EXPECTED_TABLES = List.of(
            "plugin", "plugin_label", "plugin_version", "plugin_file", "plugin_avatar_upload",
            "plugin_publication_task", "plugin_version_stats", "plugin_index_state",
            "plugin_report", "plugin_storage_delete_compensation");

    /** 过渡态里出现过、最终形态里不该有的表。 */
    private static final List<String> RETIRED_TABLES = List.of(
            "plugin_submission", "plugin_scan_report", "plugin_scan_waiver", "plugin_preview",
            // 事件流 + 日汇总两层统计已按技能侧收敛成单表 plugin_version_stats。
            "plugin_stat_event", "plugin_stat_daily");

    @Test
    void migrationIsSingleFileWithTablesInFrozenOrder() throws IOException {
        assertThat(migrationFiles()).containsExactly(MIGRATION);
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
    void transitionalTablesAndColumnsAreNeverCreated() throws IOException {
        // 只断言可执行语句：文件头注释会解释"这些过渡态为什么不存在"，那不是建表语句。
        String ddl = withoutComments(migration());

        for (String table : RETIRED_TABLES) {
            assertThat(ddl).as("retired table %s must not be created", table)
                    .doesNotContain("CREATE TABLE " + table + " (");
        }

        // 预检变纯解析后不再有暂存键；扫描结论统一在 security_audit，版本行上不再有派生镜像列。
        assertThat(ddl).doesNotContain("staged_tarball_key", "scan_report_id", "scan_verdict",
                "scan_waived", "scan_lease_owner", "scan_next_attempt_at");
    }

    @Test
    void pluginVersionIsTheOnlyLifecycleRecordAndOwnsItsArtifact() throws IOException {
        String sql = migration();
        String block = sql.substring(sql.indexOf("CREATE TABLE plugin_version ("),
                sql.indexOf("COMMENT ON COLUMN plugin_version.git_url IS"));

        // 整包 + 逐文件汇总都挂在版本上：受理那一刻就写全，没有"先暂存再转正"的两段式。
        assertThat(block).contains("tarball_key", "file_count", "total_size", "sha512", "source_payload");
        // 状态机与技能侧对齐后，代发重试线索只属于 PUBLISHING。
        assertThat(sql).contains("CONSTRAINT ck_plugin_version_publish_retry_coherence CHECK (")
                .contains("next_attempt_at IS NULL OR status = 'PUBLISHING'");
    }

    @Test
    void pluginFileMirrorsSkillFileShape() throws IOException {
        String sql = migration();
        String block = sql.substring(sql.indexOf("CREATE TABLE plugin_file ("),
                sql.indexOf("COMMENT ON TABLE plugin_file IS"));

        for (String column : List.of("version_id", "file_path", "file_size", "content_type",
                "sha256", "storage_key", "created_at")) {
            assertThat(block).as("plugin_file must declare %s", column).contains(column);
        }
        assertThat(sql).contains("CONSTRAINT uq_plugin_file_path UNIQUE (version_id, file_path)");
    }

    @Test
    void statisticsAreOneVersionScopedCounterTableMirroringTheSkillSide() throws IOException {
        String sql = migration();
        String block = sql.substring(sql.indexOf("CREATE TABLE plugin_version_stats ("),
                sql.indexOf("COMMENT ON TABLE plugin_version_stats IS"));
        // 对齐空格不参与断言：只冻结列、顺序与约束语义。
        String normalized = block.replaceAll("\\s+", " ");

        assertThat(normalized).contains("plugin_version_id BIGINT PRIMARY KEY REFERENCES plugin_version(id) "
                        + "ON DELETE CASCADE")
                .contains("plugin_id BIGINT NOT NULL REFERENCES plugin(id) ON DELETE CASCADE")
                .contains("prompt_copy_count BIGINT NOT NULL DEFAULT 0")
                .contains("updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP");
        assertThat(sql).contains("CREATE INDEX idx_plugin_version_stats_plugin_id ON plugin_version_stats (plugin_id)");

        // 事件流与日汇总都不回来：没有去重键、没有事件类型、没有日期维度。
        String ddl = withoutComments(sql);
        assertThat(ddl).doesNotContain("dedup_key", "stat_date", "event_count",
                "CREATE TABLE plugin_stat_event (", "CREATE TABLE plugin_stat_daily (");
    }

    @Test
    void scanRuntimeIsSharedWithTheSkillSide() throws IOException {
        String sql = migration();

        // 结论表只有一个：security_audit 按 (version_id, subject_type) 区分归属。
        assertThat(sql).contains("ALTER TABLE security_audit RENAME COLUMN skill_version_id TO version_id")
                .contains("ADD COLUMN subject_type VARCHAR(20) NOT NULL DEFAULT 'SKILL_VERSION'")
                .contains("CHECK (subject_type IN ('SKILL_VERSION', 'PLUGIN_VERSION'))")
                .contains("ALTER TABLE scan_task_outbox RENAME COLUMN skill_path TO package_path");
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
        // 可见范围审核请求用插件自己的 payload 列，不借用 Skill 的 visibility 列。
        assertThat(sql).contains("plugin_previous_visibility VARCHAR(16)")
                .contains("plugin_requested_visibility VARCHAR(16)")
                .contains("CREATE UNIQUE INDEX uq_plugin_visibility_pending ON review_task (subject_id)");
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
        return Files.readString(migrationDir().resolve(MIGRATION));
    }

    /** 去掉 `--` 注释行，只留可执行 SQL：注释里会点名退役的表与列，不该被当成建表语句。 */
    private static String withoutComments(String sql) {
        return sql.lines()
                .filter(line -> !line.stripLeading().startsWith("--"))
                .reduce("", (left, right) -> left + "\n" + right);
    }
}
