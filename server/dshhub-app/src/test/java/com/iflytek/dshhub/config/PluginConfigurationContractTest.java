package com.iflytek.dshhub.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 校验 T01 的 {@code dshhub.plugin.*} 配置骨架已补齐为 §11.1 冻结的完整变量集合，
 * 同时不提前引入属于后续任务的行为。
 */
class PluginConfigurationContractTest {

    private static final List<String> REQUIRED_ENV_VARS = List.of(
            "DSHHUB_NPM_REGISTRY_URL",
            "DSHHUB_NPM_REGISTRY_USERNAME",
            "DSHHUB_NPM_REGISTRY_PASSWORD",
            "DSHHUB_NPM_REGISTRY_ANONYMOUS_READ",
            "DSHHUB_PLUGIN_GIT_ALLOWED_HOSTS",
            "DSHHUB_PLUGIN_GIT_ALLOWED_PATH_PREFIXES",
            "DSHHUB_PLUGIN_GIT_TRANSPORT",
            "DSHHUB_PLUGIN_GIT_URL_TEMPLATES",
            "DSHHUB_PLUGIN_GIT_SSH_USER",
            "DSHHUB_PLUGIN_GIT_SSH_KEY_PATH",
            "DSHHUB_PLUGIN_GIT_SSH_KEY_PATH_NEXT",
            "DSHHUB_PLUGIN_GIT_KNOWN_HOSTS",
            "DSHHUB_PLUGIN_GIT_HOST_KEY_PINS",
            "DSHHUB_PLUGIN_MARKET_ENABLED",
            "DSHHUB_PLUGIN_PUBLISH_ENABLED",
            "DSHHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED",
            "DSHHUB_PLUGIN_SUBMISSION_WORKER_ENABLED",
            "DSHHUB_PLUGIN_SUBMISSION_INTERVAL_MS",
            "DSHHUB_PLUGIN_SUBMISSION_BATCH_SIZE",
            "DSHHUB_PLUGIN_SUBMISSION_LEASE",
            "DSHHUB_PLUGIN_SUBMISSION_MAX_ATTEMPTS",
            "DSHHUB_PLUGIN_PUBLISH_MAX_ATTEMPTS",
            "DSHHUB_PLUGIN_PUBLISH_ALERT_THRESHOLD",
            "DSHHUB_PLUGIN_PUBLISH_RETENTION_DAYS",
            "DSHHUB_PLUGIN_FILE_BROWSE_ENABLED",
            "DSHHUB_PLUGIN_FILE_MAX_ENTRIES",
            "DSHHUB_PLUGIN_FILE_MAX_UNCOMPRESSED_BYTES",
            "DSHHUB_PLUGIN_FILE_MAX_ENTRY_BYTES",
            "DSHHUB_PLUGIN_FILE_MAX_TEXT_BYTES",
            "DSHHUB_PLUGIN_FILE_MAX_RATIO",
            "DSHHUB_PLUGIN_FILE_INDEX_TIMEOUT",
            "DSHHUB_PLUGIN_FILE_READ_TIMEOUT",
            "DSHHUB_PLUGIN_FILE_INDEX_CACHE_TTL",
            "DSHHUB_PLUGIN_FILE_INDEX_CACHE_MAX",
            "DSHHUB_PLUGIN_INDEX_WORKER_ENABLED",
            "DSHHUB_PLUGIN_INDEX_INTERVAL_MS",
            "DSHHUB_PLUGIN_INDEX_LEASE",
            "DSHHUB_PLUGIN_INDEX_CACHE_TTL",
            "DSHHUB_PLUGIN_INDEX_MAX_BYTES",
            "DSHHUB_PLUGIN_SOURCE_PROBE_TIMEOUT",
            "DSHHUB_PLUGIN_SOURCE_PROBE_BUDGET",
            "DSHHUB_PLUGIN_SOURCE_PROBE_CONCURRENCY",
            "DSHHUB_PLUGIN_SCAN_TIMEOUT",
            "DSHHUB_PLUGIN_SCAN_QUEUE_TIMEOUT",
            "DSHHUB_PLUGIN_STATS_DEDUP_SECRET");

    @Test
    void applicationYamlContainsTheCompleteFrozenPluginBlock() throws IOException {
        String yaml = Files.readString(applicationYaml());

        assertThat(yaml).contains("dshhub:").contains("  plugin:");
        for (String envVar : REQUIRED_ENV_VARS) {
            assertThat(yaml).as("missing configuration %s", envVar).contains(envVar);
        }
        assertThat(yaml).doesNotContain("skillhub:");
        assertThat(yaml).doesNotContain("skillhub.plugin");
    }

    private static Path applicationYaml() {
        Path root = Path.of("").toAbsolutePath().getParent().getParent();
        return root.resolve("server/dshhub-app/src/main/resources/application.yml");
    }
}
