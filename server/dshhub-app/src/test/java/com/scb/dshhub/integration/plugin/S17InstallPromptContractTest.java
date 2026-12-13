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
import com.scb.dshhub.dto.PluginDetailResponse;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * <b>S17：安装提示词的下发契约</b>（PRD §7.2.1、design §16 S17 修订）。
 *
 * <p>提示词已改为<b>前端组装</b>，服务端不再渲染整句，因此本测试把"两处版本逐字符一致"
 * 的断言从服务端挪到契约层面：服务端只保证<b>三项输入齐备且唯一</b>——
 * {@code packageName}、最新 {@code PUBLISHED} 版本与 {@code npmRegistry}；句中两份版本由前端用
 * 同一个 {@code coordinate} 变量派生，天然一致（见 {@code web/src/features/plugin/plugin-install-prompt.ts}）。
 *
 * <p>三条断言依次钉住：响应体不带 {@code installPrompt} 字段 → 三项输入取的是此刻最新
 * {@code PUBLISHED} 版本（撤版后立刻回退）→ {@code versions[]} 不承载任何安装路径信息
 * （否则前端就有第二种拼法）。
 */
class S17InstallPromptContractTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private NamespaceRepository namespaces;
    private PluginQueryService service;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        namespaces = mock(NamespaceRepository.class);
        PluginDistributionSourceResolver resolver = mock(PluginDistributionSourceResolver.class);
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));
        service = new PluginQueryService(plugins, versions,
                mock(com.scb.dshhub.domain.plugin.PluginFileRepository.class),
                mock(com.scb.dshhub.storage.ObjectStorageService.class),
                namespaces, resolver,
                new PluginPublicUrlBuilder("https://dshhub.example.com", "/"),
                mock(PluginIconStorePort.class),
                Clock.fixed(NOW, ZoneOffset.UTC),
                mock(PluginOwnerDisplayNames.class),
                new com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService(
                        versions, mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class),
                        mock(com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository.class),
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class),
                new com.scb.dshhub.domain.plugin.PluginVisibilityChecker(),
                mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class));
    }

    @Test
    @DisplayName("响应体不再承载 installPrompt：提示词由前端按 packageName + 版本组装")
    void theResponseCarriesNoRenderedPrompt() {
        assertThat(Arrays.stream(PluginDetailResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList())
                .doesNotContain("installPrompt")
                .contains("packageName", "publishedVersion", "npmRegistry");
    }

    @Test
    @DisplayName("两项输入齐备：packageName 与最新 PUBLISHED 版本")
    void theDetailCarriesBothPromptInputs() {
        givenHistory(listedVersion(20L, "1.0.0", 1_700_000_100L),
                listedVersion(21L, "1.1.0", 1_700_000_200L));

        PluginQueryService.PluginDetailDTO detail = detail();

        assertThat(detail.packageName()).isEqualTo("dsh-plugin-hello");
        assertThat(detail.publishedVersion().version()).isEqualTo("1.1.0");
    }

    @Test
    @DisplayName("公共插件也下发 registry：提示词命令据此拼 --registry，否则内网包装不上")
    void theDetailCarriesTheRegistryEvenForPublicPlugins() {
        givenHistory(listedVersion(20L, "1.0.0", 1_700_000_100L));

        PluginQueryService.PluginDetailDTO detail = detail();

        // 完全公开 ≠ 公网 npm：包在内网源，命令不带 --registry 会装到公网同名包或直接 404。
        assertThat(detail.visibility()).isEqualTo("PUBLIC");
        assertThat(detail.npmRegistry()).isEqualTo("https://registry.npmjs.org");
    }

    @Test
    @DisplayName("最新版本被撤下后，输入立刻改用剩下的 PUBLISHED 版本（不允许指向已撤版本）")
    void thePromptInputsFollowTheLatestListedVersionAfterAYank() {
        PluginVersion newest = listedVersion(22L, "2.0.0", 1_700_000_300L);
        newest.yank("author-1", "yanked in test", NOW);
        givenHistory(listedVersion(20L, "1.0.0", 1_700_000_100L),
                listedVersion(21L, "1.1.0", 1_700_000_200L), newest);

        PluginQueryService.PluginDetailDTO detail = detail();

        assertThat(detail.publishedVersion().version()).isEqualTo("1.1.0");
    }

    @Test
    @DisplayName("版本行契约：八个白名单字段，不含安装提示词 / 安装路径 / registry 主机")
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
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.markPublished(Instant.ofEpochSecond(publishTimestamp));
    }
}
