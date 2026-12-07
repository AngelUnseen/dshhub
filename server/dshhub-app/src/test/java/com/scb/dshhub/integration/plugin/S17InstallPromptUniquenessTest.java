package com.scb.dshhub.integration.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.dto.PluginVersionResponse;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.domain.PageRequest;

/**
 * <b>S17：{@code installPrompt} 的版本唯一性</b>（PRD §7.2.1、design §16 S17）。
 *
 * <p>这句话是用户唯一会复制的安装入口，所以它里面的<b>两处版本必须是同一个变量拼两次</b>：
 * 安装文档 URL 的 {@code {version}} 段，和 {@code name@{version}}。任何一处单独变化都会让
 * 用户复制到"文档说 A、命令装 B"的组合，而 DSH 那边不会报错，只会装错。
 *
 * <p>本测试把三条断言依次钉住：两处相等 → 都等于此刻最新 {@code PUBLISHED} 版本 →
 * {@code versions[]} 不承载任何安装路径信息（否则前端就有第二种拼法）。
 */
class S17InstallPromptUniquenessTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");
    private static final String BASE_URL = "https://dshhub.example.com";

    /** 从提示句里抠出两处版本：安装文档 URL 段 + {@code package@version}。 */
    private static final Pattern PROMPT = Pattern.compile(
            "^请按照 (\\S+) 安装 DSH 插件 ([^@\\s]+)@([^\\s。]+)。$");

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private NamespaceRepository namespaces;
    private PluginQueryService service;
    private PluginPublicUrlBuilder urls;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        namespaces = mock(NamespaceRepository.class);
        PluginDistributionSourceResolver resolver = mock(PluginDistributionSourceResolver.class);
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));
        urls = new PluginPublicUrlBuilder(BASE_URL, "/");
        service = new PluginQueryService(plugins, versions, namespaces, resolver, urls,
                mock(PluginIconStorePort.class),
                Clock.fixed(NOW, ZoneOffset.UTC),
                mock(PluginOwnerDisplayNames.class),
                new com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService(versions, new com.fasterxml.jackson.databind.ObjectMapper()),
                org.mockito.Mockito.mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class),
                new com.scb.dshhub.domain.plugin.PluginVisibilityChecker(),
                org.mockito.Mockito.mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class));
    }

    @Test
    @DisplayName("installPrompt 的两处版本逐字符相等，且等于最新 PUBLISHED 版本")
    void thePromptCarriesOneVersionTwice() {
        givenHistory(listedVersion(20L, "1.0.0", 1_700_000_100L),
                listedVersion(21L, "1.1.0", 1_700_000_200L));

        PluginQueryService.PluginDetailDTO detail = detail();

        Matcher matcher = PROMPT.matcher(detail.installPrompt());
        assertThat(matcher.matches()).as("提示句形状固定：%s", detail.installPrompt()).isTrue();
        String urlVersion = lastPathSegment(matcher.group(1));
        String commandVersion = matcher.group(3);
        assertThat(urlVersion).isEqualTo(commandVersion);
        assertThat(urlVersion).isEqualTo(detail.publishedVersion().version());
        assertThat(commandVersion).isEqualTo("1.1.0");
    }

    @Test
    @DisplayName("prompt 里的 URL 与 PluginPublicUrlBuilder 逐字符一致（前端不拼 URL）")
    void thePromptUrlComesFromTheUrlBuilder() {
        givenHistory(listedVersion(21L, "1.1.0", 1_700_000_200L));

        PluginQueryService.PluginDetailDTO detail = detail();

        assertThat(detail.installPrompt()).contains(urls.installDocUrl("team-a", "hello", "1.1.0"));
    }

    @Test
    @DisplayName("最新版本被撤下后，prompt 立刻改用剩下的 PUBLISHED 版本（不允许指向 404）")
    void thePromptFollowsTheLatestListedVersionAfterAYank() {
        PluginVersion newest = listedVersion(22L, "2.0.0", 1_700_000_300L);
        newest.yank("author-1");
        givenHistory(listedVersion(20L, "1.0.0", 1_700_000_100L),
                listedVersion(21L, "1.1.0", 1_700_000_200L), newest);

        PluginQueryService.PluginDetailDTO detail = detail();

        assertThat(detail.publishedVersion().version()).isEqualTo("1.1.0");
        assertThat(detail.installPrompt()).doesNotContain("2.0.0");
        assertThat(detail.installPrompt()).contains("@1.1.0");
    }

    @Test
    @DisplayName("版本行契约：八个白名单字段，不含 installPrompt / 安装路径 / registry 主机")
    void versionsPayloadCarriesNoInstallPath() {
        assertThat(Arrays.stream(PluginVersionResponse.class.getRecordComponents())
                .map(component -> component.getName()).toList())
                .containsExactly("id", "version", "status", "changelog", "publishedAt",
                        "totalSize", "enginesDsh", "sourceType");
    }

    @Test
    @DisplayName("versions[] 里恰有一行等于详情认定的当前版本，且它排在最前")
    void theHeadlineVersionAppearsExactlyOnceInTheHistory() {
        givenHistory(listedVersion(20L, "1.0.0", 1_700_000_100L),
                listedVersion(21L, "1.1.0", 1_700_000_200L));

        PluginQueryService.PluginDetailDTO detail = detail();
        // 版本历史已从详情响应里拆出去（与技能侧一致），由 GET /versions 单独提供。
        List<String> versions = service.listVersions("team-a", "hello", null, Map.of(),
                PageRequest.of(0, 20)).getContent().stream()
                .map(PluginVersion::getVersion)
                .toList();
        assertThat(versions).containsExactly("1.1.0", "1.0.0");
        assertThat(versions.getFirst()).isEqualTo(detail.publishedVersion().version());
    }

    // ---------------------------------------------------------------- fixtures

    private PluginQueryService.PluginDetailDTO detail() {
        return service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of());
    }

    private void givenHistory(PluginVersion... history) {
        Namespace namespace = new Namespace("team-a", "Team A", "owner-1");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        namespace.setStatus(NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 10L);
        plugin.setDisplayName("Hello plugin");
        plugin.pointToLatestVersion(20L);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(plugin));
        when(versions.findByPluginId(10L)).thenReturn(List.of(history));
        when(versions.findByPluginIdAndStatus(10L, PluginVersionStatus.PUBLISHED)).thenReturn(
                Arrays.stream(history).filter(row -> row.getStatus() == PluginVersionStatus.PUBLISHED).toList());
        // 版本三件套由 PluginLifecycleProjectionService 解析（与「我的插件」同一口径）。
        when(versions.findPublishedByPluginIdIn(List.of(10L))).thenReturn(
                Arrays.stream(history).filter(row -> row.getStatus() == PluginVersionStatus.PUBLISHED).toList());
        Arrays.stream(history).forEach(row -> when(versions.findById(row.getId())).thenReturn(Optional.of(row)));
    }

    private static PluginVersion listedVersion(Long id, String version, long publishTimestamp) {
        PluginVersion row = new PluginVersion(10L, version, PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(row, "id", id);
        promoteToPublished(row, id, publishTimestamp);
        return row;
    }

    /** A listed row must walk the real lifecycle: a PUBLISHED version always carries a verdict. */
    private static void promoteToPublished(PluginVersion version, Long reportId, long publishTimestamp) {
        int attempt = version.beginScan();
        version.attachScanReport(reportId + 100_000L, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
        version.markPublished(Instant.ofEpochSecond(publishTimestamp));
    }

    private static String lastPathSegment(String url) {
        String withoutSuffix = url.endsWith(".md") ? url.substring(0, url.length() - 3) : url;
        return withoutSuffix.substring(withoutSuffix.lastIndexOf('/') + 1);
    }
}
