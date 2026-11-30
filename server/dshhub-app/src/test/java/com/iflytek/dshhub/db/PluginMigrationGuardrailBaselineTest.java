package com.iflytek.dshhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 迁移守卫骨架，激活任务 T02（design §16 回归保护 5）。
 *
 * <p>既有 {@link FlywayMigrationGuardrailTest} 仍然负责“空库 V1 → V10001 全量迁移成功”
 * 以及低段连续、高段不重复的断言。本测试防止该基线被削弱，并冻结 T02 必须满足的
 * 单文件 V10001 契约。
 */
class PluginMigrationGuardrailBaselineTest {

    private static Path repoRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static Path migrationDir() {
        return repoRoot().resolve("server").resolve("dshhub-app").resolve("src/main/resources/db/migration");
    }

    @Test
    void existingFlywayGuardrailAssertionsRemainPresent() throws IOException {
        Path guardrail = repoRoot().resolve("server/dshhub-app/src/test/java/com/iflytek/dshhub/db/FlywayMigrationGuardrailTest.java");
        String source = Files.readString(guardrail);
        assertThat(source).contains("versionedMigrations_mustRemainContiguous");
        assertThat(source).contains("versionedMigrations_mustUseUniqueVersions");
        assertThat(source).contains("FORK_VERSION_FLOOR = 10000");
        assertThat(Files.exists(migrationDir().resolve("V10000__remove_github_sync.sql"))).isTrue();
    }

    @Test
    void pluginMigrationMustBeOneFileAtV10001WithTheFrozenContents() throws IOException {
        List<String> pluginMigrations;
        try (var stream = Files.list(migrationDir())) {
            pluginMigrations = stream
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("V10001") && name.endsWith(".sql"))
                    .sorted()
                    .toList();
        }

        if (pluginMigrations.isEmpty()) {
                        // 激活标记：T02 只能新增一个 V10001 迁移文件。
            assertThat(pluginMigrations).as("T02 must add a single V10001 migration").isEmpty();
            return;
        }

        assertThat(pluginMigrations).containsExactly("V10001__plugin_market.sql");
        String sql = Files.readString(migrationDir().resolve(pluginMigrations.get(0)));
        for (String table : List.of("plugin", "plugin_label", "plugin_version", "plugin_scan_report",
                "plugin_submission", "plugin_scan_waiver", "plugin_stat_event", "plugin_stat_daily",
                "plugin_index_state", "plugin_report")) {
            assertThat(sql).contains("CREATE TABLE " + table + " (");
        }
        assertThat(sql).contains("INSERT INTO plugin_index_state (id, dirty) VALUES (1, TRUE)");
        assertThat(sql).contains("uq_review_task_plugin_version_pending");
        assertThat(sql).doesNotContain("category VARCHAR");
    }
}
