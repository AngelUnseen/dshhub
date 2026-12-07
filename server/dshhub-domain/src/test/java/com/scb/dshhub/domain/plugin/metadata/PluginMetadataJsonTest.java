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
                "displayNameOverride", "summaryOverride", "overviewOverride",
                "presentationInheritedFrom");
    }

    @Test
    void snapshotNoLongerCarriesVersionRowDuplicates() {
        Map<String, Object> snapshot = PluginMetadataJson.toSnapshot(metadata());

        assertThat(snapshot).doesNotContainKeys("enginesDsh", "submissionSource");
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
