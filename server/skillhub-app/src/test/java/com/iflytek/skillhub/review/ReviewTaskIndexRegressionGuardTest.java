package com.iflytek.skillhub.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Regression guard 4, activation task T11 (design §16 item 4).
 *
 * <p>The new partial unique index may only apply to PLUGIN_VERSION pending
 * rows. Existing review list pagination indexes must remain declared exactly
 * as before, so SKILL_VERSION / SKILL_METADATA / SUITE_VERSION queries do not
 * change their index plan or uniqueness behaviour.
 */
class ReviewTaskIndexRegressionGuardTest {

    private static Path migrationDir() {
        return Path.of("").toAbsolutePath().getParent().getParent()
                .resolve("server/skillhub-app/src/main/resources/db/migration");
    }

    private static String allMigrations() throws IOException {
        StringBuilder builder = new StringBuilder();
        try (Stream<Path> stream = Files.list(migrationDir())) {
            for (Path path : stream.filter(p -> p.getFileName().toString().endsWith(".sql")).sorted().toList()) {
                builder.append(Files.readString(path)).append('\n');
            }
        }
        return builder.toString();
    }

    @Test
    void baselineReviewTaskPaginationIndexesAreUnchanged() throws IOException {
        String sql = allMigrations();
        assertThat(sql).contains("CREATE TABLE review_task (");
        for (String index : List.of(
                "idx_review_task_namespace_status",
                "idx_review_task_submitted_by_status",
                "idx_review_task_version_pending",
                "idx_review_task_submitter_submitted",
                "idx_review_task_skill_version_attempts",
                "idx_review_task_subject_attempts",
                "idx_review_task_suite_version_pending")) {
            assertThat(sql).as("baseline review_task index %s", index).contains(index);
        }
    }

    @Test
    void pluginVersionUniqueIndexIfPresentIsScopedAndDoesNotTouchExistingTypes() throws IOException {
        String sql = allMigrations();
        int occurrences = sql.split("uq_review_task_plugin_version_pending", -1).length - 1;
        assertThat(occurrences).isLessThanOrEqualTo(2);
        if (occurrences == 0) {
            // Activation marker: T02/V10001 introduces this index and T11 activates the guard.
            assertThat(sql).doesNotContain("WHERE subject_type = 'PLUGIN_VERSION'");
            return;
        }
        assertThat(sql).contains("CREATE UNIQUE INDEX uq_review_task_plugin_version_pending");
        assertThat(sql).contains("ON review_task (subject_type, subject_version_id)");
        assertThat(sql).contains("WHERE subject_type = 'PLUGIN_VERSION' AND status = 'PENDING'");
        assertThat(sql).doesNotContain("WHERE status = 'PENDING' AND subject_type = 'PLUGIN_VERSION'");
    }
}
