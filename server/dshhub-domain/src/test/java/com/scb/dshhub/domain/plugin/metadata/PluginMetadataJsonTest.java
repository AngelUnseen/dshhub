package com.scb.dshhub.domain.plugin.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 快照写入：键序固定（存储契约），且不重复版本行已有的键。
 */
class PluginMetadataJsonTest {

    @Test
    void snapshotKeysFollowTheSkillSideOrder() {
        Map<String, Object> snapshot = PluginMetadataJson.toSnapshot(metadata());

        assertThat(snapshot.keySet()).containsExactly(
                "name", "description", "version", "body", "frontmatter",
                "displayNameOverride", "shortDescriptionOverride", "overviewOverride",
                "presentationInheritedFrom");
    }

    @Test
    void snapshotNoLongerCarriesVersionRowDuplicates() {
        Map<String, Object> snapshot = PluginMetadataJson.toSnapshot(metadata());

        assertThat(snapshot).doesNotContainKeys("enginesDsh", "submissionSource");
    }

    @Test
    void snapshotRoundTripsForVersionInheritance() {
        PluginMetadata restored = PluginMetadataJson.fromJson(PluginMetadataJson.toJson(metadata()));

        assertThat(restored).isEqualTo(metadata());
    }

    @Test
    void readingIgnoresKeysThatOnlyLegacyRowsHad() {
        PluginMetadata legacy = PluginMetadataJson.fromJson(
                "{\"name\":\"dsh-plugin-hello\",\"version\":\"0.9.0\","
                        + "\"enginesDsh\":\">=1.0.0\",\"submissionSource\":\"NPM\"}");

        assertThat(legacy.name()).isEqualTo("dsh-plugin-hello");
        assertThat(legacy.version()).isEqualTo("0.9.0");
        assertThat(legacy.displayName()).isEqualTo("dsh-plugin-hello");
        assertThat(legacy.shortDescriptionOverride()).isNull();
        assertThat(legacy.presentationInheritedFrom()).isNull();
    }

    @Test
    void readingAnAbsentSnapshotYieldsNull() {
        assertThat(PluginMetadataJson.fromJson(null)).isNull();
        assertThat(PluginMetadataJson.fromJson("  ")).isNull();
    }

    private PluginMetadata metadata() {
        Map<String, Object> packageJson = new LinkedHashMap<>();
        packageJson.put("name", "dsh-plugin-hello");
        packageJson.put("version", "1.0.0");
        packageJson.put("dsh", Map.of("bundle", "index.js"));
        return new PluginMetadata("dsh-plugin-hello", "一句话描述", "1.0.0", "# README",
                packageJson, "门户标题", "门户简介", "门户概览", "0.9.0");
    }
}
