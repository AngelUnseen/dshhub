package com.iflytek.skillhub.domain.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** T01 frozen shared-product snapshot (tasks.md T01 acceptance; design §8.2/§8.3/§7.4.1). */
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
        assertEquals("plugin/staging/sub-123/package.tgz", PluginMarketContract.stagingObjectKey("sub-123"));
        assertThrows(IllegalArgumentException.class, () -> PluginMarketContract.stagingObjectKey("../escape"));
    }

    @Test
    void pointerObjectUsesExactlyTheFrozenFieldSet() {
        assertEquals(List.of("format", "gen", "key", "sha256", "size", "builtAt", "previous"),
                PluginMarketContract.INDEX_POINTER_FIELDS);
        assertEquals(1, PluginMarketContract.PLUGIN_INDEX_FORMAT);
    }

    @Test
    void errorCodeSetHas51SynchronousAnd3AsynchronousCodes() {
        assertEquals(51, PluginMarketContract.SYNCHRONOUS_ERROR_CODES.size());
        assertEquals(3, PluginMarketContract.ASYNC_SCAN_ERROR_CODES.size());
        assertEquals(54, PluginMarketContract.ALL_ERROR_CODES.size());
        for (String code : PluginMarketContract.ALL_ERROR_CODES) {
            assertTrue(code.matches("PLUGIN_[A-Z]+_[A-Z0-9_]+"), code);
        }
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_GIT_FIELD_NOT_SUPPORTED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_SCAN_INVALID_REPORT"));
    }
}
