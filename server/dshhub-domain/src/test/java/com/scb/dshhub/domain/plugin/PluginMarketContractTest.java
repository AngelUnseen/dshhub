package com.scb.dshhub.domain.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** T01 共享产物快照断言（tasks.md T01 验收；design §8.2/§8.3/§7.4.1）。 */
class PluginMarketContractTest {

    @Test
    void pluginKeyMatchesSha1SnapshotForPlainAndScopedNames() {
        assertEquals("f3d549927e7ae177", PluginMarketContract.pluginKey("my-plugin"));
        assertEquals("0c981653eb38f219", PluginMarketContract.pluginKey("@team/bar"));
        assertEquals("d331f3c29f0a77eb", PluginMarketContract.pluginKey("com.example/demo-plugin"));
        assertTrue(PluginMarketContract.pluginKey("任何/名字").matches("[0-9a-f]{16}"));
        assertThrows(IllegalArgumentException.class, () -> PluginMarketContract.pluginKey(""));
    }

    @Test
    void objectKeysMatchFrozenTemplates() {
        assertEquals("dsh/index/current.json", PluginMarketContract.INDEX_POINTER_KEY);
        assertEquals("dsh/index/v0000000042.json", PluginMarketContract.indexObjectKey(42));
        assertEquals("dsh/index/v0000000000.json", PluginMarketContract.indexObjectKey(0));
        assertEquals("dsh/icons/0c981653eb38f219.svg",
                PluginMarketContract.iconObjectKey("0c981653eb38f219", "svg"));
        assertEquals("dsh/icons/0c981653eb38f219.webp",
                PluginMarketContract.iconObjectKey("0c981653eb38f219", "webp"));
        assertEquals("plugin/staging/123/package.tgz", PluginMarketContract.stagingObjectKey("123"));
        assertThrows(IllegalArgumentException.class, () -> PluginMarketContract.stagingObjectKey("../escape"));
    }

    /**
     * 预检键与暂存键必须是两个命名空间：publish 的前缀白名单只认 {@code plugin/preview/}，
     * 认错就等于允许把别的版本的暂存物发布成自己的插件。
     */
    @Test
    void previewObjectKeyIsDistinctFromStagingKeyAndStrictlyShaped() {
        String uuid = "0b9f8d3a-1c2e-4f5a-9b6c-7d8e9f0a1b2c";
        assertEquals("plugin/preview/" + uuid + "/package.tgz",
                PluginMarketContract.previewObjectKey(uuid));

        assertTrue(PluginMarketContract.isPreviewObjectKey(PluginMarketContract.previewObjectKey(uuid)));
        // 暂存键不是预检键，反之亦然。
        assertTrue(!PluginMarketContract.isPreviewObjectKey(PluginMarketContract.stagingObjectKey("123")));
        assertEquals("plugin/staging/123/package.tgz", PluginMarketContract.stagingObjectKey("123"));

        // 路径穿越 / 大写 / 少一段 / 前后缀不符，一律拒绝。
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.previewObjectKey("../staging/1"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.previewObjectKey("0B9F8D3A-1C2E-4F5A-9B6C-7D8E9F0A1B2C"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.previewObjectKey("0b9f8d3a-1c2e-4f5a"));
        assertThrows(IllegalArgumentException.class, () -> PluginMarketContract.previewObjectKey(null));
        assertTrue(!PluginMarketContract.isPreviewObjectKey(null));
        assertTrue(!PluginMarketContract.isPreviewObjectKey("plugin/preview/../package.tgz"));
        assertTrue(!PluginMarketContract.isPreviewObjectKey("plugin/preview/x/package.tgz"));
    }

    @Test
    void pointerObjectUsesExactlyTheFrozenFieldSet() {
        assertEquals(List.of("format", "gen", "key", "sha256", "size", "builtAt", "previous"),
                PluginMarketContract.INDEX_POINTER_FIELDS);
        assertEquals(1, PluginMarketContract.PLUGIN_INDEX_FORMAT);
    }

    @Test
    void errorCodeSetHas55SynchronousAnd3AsynchronousCodes() {
        assertEquals(55, PluginMarketContract.SYNCHRONOUS_ERROR_CODES.size());
        assertEquals(3, PluginMarketContract.ASYNC_SCAN_ERROR_CODES.size());
        assertEquals(58, PluginMarketContract.ALL_ERROR_CODES.size());
        for (String code : PluginMarketContract.ALL_ERROR_CODES) {
            assertTrue(code.matches("PLUGIN_[A-Z]+_[A-Z0-9_]+"), code);
        }
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_GIT_FIELD_NOT_SUPPORTED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_SCAN_INVALID_REPORT"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING"));
    }
}
