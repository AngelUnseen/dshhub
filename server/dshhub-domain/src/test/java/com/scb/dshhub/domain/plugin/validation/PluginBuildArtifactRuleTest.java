package com.scb.dshhub.domain.plugin.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 「上传的必须是构建产物」这条闸门的判据。
 *
 * <p>平台已停用服务端构建：源码树在这里被拒，作者看到的是「请先在本地构建」，
 * 而不是上线一个装不上的包。断言只看判据与错误码，文案本身由模板负责。
 */
class PluginBuildArtifactRuleTest {

    private static final String MANIFEST = "{\"name\":\"example\",\"version\":\"1.0.0\","
            + "\"main\":\"lib/index.js\","
            + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

    private final PluginMetadataParser parser = new PluginMetadataParser();
    private final PluginPackageValidator validator = new PluginPackageValidator(parser);

    @Test
    @DisplayName("已构建产物：入口在包内、没有 lockfile，直接放行")
    void acceptsABuiltArtifact() {
        List<PackageEntry> entries = archive(List.of("package.json", "lib/index.js",
                "cordis.patch.yml"));

        assertThatCode(() -> require(entries)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("源码树：命中任一 lockfile 即拒，并指出是哪个文件")
    void rejectsSourceTreesByLockfile() {
        for (String lockfile : List.of("bun.lock", "bun.lockb", "package-lock.json",
                "pnpm-lock.yaml", "yarn.lock")) {
            // 即使包里顺手带了产物入口，lockfile 仍说明这是源码树。
            List<PackageEntry> entries = archive(List.of("package.json", "lib/index.js",
                    "cordis.patch.yml", lockfile));

            assertThatThrownBy(() -> require(entries))
                    .isInstanceOfSatisfying(DomainBadRequestException.class, failure -> {
                        assertThat(failure.errorCode())
                                .isEqualTo(PluginBuildArtifactRule.ERROR_CODE);
                        assertThat(failure.messageArgs()[0].toString()).contains(lockfile);
                    });
        }
    }

    @Test
    @DisplayName("声明的入口缺失：源码树没有 lib/index.js，拒绝并点名入口")
    void rejectsAMissingDeclaredEntry() {
        List<PackageEntry> entries = archive(List.of("package.json", "src/index.ts",
                "cordis.patch.yml"));

        assertThatThrownBy(() -> require(entries))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo(PluginBuildArtifactRule.ERROR_CODE);
                    assertThat(failure.messageArgs()[0].toString()).contains("lib/index.js");
                });
    }

    @Test
    @DisplayName("锁文件只认清单所在层：fixtures 里随包带的 lockfile 不算源码树")
    void ignoresNestedLockfiles() {
        List<PackageEntry> entries = archive(List.of("package.json", "lib/index.js",
                "test/fixtures/bun.lock", "cordis.patch.yml"));

        assertThatCode(() -> require(entries)).doesNotThrowAnyException();
    }

    private void require(List<PackageEntry> entries) {
        // 只跑这条闸门本身：清单能否合法安装由 PluginPackageValidator 的用例负责。
        PluginMetadata metadata = parser.parse(MANIFEST.getBytes(StandardCharsets.UTF_8));
        PluginBuildArtifactRule.requireBuiltArtifact(entries, metadata, validator);
    }

    private List<PackageEntry> archive(List<String> paths) {
        List<PackageEntry> files = new ArrayList<>();
        for (String path : paths) {
            byte[] content = "package.json".equals(path)
                    ? MANIFEST.getBytes(StandardCharsets.UTF_8)
                    : new byte[] {1};
            files.add(new PackageEntry(path, content, content.length,
                    PackageEntries.contentTypeOf(path)));
        }
        return files;
    }
}
