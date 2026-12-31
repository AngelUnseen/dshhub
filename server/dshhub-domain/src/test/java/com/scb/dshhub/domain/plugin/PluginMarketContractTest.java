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
        assertEquals("plugin-index/current.json", PluginMarketContract.INDEX_POINTER_KEY);
        assertEquals("plugin-index/v0000000042.json", PluginMarketContract.indexObjectKey(42));
        assertEquals("plugin-index/v0000000000.json", PluginMarketContract.indexObjectKey(0));
        assertEquals("plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.svg",
                PluginMarketContract.avatarObjectKey(3L, "0c981653-eb38-4f21-9a01-000000000001", "svg"));
        assertEquals("plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.webp",
                PluginMarketContract.avatarObjectKey(3L, "0c981653-eb38-4f21-9a01-000000000001", "webp"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.avatarObjectKey(3L, "../escape", "png"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.avatarObjectKey(3L, "0c981653-eb38-4f21-9a01-000000000001", "gif"));
        assertEquals("plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.png",
                PluginMarketContract.avatarObjectKeyFromPath(3L,
                        "0c981653-eb38-4f21-9a01-000000000001.png"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.avatarObjectKeyFromPath(3L, "../../etc/passwd"));
        assertEquals("plugin-packages/3/123/package.tgz",
                PluginMarketContract.tarballObjectKey(3L, 123L));
        assertEquals("plugins/3/123/docs/guide.md",
                PluginMarketContract.fileObjectKey(3L, 123L, "docs/guide.md"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.tarballObjectKey(null, 123L));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.tarballObjectKey(3L, null));
    }

    /**
     * 成员文件键与整包键必须是两个命名空间：包内真的有 {@code package.tgz} 时不能与整包撞键。
     *
     * <p>两层 ID 都必填，因此不同插件即使发布相同版本、或不同版本之间也不会撞键。
     */
    @Test
    void fileKeysAreSeparateFromTheTarballKeyAndRejectUnsafePaths() {
        assertEquals("plugin-packages/3/7/package.tgz", PluginMarketContract.tarballObjectKey(3L, 7L));
        assertEquals("plugins/3/7/package.tgz", PluginMarketContract.fileObjectKey(3L, 7L, "package.tgz"));
        assertTrue(!PluginMarketContract.tarballObjectKey(3L, 7L)
                .equals(PluginMarketContract.fileObjectKey(3L, 7L, "package.tgz")));
        assertTrue(!PluginMarketContract.fileObjectKey(3L, 7L, "a.md")
                .equals(PluginMarketContract.fileObjectKey(4L, 7L, "a.md")));

        // 绝对路径 / 空段 / 点段一律拒绝生成键。
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.fileObjectKey(3L, 7L, "/etc/passwd"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.fileObjectKey(3L, 7L, "../escape"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.fileObjectKey(3L, 7L, "a//b"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.fileObjectKey(3L, 7L, ""));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.fileObjectKey(null, 7L, "a.md"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginMarketContract.fileObjectKey(3L, null, "a.md"));
    }

    @Test
    void pointerObjectUsesExactlyTheFrozenFieldSet() {
        assertEquals(List.of("format", "gen", "key", "sha256", "size", "builtAt", "previous"),
                PluginMarketContract.INDEX_POINTER_FIELDS);
        assertEquals(1, PluginMarketContract.PLUGIN_INDEX_FORMAT);
    }

    @Test
    void errorCodesStayWithinTheFrozenSynchronousAndAsynchronousFamilies() {
        // 预检存储下线后，5 条「凭据失效」码随之删除：不再存在会失效的中间物。
        // 服务端构建落地时新增 2 条（50 → 52）：
        // `PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE`（只有构建失败才可重试）与
        // `PLUGIN_PACKAGE_BUILD_REQUIRED`（这个包必须先在服务端构建）。两者都是新的失败形态，
        // 不登记就会塌成通用兜底句，作者不知道该改包还是该点重试。
        // 上传通道改收 npm pack 的 tarball 后新增 1 条（52 → 53）：交 .zip 与「包不安全」
        // 是两种失败，前者能靠换格式自愈，塌进 ARCHIVE_UNSAFE 会把作者引到错的排查方向。
        assertEquals(53, PluginMarketContract.SYNCHRONOUS_ERROR_CODES.size());
        assertEquals(3, PluginMarketContract.ASYNC_SCAN_ERROR_CODES.size());
        assertEquals(56, PluginMarketContract.ALL_ERROR_CODES.size());
        for (String code : PluginMarketContract.ALL_ERROR_CODES) {
            assertTrue(code.matches("PLUGIN_[A-Z]+_[A-Z0-9_]+"), code);
        }
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_GIT_FIELD_NOT_SUPPORTED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_SCAN_INVALID_REPORT"));
        // PACKAGE 族由服务端构建引入：原因在「包本身要构建」，既不属 CONFLICT（不是坐标冲突），
        // 也不属 VALIDATION（包内容本身合法）。
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_PACKAGE_BUILD_REQUIRED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_PACKAGE_TGZ_REQUIRED"));
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE"));
        // 补丁缺失码已无生产方（不再固定要求根目录 `cordis.patch.yml`），但错误码族是冻结契约，
        // 前端码表仍按它取文案：保留在族里，且不得被新代码复用为“包内文件缺失”的通用出口。
        assertTrue(PluginMarketContract.ALL_ERROR_CODES.contains("PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING"));
    }
}
