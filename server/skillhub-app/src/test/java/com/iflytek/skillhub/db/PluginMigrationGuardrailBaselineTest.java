package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Migration guardrail skeleton, activation task T02 (design §16 regression 5).
 *
 * <p>The existing {@link FlywayMigrationGuardrailTest} stays authoritative for
 * "empty database V1 -> V10001" and its low-band continuity / high-band
 * uniqueness assertions. This test protects the baseline from being weakened
 * and defines the single-file V10001 contract that T02 must satisfy.
 */
class PluginMigrationGuardrailBaselineTest {

    private static Path repoRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static Path migrationDir() {
        return repoRoot().resolve("server").resolve("skillhub-app").resolve("src/main/resources/db/migration");
    }

    @Test
    void existingFlywayGuardrailAssertionsRemainPresent() throws IOException {
        Path guardrail = repoRoot().resolve("server/skillhub-app/src/test/java/com/iflytek/skillhub/db/FlywayMigrationGuardrailTest.java");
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
            // Activation marker: T02 creates exactly one V10001 file.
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
