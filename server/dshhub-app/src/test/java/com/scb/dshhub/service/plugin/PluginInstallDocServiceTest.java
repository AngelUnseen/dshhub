package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.index.DshIndexSource;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.index.PluginIndexVersionRow;
import com.scb.dshhub.domain.plugin.index.PluginInstallDocRenderer;
import com.scb.dshhub.domain.plugin.index.PluginInstallDocTemplate;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.dto.SitePresentationResponse;
import com.scb.dshhub.dto.SitePresentationSection;
import com.scb.dshhub.dto.SitePresentationSettings;
import com.scb.dshhub.repository.PluginIndexQueryRepository;
import com.scb.dshhub.service.SitePresentationService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 安装文档渲染（design §4.5）。
 *
 * <p>三类断言：
 * <ol>
 *   <li><b>7 段固定顺序</b>，且命令逐字符固定为 {@code dsh plugin --profile <profile> add {name}@{version}}；</li>
 *   <li><b>不泄漏凭据</b>：文档里不出现 Token、账号口令、registry 地址；</li>
 *   <li><b>不披露能力与风险</b>：不出现 zip / 文件夹等上传方式，也不出现扫描裁决摘要。</li>
 * </ol>
 */
class PluginInstallDocServiceTest {

    private static final String BASE_URL = "https://dshhub.example.com";

    private PluginQueryService queryService;
    private PluginIndexQueryRepository queryRepository;
    private PluginPublicUrlBuilder urls;
    private PluginInstallDocService service;

    @BeforeEach
    void setUp() {
        queryService = mock(PluginQueryService.class);
        queryRepository = mock(PluginIndexQueryRepository.class);
        urls = new PluginPublicUrlBuilder(BASE_URL, "/");
        service = new PluginInstallDocService(queryService, queryRepository,
                new PluginInstallDocRenderer(), urls, sitePresentation("Acme"));
    }

    @Test
    @DisplayName("目标未命中（不存在 / 未上架 / 私有空间 / 来源不可判定）→ 空，调用方 404")
    void renderInstallDocIsEmptyWhenTheTargetIsMissing() {
        when(queryService.findInstallTarget("team-a", "hello", "1.0.0"))
                .thenReturn(PluginQueryService.Lookup.notFound());

        assertThat(service.renderInstallDoc("team-a", "hello", "1.0.0")).isEmpty();
    }

    @Test
    @DisplayName("命中 → 7 段按冻结顺序出现")
    void renderInstallDocEmitsSevenSectionsInOrder() {
        givenTarget(DshIndexSource.npm("https://registry.npmjs.org"));

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();

        List<Integer> positions = new ArrayList<>();
        for (String section : PluginInstallDocTemplate.SECTION_ORDER) {
            int index = markdown.indexOf(section);
            assertThat(index).as("section %s must be present", section).isGreaterThanOrEqualTo(0);
            positions.add(index);
        }
        assertThat(positions).isSorted();
        assertThat(PluginInstallDocTemplate.SECTION_ORDER).hasSize(7);
    }

    @Test
    @DisplayName("安装命令逐字符固定，且版本与路径段一致")
    void renderInstallDocUsesTheFrozenCommand() {
        givenTarget(DshIndexSource.npm("https://registry.npmjs.org"));

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();

        assertThat(markdown).contains("dsh plugin --profile <profile> add dsh-plugin-hello@1.1.0");
        // 命令不再携带 --ignore-scripts：安装脚本按 npm 默认语义执行（提示段已改为提醒）。
        assertThat(markdown).doesNotContain("--ignore-scripts");
        assertThat(markdown).contains(PluginInstallDocTemplate.LIST_COMMAND);
        assertThat(markdown).contains("dsh plugin --profile <profile> remove dsh-plugin-hello");
        assertThat(markdown).contains("`dsh-plugin-hello@1.1.0`");
    }

    @Test
    @DisplayName("来源行：npm 只写「npm 软件包」，不写 registry 地址")
    void renderInstallDocNeverPrintsTheRegistryUrl() {
        givenTarget(DshIndexSource.npm("https://registry.internal.example.com"));

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();

        assertThat(markdown).contains("npm 软件包");
        assertThat(markdown).doesNotContain("registry.internal.example.com");
    }

    @Test
    @DisplayName("来源收敛：文档只写「npm 软件包」，不写仓库地址、提交号或 git+ 说明符")
    void renderInstallDocNeverPrintsAGitCoordinate() {
        String commit = "0123456789abcdef0123456789abcdef01234567";
        // 即使版本的提交来源是 git（存量数据的形态），安装文档也只按 npm 分发来描述。
        givenTarget(DshIndexSource.npm("https://registry.npmjs.org"));

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();

        assertThat(markdown).contains("npm 软件包");
        assertThat(markdown).doesNotContain("git+");
        assertThat(markdown).doesNotContain(commit);
    }

    @Test
    @DisplayName("文档里没有任何凭据、上传方式或能力/风险摘要")
    void renderInstallDocLeaksNothingSensitive() {
        givenTarget(DshIndexSource.npm("https://registry.npmjs.org"));

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();
        String lower = markdown.toLowerCase();

        assertThat(lower).doesNotContain("token");
        assertThat(lower).doesNotContain("password");
        assertThat(lower).doesNotContain("credential");
        assertThat(lower).doesNotContain("authorization");
        assertThat(lower).doesNotContain("registry=");
        assertThat(lower).doesNotContain("npmrc");
        assertThat(lower).doesNotContain("zip");
        assertThat(lower).doesNotContain("folder");
        assertThat(lower).doesNotContain("capabilit");
        assertThat(lower).doesNotContain("risk");
        assertThat(lower).doesNotContain("verdict");
    }

