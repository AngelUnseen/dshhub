package com.scb.dshhub.domain.plugin.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.shared.validation.ValidationResult;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 插件包内容校验：{@code dsh.bundle.patch}、补丁 YAML 结构、DSH 版本兼容性、入口文件。
 *
 * <p>断言的是规则本身，不看错误码——校验器只产出面向人的短句，错误码属于接口协议。
 * 与技能侧 {@code SkillPackageValidatorTest} 同一层同一角色。
 */
class PluginPackageValidatorTest {

    private static final String MANIFEST = "{\"name\":\"example\",\"version\":\"1.0.0\","
            + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

    private final PluginMetadataParser parser = new PluginMetadataParser();
    private final PluginPackageValidator validator = new PluginPackageValidator(parser);

    private List<PackageEntry> archive(String patchName, String patch, String... extraFiles) {
        List<PackageEntry> files = new ArrayList<>();
        files.add(entry(patchName, patch.getBytes(StandardCharsets.UTF_8)));
        for (String extra : extraFiles) {
            files.add(entry(extra, new byte[] {1}));
        }
        return files;
    }

    private static PackageEntry entry(String path, byte[] bytes) {
        return new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path));
    }

    private ValidationResult validate(String manifest, List<PackageEntry> archive) {
        return validator.validate(archive, parser.parse(manifest.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void acceptsDeclaredNonDefaultPatchPath() {
        var metadata = parser.parse(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./config/custom.yml\"}},"
                + "\"engines\":{\"dsh\":\">=0.2.0 <0.3.0\"}}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(validator.validate(archive("config/custom.yml",
                "- insert:\n    - id: example\n      name: example\n"), metadata).passed()).isTrue();
    }

    @Test
    void collectsMissingPatchMalformedYamlAndInvalidRange() {
        var metadata = parser.parse(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":[\"./missing.yml\",\"./broken.yml\"]}},"
                + "\"engines\":{\"dsh\":\"banana\"}}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(validator.validate(archive("broken.yml", "not: [valid"), metadata).errors())
                .hasSize(3);
    }

    @Test
    void rejectsMissingLocalModuleReferencedByPatch() {
        var metadata = parser.parse(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(validator.validate(archive("cordis.patch.yml",
                "- insert:\n    - id: demo\n      name: ./missing.js\n"), metadata).errors())
                .anyMatch(error -> error.contains("Missing local plugin module"));
    }

    @Test
    void acceptsLocalModuleThatExistsInThePackage() {
        var metadata = parser.parse(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(validator.validate(archive("cordis.patch.yml",
                "- insert:\n    - id: demo\n      name: ./dist/index.js\n", "dist/index.js"), metadata)
                .passed()).isTrue();
    }

    @Test
    void acceptsCordisJsExpressionAndUnknownTags() {
        String manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

        // 现场回归：cordis 的 !!js 表达式（全局 tag）曾被当成解析失败，作者照着报错无从下手。
        String jsExpression = "- insert:\n"
                + "    - id: huashu-design-skill\n"
                + "      name: '@deepseek-ai/dsh-skill-filesystem'\n"
                + "      config:\n"
                + "        providerName: huashu-design\n"
                + "        bundledSkillDir: !!js process.getBuiltinModule('node:path')"
                + ".dirname(process.getBuiltinModule('node:path').resolve('x'))\n";
        assertThat(validate(manifest, archive("cordis.patch.yml", jsExpression)).errors()).isEmpty();

        // 标签由宿主运行时定义，这里认不出也不该判成非法：只放行某个具体标签修不好下一个。
        String unknownTag = "- insert:\n    - id: demo\n      name: demo\n"
                + "      config:\n        dir: !whatever foo\n";
        assertThat(validate(manifest, archive("cordis.patch.yml", unknownTag)).errors()).isEmpty();
    }

    @Test
    void rejectsPatchThatIsNotAnOperationList() {
        var metadata = parser.parse(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}")
                .getBytes(StandardCharsets.UTF_8));

        assertThat(validate(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}"),
                archive("cordis.patch.yml", "insert:\n  - id: demo\n")).errors())
                .anyMatch(error -> error.startsWith("Bundle patch must be a nonempty YAML list"));
        assertThat(validate(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}"),
                archive("cordis.patch.yml", "[]\n")).errors())
                .anyMatch(error -> error.startsWith("Bundle patch must be a nonempty YAML list"));
        assertThat(validator.validate(archive("cordis.patch.yml", "- insert: []\n"), metadata).errors())
                .anyMatch(error -> error.contains("must be a nonempty module list"));
    }

    @Test
    void rejectsUnknownOrAmbiguousOperations() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- disable:\n    - demo\n")).errors())
                .anyMatch(error -> error.startsWith("Unsupported bundle patch operation 'disable'"));
        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- insert:\n    - id: demo\n      name: demo\n  remove:\n    - demo\n")).errors())
                .anyMatch(error -> error.contains("must contain exactly one operation"));
    }

    @Test
    void insertRequiresIdAndName() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- insert:\n    - name: demo\n")).errors())
                .anyMatch(error -> error.contains("is missing id"));
        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- insert:\n    - id: demo\n")).errors())
                .anyMatch(error -> error.contains("is missing name"));
    }

    @Test
    void nameInsideModuleConfigIsNotTreatedAsAFileReference() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- insert:\n    - id: demo\n      name: '@team/plugin'\n"
                        + "      config:\n        name: ./not-a-module-entry\n")).passed()).isTrue();
    }

    @Test
    @Timeout(10)
    void selfReferencingAliasesDoNotLoopForever() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

        assertThatCode(() -> validate(manifest, archive("cordis.patch.yml",
                "- disabled: &a\n    - *a\n"))).doesNotThrowAnyException();
    }

    @Test
    void overrideAndRemoveNeedIdentifiers() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- override:\n    config:\n      port: 8080\n")).errors())
                .anyMatch(error -> error.contains("must identify a module by id"));
        assertThat(validate(manifest, archive("cordis.patch.yml",
                "- remove:\n    - demo\n    - other\n")).passed()).isTrue();
    }

    @Test
    void enginesDshRangeIsValidatedWithARealSemverGrammar() {
        assertThat(PluginPackageValidator.validRange(">=0.2.0 <0.3.0")).isTrue();
        assertThat(PluginPackageValidator.validRange("^1.2.3")).isTrue();
        assertThat(PluginPackageValidator.validRange("~1.2")).isTrue();
        assertThat(PluginPackageValidator.validRange("1.x")).isTrue();
        assertThat(PluginPackageValidator.validRange("1.2.3 - 2.0.0")).isTrue();
        assertThat(PluginPackageValidator.validRange("^1.2.3 || ^2.0.0")).isTrue();
        assertThat(PluginPackageValidator.validRange("1.2.3")).isTrue();

        assertThat(PluginPackageValidator.validRange("banana")).isFalse();
        assertThat(PluginPackageValidator.validRange("1.2.3.4")).isFalse();
        assertThat(PluginPackageValidator.validRange(">=1.0.0 <")).isFalse();
        assertThat(PluginPackageValidator.validRange("^")).isFalse();
        assertThat(PluginPackageValidator.validRange("latest")).isFalse();
        assertThat(PluginPackageValidator.validRange("||")).isFalse();
        assertThat(PluginPackageValidator.validRange("1.0.0 || ")).isFalse();
        assertThat(PluginPackageValidator.validRange(null)).isFalse();
    }

    @Test
    void undeclaredEnginesFallBackToDshPeerDependencies() {
        assertThat(validate("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},"
                + "\"peerDependencies\":{\"@deepseek-ai/dsh\":\"^0.2.0\"}}",
                archive("p.yml", "- remove: demo\n")).passed()).isTrue();

        assertThat(validate("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},"
                + "\"peerDependencies\":{\"@deepseek-ai/dsh\":\"banana\"}}",
                archive("p.yml", "- remove: demo\n")).errors())
                .anyMatch(error -> error.startsWith("Invalid DSH peer dependency SemVer range"));

        // 非 DSH 的 peer 与版本兼容性无关，不参与判定。
        assertThat(validate("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},"
                + "\"peerDependencies\":{\"react\":\"banana\"}}",
                archive("p.yml", "- remove: demo\n")).passed()).isTrue();
    }

    @Test
    void declaredEntryMustExist() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},\"main\":\"./dist/index.js\"}";

        assertThat(validate(manifest, archive("p.yml", "- remove: demo\n")).errors())
                .anyMatch(error -> error.startsWith("Missing declared plugin entry"));
        assertThat(validate(manifest, archive("p.yml", "- remove: demo\n", "dist/index.js")).passed())
                .isTrue();
    }

    @Test
    void sourceTreeUploadIsRejectedByTheExportsRootEntry() {
        // 真实事故复盘：@astron-team/skillhub-dsh@0.6.4 把源码树当包传上来，
        // exports["."].default 指着 ./lib/index.js，包里只有 src/。受理放过 → 扫描才发现 →
        // 用户白等一个恢复窗口。这条规则就是为了把它拦在受理。
        var manifest = "{\"name\":\"@team/plugin\",\"version\":\"0.6.4\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}},"
                + "\"exports\":{\".\":{\"types\":\"./lib/types/index.d.ts\",\"default\":\"./lib/index.js\"},"
                + "\"./client\":{\"default\":\"./lib/client.js\"},"
                + "\"./types\":{\"types\":\"./lib/types/host/types.d.ts\"}}}";

        assertThat(validate(manifest, archive("cordis.patch.yml", "- remove: demo\n", "src/index.ts"))
                .errors()).singleElement().asString()
                .contains("Missing declared plugin entry: ./lib/index.js")
                .contains("exports[\".\"].default")
                .contains("build the package before publishing");

        // 只缺子路径入口与 types 不算问题：它们不是 DSH 加载这个包的根入口。
        assertThat(validate(manifest, archive("cordis.patch.yml", "- remove: demo\n",
                "lib/index.js")).passed()).isTrue();
    }

    @Test
    void exportsStringFormIsCheckedLikeAMain() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},\"exports\":\"./dist/index.js\"}";

        assertThat(validate(manifest, archive("p.yml", "- remove: demo\n")).errors())
                .anyMatch(error -> error.contains("(declared by exports)"));
        assertThat(validate(manifest, archive("p.yml", "- remove: demo\n", "dist/index.js")).passed())
                .isTrue();
    }

    @Test
    void entryDeclaredByBothExportsAndMainIsReportedOnce() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},"
                + "\"exports\":{\".\":\"./lib/index.js\"},\"main\":\"./lib/index.js\"}";

        assertThat(validate(manifest, archive("p.yml", "- remove: demo\n")).errors())
                .singleElement().asString().contains("Missing declared plugin entry: ./lib/index.js");
    }

    @Test
    void exportsWithoutRootSubpathNeedsNoEntryCheck() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}},"
                + "\"exports\":{\"./client\":{\"default\":\"./lib/client.js\"}}}";

        assertThat(validate(manifest, archive("p.yml", "- remove: demo\n")).passed()).isTrue();
    }

    @Test
    void missingOrUnparsableManifestIsReportedWithoutAnException() {
        assertThat(validator.validate(List.of()).errors())
                .containsExactly("Missing required file: package.json at root");

        var broken = List.of(entry("package.json", "{\"name\":\"x\",".getBytes(StandardCharsets.UTF_8)));
        // 不带参数时只报「Invalid package.json」：这一句会原样进 `msg` 回显给用户，
        // 不允许把 `error.plugin.metadata.*` 这类内部消息码拼进去。
        assertThat(validator.validate(broken).errors()).singleElement()
                .asString().isEqualTo("Invalid package.json");
    }

    @Test
    void requireValidThrowsTheSharedPublishMessage() {
        // 声明了 dsh.bundle 却没声明 dsh.bundle.patch：清单合法，包内容不合规。
        var metadata = parser.parse(("{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":true}}").getBytes(StandardCharsets.UTF_8));
        var manifestWithoutPatch = List.<PackageEntry>of();
        assertThatThrownBy(() -> validator.requireValid(manifestWithoutPatch, metadata))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.publish.package.invalid");
    }

    @Test
    void validationHasNoTimeBudgetProblemsOnLargePatchLists() {
        var manifest = "{\"name\":\"example\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./p.yml\"}}}";
        StringBuilder patch = new StringBuilder();
        for (int index = 0; index < 2000; index++) {
            patch.append("- insert:\n    - id: demo").append(index)
                    .append("\n      name: '@team/plugin'\n");
        }
        long started = System.nanoTime();
        assertThat(validate(manifest, archive("p.yml", patch.toString())).passed()).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void declaredPathsAreResolvedAgainstTheManifestDirectory() {
        // 「压缩文件夹本身」会多一层顶层目录：清单里的 ./cordis.patch.yml 相对清单所在目录，
        // 不相对归档根目录。两条入口（自解析 / 复用元数据）必须给出同一个结论。
        List<PackageEntry> wrapped = List.of(
                entry("my-plugin/package.json", MANIFEST.getBytes(StandardCharsets.UTF_8)),
                entry("my-plugin/cordis.patch.yml", "- remove: demo\n".getBytes(StandardCharsets.UTF_8)));

        assertThat(validator.validate(wrapped).passed()).isTrue();
        assertThat(validator.validate(wrapped, parser.parse(MANIFEST.getBytes(StandardCharsets.UTF_8)))
                .passed()).isTrue();
    }

    @Test
    void everyIndependentProblemIsReportedInOnePass() {
        // 清单规则与条目结构问题互不依赖：一次请求里全部报出，不让作者改一个报一个。
        List<PackageEntry> broken = new ArrayList<>();
        broken.add(entry("package.json", MANIFEST.getBytes(StandardCharsets.UTF_8)));
        broken.add(entry("assets", new byte[] {1}));
        broken.add(entry("assets/logo.png", new byte[] {1}));

        assertThat(validator.validate(broken).errors())
                .anyMatch(error -> error.contains("file/directory conflict"))
                .anyMatch(error -> error.contains("Missing bundle patch file"));
    }

    @Test
    void manifestMustBeSpelledExactlyLowercase() {
        List<PackageEntry> misspelled = List.of(
                entry("Package.json", MANIFEST.getBytes(StandardCharsets.UTF_8)),
                entry("cordis.patch.yml", "- remove: demo\n".getBytes(StandardCharsets.UTF_8)));

        // 不能报成「缺少 package.json」：包里有清单，只是大小写装到 Linux 上就找不到了。
        assertThat(validator.validate(misspelled).errors())
                .anyMatch(error -> error.contains("must be spelled exactly 'package.json'"))
                .noneMatch(error -> error.startsWith("Missing required file"));
    }

    @Test
    void oneWrapperLevelIsToleratedEvenWithoutStripping() {
        // 只有一层顶层目录时，清单里的路径相对清单自身所在目录——历史包（以及没经过
        // 剥离的存量制品）就是这样，不能报成「文件缺失」。
        List<PackageEntry> wrapped = List.of(
                entry("dist/package.json", MANIFEST.getBytes(StandardCharsets.UTF_8)),
                entry("dist/cordis.patch.yml", "- remove: demo\n".getBytes(StandardCharsets.UTF_8)));

        assertThat(validator.validate(wrapped).passed()).isTrue();
    }

    @Test
    void requireValidReturnsTheParsedManifestSoPreviewDoesNotParseTwice() {
        List<PackageEntry> archive = List.of(
                entry("package.json", MANIFEST.getBytes(StandardCharsets.UTF_8)),
                entry("cordis.patch.yml", "- remove: demo\n".getBytes(StandardCharsets.UTF_8)));

        PluginMetadata metadata = validator.requireValid(archive);

        assertThat(metadata.name()).isEqualTo("example");
        assertThat(validator.requireValid(archive).version()).isEqualTo("1.0.0");
    }
}
