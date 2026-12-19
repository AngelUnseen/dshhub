package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 预览与发布共用同一套包内容规则：预览只有成功形态，失败一律 400。
 *
 * <p>与技能侧 {@code SkillPackagePreviewServiceTest} 同构——响应只回六个平铺字段，
 * 不回校验报告、不回指纹、不回来源类型。
 */
class PluginPackagePreviewServiceTest {

    private final PluginMetadataParser parser = new PluginMetadataParser();
    private final PluginPackagePreviewService service =
            new PluginPackagePreviewService(new PluginPackageValidator(parser));

    @Test
    void returnsTheSixPackageDefaults() {
        var response = service.preview(packageWith("""
                {"name":"@team/demo","description":"一句话简介","version":"1.2.3",
                 "dsh":{"bundle":{"patch":"./cordis.patch.yml"},"displayName":"演示插件",
                        "overview":"包内概览"}}
                """, patch("- insert:\n    - id: demo\n      name: '@team/plugin'\n")));

        assertThat(response.name()).isEqualTo("@team/demo");
        assertThat(response.displayName()).isEqualTo("演示插件");
        assertThat(response.description()).isEqualTo("一句话简介");
        assertThat(response.shortDescription()).isEqualTo("一句话简介");
        assertThat(response.overview()).isEqualTo("包内概览");
        assertThat(response.version()).isEqualTo("1.2.3");
    }

    @Test
    void displayNameFallsBackToPackageName() {
        var response = service.preview(packageWith("""
                {"name":"@team/demo","version":"1.0.0","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}
                """, patch("- remove: demo\n")));

        assertThat(response.displayName()).isEqualTo("@team/demo");
        assertThat(response.description()).isNull();
        assertThat(response.overview()).isNull();
    }

    @Test
    void missingPackageJsonCannotBePreviewed() {
        DomainBadRequestException failure = catchThrowableOfType(
                () -> service.preview(List.of()), DomainBadRequestException.class);

        assertThat(failure.messageCode()).isEqualTo("error.plugin.publish.package.invalid");
        assertThat(failure.messageArgs()).containsExactly("Missing required file: package.json at root");
    }

    @Test
    void invalidPackageIsRejectedWithTheSharedPublishMessage() {
        var archive = packageWith("""
                {"name":"@team/demo","version":"1.0.0","dsh":{"bundle":{"patch":"./missing.yml"}}}
                """);

        DomainBadRequestException failure = catchThrowableOfType(
                () -> service.preview(archive), DomainBadRequestException.class);

        assertThat(failure.messageCode()).isEqualTo("error.plugin.publish.package.invalid");
        assertThat(String.valueOf(failure.messageArgs()[0])).contains("Missing bundle patch file");
    }

    @Test
    void bundleDeclarationIsStillRequired() {
        var archive = packageWith("{\"name\":\"@team/demo\",\"version\":\"1.0.0\"}");

        DomainBadRequestException failure = catchThrowableOfType(
                () -> service.preview(archive), DomainBadRequestException.class);

        assertThat(failure.messageCode()).isEqualTo("error.plugin.publish.package.invalid");
        // 这一句会直接进 `msg` 回显给用户：必须是能读的原因，不是消息码。
        // 「没声明 dsh.bundle」和「JSON 写坏」是两种不同的拒绝，不能塌成一句。
        assertThat(String.valueOf(failure.messageArgs()[0]))
                .contains("does not declare dsh.bundle");
    }

    @Test
    void responseCarriesNoReportOrFingerprintFields() throws Exception {
        var response = service.preview(packageWith("""
                {"name":"@team/demo","version":"1.0.0","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}
                """, patch("- remove: demo\n")));

        String serialized = new ObjectMapper().writeValueAsString(response);

        assertThat(serialized)
                .doesNotContain("passed")
                .doesNotContain("errors")
                .doesNotContain("sha512")
                .doesNotContain("presentation")
                .doesNotContain("warnings")
                .doesNotContain("sourceType")
                .doesNotContain("packageName")
                .doesNotContain("entryCount");
    }

    @Test
    void overviewFallsBackToReadmeBodySoThePublishPageIsNotBlank() {
        var files = new ArrayList<>(packageFiles("""
                {"name":"@team/demo","version":"1.0.0","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}
                """, List.of(patch("- remove: demo\n"))));
        files.add(entry("README.md", "# README".getBytes(StandardCharsets.UTF_8)));

        // 概览与受理阶段同一条回落链（dsh.overview → README 正文）：发布页留空、详情页却有内容，
        // 是作者最不能理解的一种自相矛盾。Git 来源拿不到本地文件，这一步只能由服务端做。
        assertThat(service.preview(files).overview()).isEqualTo("# README");
    }