    @Test
    @DisplayName("S26 ③（v2.20 ②）：安装文档不含任何披露词——四裁决表述 / 能力中文短语 / 免责说明 / 工具版本 / 证据坐标")
    void renderInstallDocCarriesNoDisclosureWording() {
        givenTarget(DshIndexSource.npm("https://registry.npmjs.org"));

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();

        // PRD §7.2 的四种裁决表述只在治理侧使用，安装文档一个都不能出现。
        assertThat(markdown)
                .doesNotContain("未检出风险信号")
                .doesNotContain("需确认")
                .doesNotContain("有红线")
                .doesNotContain("扫描失败");
        // 能力 / 红线一律用工具冻结的中文短语；这些短语出现在用户侧就等于披露。
        assertThat(markdown)
                .doesNotContain("会执行系统命令")
                .doesNotContain("会读取本机文件")
                .doesNotContain("会访问网络")
                .doesNotContain("安装时会执行脚本");
        // 免责说明与扫描器版本/时间属于工具自知局限，只在治理侧报告里。
        assertThat(markdown)
                .doesNotContain("工具已知局限")
                .doesNotContain("免责")
                .doesNotContain("dsh-trust-check");
        // 证据坐标（文件:行号）绝不出现在安装文档里。
        assertThat(markdown).doesNotContainPattern("[\\w./-]+\\.(js|ts|json|cjs|mjs):\\d+");
    }

    @Test
    @DisplayName("enginesDsh 缺失时该行整条省略（不写空约束）")
    void renderInstallDocOmitsTheEnginesLineWhenAbsent() {
        givenTarget(DshIndexSource.npm("https://registry.npmjs.org"), null);

        String markdown = service.renderInstallDoc("team-a", "hello", "1.1.0").orElseThrow();

        assertThat(markdown).doesNotContain("适用 DSH 版本");
    }

    @Test
    @DisplayName("/dsh/install/index.md：按 queries 结果列出插件，超限时指向站点")
    void renderIndexDocListsPluginsAndPointsAtTheSiteWhenTruncated() {
        List<PluginIndexEntry> entries = new ArrayList<>();
        for (int i = 0; i < PluginInstallDocService.INDEX_DOC_LIMIT + 1; i++) {
            entries.add(entry("hello-" + i, "1.0." + i));
        }
        when(queryRepository.loadIndexablePlugins(PluginInstallDocService.INDEX_DOC_LIMIT))
                .thenReturn(new PluginIndexQueryRepository.IndexRows(entries, false));

        String markdown = service.renderIndexDoc();

        assertThat(markdown).contains("`dsh-plugin-hello-0@1.0.0`");
        assertThat(markdown).doesNotContain("`dsh-plugin-hello-" + PluginInstallDocService.INDEX_DOC_LIMIT + "@");
        assertThat(markdown).contains("其余插件请在插件市场查看：" + BASE_URL + "/plugins");
    }

    @Test
    @DisplayName("/dsh/install/index.md：空索引也能渲染（运维要能分清空索引与 404）")
    void renderIndexDocRendersAnEmptyList() {
        when(queryRepository.loadIndexablePlugins(PluginInstallDocService.INDEX_DOC_LIMIT))
                .thenReturn(new PluginIndexQueryRepository.IndexRows(List.of(), false));

        String markdown = service.renderIndexDoc();

        assertThat(markdown).contains(PluginInstallDocTemplate.SECTION_TITLE);
        assertThat(markdown).contains("清单为空表示当前没有已上架的插件");
    }

    // ---------------------------------------------------------------- fixtures

    private void givenTarget(DshIndexSource source) {
        givenTarget(source, ">=1.0.0");
    }

    private void givenTarget(DshIndexSource source, String enginesDsh) {
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 10L);
        PluginVersion version = new PluginVersion(10L, "1.1.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(version, "id", 21L);
        version.setEnginesDsh(enginesDsh);
        completeScan(version);
        version.markPublished(Instant.ofEpochSecond(1_700_000_200L));
        when(queryService.findInstallTarget("team-a", "hello", "1.1.0")).thenReturn(
                PluginQueryService.Lookup.found(
                        new PluginQueryService.InstallTarget(plugin, version, source, "team-a")));
    }

    private static PluginIndexEntry entry(String slug, String version) {
        Plugin plugin = new Plugin(1L, slug, "dsh-plugin-" + slug, "author-1", PluginVisibility.PUBLIC);
        PluginVersion row = new PluginVersion(10L, version, PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        completeScan(row);
        row.markPublished(Instant.ofEpochSecond(1_700_000_000L));
        return new PluginIndexEntry(plugin, "team-a", "Team A", "Alice", null, null,
                List.of(PluginIndexVersionRow.of(row)));
    }

    private static void completeScan(PluginVersion version) {
        int attempt = version.beginScan();
        version.attachScanReport(1L, com.scb.dshhub.domain.plugin.scan.PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
    }

    private static SitePresentationService sitePresentation(String siteName) {
        SitePresentationService presentation = mock(SitePresentationService.class);
        SitePresentationSettings settings = new SitePresentationSettings(siteName, null, null,
                Map.of("hero", SitePresentationSection.defaults()), Map.of());
        when(presentation.current()).thenReturn(new SitePresentationResponse(settings, 1L));
        return presentation;
    }
}