    @Test
    void explicitPackageOverviewOutranksReadmeBody() {
        var files = new ArrayList<>(packageFiles("""
                {"name":"@team/demo","version":"1.0.0","dsh":{"bundle":{"patch":"./cordis.patch.yml"},
                        "overview":"包内概览"}}
                """, List.of(patch("- remove: demo\n"))));
        files.add(entry("README.md", "# README".getBytes(StandardCharsets.UTF_8)));

        assertThat(service.preview(files).overview()).isEqualTo("包内概览");
    }

    @Test
    void longReadmeIsCutToTheOverviewEditorLimit() {
        String readme = "# 标题\n" + "正文".repeat(PluginMetadata.MAX_OVERVIEW_LENGTH);
        var files = new ArrayList<>(packageFiles("""
                {"name":"@team/demo","version":"1.0.0","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}
                """, List.of(patch("- remove: demo\n"))));
        files.add(entry("README.md", readme.getBytes(StandardCharsets.UTF_8)));

        // README 允许 10 万字符、概览编辑器只收 2 万：透传原文会让用户一打开编辑器就撞校验。
        assertThat(service.preview(files).overview()).hasSize(PluginMetadata.MAX_OVERVIEW_LENGTH);
    }

    @Test
    void unbuildablePackagePutsTheRealReasonIntoTheUserFacingMessage() {
        var archive = packageWith("""
                {"name":"@team/demo","version":"1.0.0",
                 "exports":{".":{"default":"./lib/index.js"}},
                 "dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}
                """, patch("- remove: demo\n"));

        DomainBadRequestException failure = catchThrowableOfType(
                () -> service.preview(archive), DomainBadRequestException.class);

        assertThat(failure.errorCode()).isEqualTo("PLUGIN_PACKAGE_BUILD_REQUIRED");
        assertThat(failure.messageCode()).isEqualTo("error.plugin.publish.buildRequired");
        assertThat(failure.details()).containsKey("reason");
        // 这条码的文案整句由服务端下发（前端 PLUGIN_SERVER_COPY_CODES），所以 {0} 必须有值：
        // 只写 details 不传消息参数时，界面会原样显示「这个包无法在服务端构建：{0}。…」，
        // 作者拿不到任何可执行信息（这就是本次修的缺陷）。
        assertThat(failure.messageArgs()).hasSize(1);
        assertThat(String.valueOf(failure.messageArgs()[0])).contains("lib/index.js");
        assertThat(failure.details().get("reason")).isEqualTo(failure.messageArgs()[0]);

        String rendered = render("error.plugin.publish.buildRequired", failure.messageArgs());
        assertThat(rendered)
                .doesNotContain("{0}")
                .contains("lib/index.js")
                .contains("本地执行构建");
    }

    @Test
    void sourceTreeIsRejectedBecauseThePlatformDoesNotBuild() {
        // 有 lockfile = 源码树。平台不构建（builder 已下线），所以这里必须是拒绝，
        // 而不是「预检回 buildRequired=true 然后服务端构建」。原因要指出是哪个 lockfile。
        var files = new ArrayList<>(packageWith("""
                {"name":"@team/demo","version":"1.0.0",
                 "dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}
                """, patch("- remove: demo\n"), entry("src/index.ts", new byte[] {1})));
        files.add(entry("bun.lock", new byte[] {1}));

        DomainBadRequestException failure = catchThrowableOfType(
                () -> service.preview(files), DomainBadRequestException.class);

        assertThat(failure.errorCode()).isEqualTo("PLUGIN_PACKAGE_BUILD_REQUIRED");
        assertThat(failure.details().get("reason")).asString().contains("bun.lock");
    }

    /** 用真实的 messages_zh.properties 渲染一次，与 ApiResponseFactory#localizedOrNull 同一条路。 */
    private static String render(String code, Object... args) {
        var source = new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        return source.getMessage(code, args, java.util.Locale.SIMPLIFIED_CHINESE);
    }

    private List<PackageEntry> packageWith(String manifest, PackageEntry... extra) {
        return packageFiles(manifest, List.of(extra));
    }

    private List<PackageEntry> packageFiles(String manifest, List<PackageEntry> extra) {
        List<PackageEntry> files = new ArrayList<>();
        files.add(entry("package.json", manifest.getBytes(StandardCharsets.UTF_8)));
        files.addAll(extra);
        return files;
    }

    private PackageEntry patch(String content) {
        return entry("cordis.patch.yml", content.getBytes(StandardCharsets.UTF_8));
    }

    private static PackageEntry entry(String path, byte[] bytes) {
        return new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path));
    }
}
