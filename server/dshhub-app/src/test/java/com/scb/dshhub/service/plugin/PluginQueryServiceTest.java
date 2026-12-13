package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.index.IconAsset;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.PluginVisibilityChecker;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.service.plugin.PluginQueryService.PluginDetailDTO;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 详情 / 版本列表 / 安装目标的查询口径（design §7.2.1、§4.5）。
 *
 * <p>三组断言各自对应一条"改错了事故无法回滚"的硬约束：
 * <ul>
 *   <li>403 与 404 <b>不合并</b>，而 {@code /dsh/*} 侧一律 404（S24）；</li>
 *   <li>安装提示词由前端组装，服务端只下发 {@code packageName} 与最新 {@code PUBLISHED} 版本（S17）；</li>
 *   <li>分发来源只有一个判定入口，且 {@code Unavailable} 时<b>不猜</b>（返回空 → 404 / 不入索引）。</li>
 * </ul>
 */
class PluginQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");
    private static final String BASE_URL = "https://dshhub.example.com";

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private com.scb.dshhub.domain.plugin.PluginFileRepository pluginFiles;
    private com.scb.dshhub.storage.ObjectStorageService objectStorage;
    private NamespaceRepository namespaces;
    private PluginDistributionSourceResolver resolver;
    private PluginIconStorePort iconStore;
    private PluginOwnerDisplayNames ownerDisplayNames;
    private ReviewTaskRepository reviewTasks;
    private com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy ownerAccess;
    private PluginQueryService service;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        namespaces = mock(NamespaceRepository.class);
        resolver = mock(PluginDistributionSourceResolver.class);
        iconStore = mock(PluginIconStorePort.class);
        ownerDisplayNames = mock(PluginOwnerDisplayNames.class);
        reviewTasks = mock(ReviewTaskRepository.class);
        ownerAccess = mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class);
        pluginFiles = mock(com.scb.dshhub.domain.plugin.PluginFileRepository.class);
        objectStorage = mock(com.scb.dshhub.storage.ObjectStorageService.class);
        service = new PluginQueryService(plugins, versions, pluginFiles, objectStorage,
                namespaces, resolver,
                new PluginPublicUrlBuilder(BASE_URL, "/"),
                iconStore, Clock.fixed(NOW, ZoneOffset.UTC),
                ownerDisplayNames, new PluginLifecycleProjectionService(versions,
                        mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class),
                        mock(com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository.class),
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                reviewTasks, new PluginVisibilityChecker(), ownerAccess);
    }

    @Test
    @DisplayName("空间不存在 → 404")
    void detailIsNotFoundWhenTheNamespaceIsMissing() {
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of()))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    @DisplayName("未上架（PENDING）的插件 → 404")
    void detailIsNotFoundWhenThePluginIsNotListed() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin draft = plugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(draft));

        assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of()))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    @DisplayName("空间冻结不影响插件可见性：插件没有「空间是否公开」这一维")
    void detailIgnoresNamespaceStatusForVisibility() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.FROZEN);

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of());

        assertThat(detail.visibility()).isEqualTo("PUBLIC");
        assertThat(detail.packageName()).isEqualTo("dsh-plugin-hello");
        assertThat(detail.publishedVersion().version()).isEqualTo("1.1.0");
        // 安装文档与详情同一口径：匿名打得开详情，就打得开安装文档。
        assertThat(service.findInstallTarget("team-a", "hello", null).isPresent()).isTrue();
    }

    @Test
    @DisplayName("公开空间 + NAMESPACE_ONLY + 匿名 → 403")
    void detailIsForbiddenForNamespaceOnlyPlugins() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin listed = listedPlugin(10L, 1L, "hello", PluginVisibility.NAMESPACE_ONLY);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(listed));

        assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of()))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    @DisplayName("可见范围只由 visibility 一个字段表达（与技能侧同口径）")
    void detailCarriesVisibilityOnly() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        PluginDetailDTO response = service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of());

        assertThat(response.visibility()).isEqualTo("PUBLIC");
        // 插件没有「空间是否公开」这一维：不另发空间公开性，也不发由它派生的状态 / 说明文案。
        assertThat(java.util.Arrays.stream(PluginDetailDTO.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName))
                .doesNotContain("namespaceIsPublic", "statusKey", "noticeKey");
    }

    @Test
    @DisplayName("版本正文单独取：按版本定位 plugin_file 再读冻结对象；没有 README 时为空")
    void fileComesFromTheRequestedVersionArtifact() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        PluginVersion target = versions.findByPluginId(10L).stream()
                .filter(row -> "1.1.0".equals(row.getVersion()))
                .findFirst()
                .orElseThrow();

        // 没有成员文件时不为正文编内容：前端回落到「无 README」空态，而不是拿 summary 顶替。
        when(pluginFiles.findByVersionId(target.getId())).thenReturn(List.of());
        assertThat(service.readPluginFile("team-a", "hello", "1.1.0", "README.md",
                null, Map.of(), Set.of())).isEmpty();

        // 正文按请求的版本取（与技能侧 /versions/{v}/file 同一语义），取的是该文件的冻结对象。
        com.scb.dshhub.domain.plugin.PluginFile readme = new com.scb.dshhub.domain.plugin.PluginFile(
                target.getId(), "README.md", 18L, "text/markdown", "sha256", "plugin-files/readme");
        when(pluginFiles.findByVersionId(target.getId())).thenReturn(List.of(readme));
        when(objectStorage.exists("plugin-files/readme")).thenReturn(true);
        when(objectStorage.getObject("plugin-files/readme"))
                .thenReturn(new java.io.ByteArrayInputStream("# Hello\n\n使用方法".getBytes(
                        java.nio.charset.StandardCharsets.UTF_8)));

        assertThat(service.readPluginFile("team-a", "hello", "1.1.0", "README.md",
                null, Map.of(), Set.of())).contains("# Hello\n\n使用方法");
        // path 只认包根 README 候选名：其余路径按「文件不存在」回 404，不假装能读任意文件。
        assertThatThrownBy(() -> service.readPluginFile("team-a", "hello", "1.1.0", "package.json",
                null, Map.of(), Set.of())).isInstanceOf(DomainNotFoundException.class);
        // 行在、对象没了同样当「文件不存在」，与技能侧 findFile 同口径。
        when(objectStorage.exists("plugin-files/readme")).thenReturn(false);
        assertThatThrownBy(() -> service.readPluginFile("team-a", "hello", "1.1.0", "README.md",
                null, Map.of(), Set.of())).isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void presentationComesFromTheRequestedVersionOverrides() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        versions.findByPluginId(10L).stream().filter(row -> "1.1.0".equals(row.getVersion()))
                .forEach(row -> row.setSourcePayload(Map.of("presentation", Map.of("shortDescription", "Custom summary", "overview", "# Custom"))));
        var result = service.readPluginPresentation("team-a", "hello", "1.1.0", null, Map.of(), Set.of());
        assertThat(result.shortDescription()).isEqualTo("Custom summary");
        assertThat(result.overview()).isEqualTo("# Custom");
    }

    @Test
    @DisplayName("没有自定义覆盖的版本回空值，不拿当前包内容或 README 顶替")
    void presentationDoesNotFallBackToPackageContent() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        // 这个版本没有 README 快照、也没有 presentation：两个字段都必须为空。
        var result = service.readPluginPresentation("team-a", "hello", "1.1.0", null, Map.of(), Set.of());
        assertThat(result.shortDescription()).isNull();
        assertThat(result.overview()).isNull();
    }

    @Test
    void detailOverviewUsesFrozenOverrideThenPackageMetadataWithoutReadme() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        PluginVersion row = versions.findByPluginId(10L).stream()
                .filter(version -> "1.1.0".equals(version.getVersion())).findFirst().orElseThrow();
        var metadata = new com.scb.dshhub.domain.plugin.metadata.PluginMetadata(
                "hello", "summary", "1.1.0", "# README", Map.of("dsh", Map.of("overview", "# Package")));
        row.setParsedMetadataJson(com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson.toJson(metadata));
        assertThat(service.readPluginDetailOverview("team-a", "hello", "1.1.0", null, Map.of(), Set.of()).overview())
                .isEqualTo("# Package");

        row.setParsedMetadataJson(com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson.toJson(
                metadata.withPresentation(null, "# Custom", null)));
        assertThat(service.readPluginDetailOverview("team-a", "hello", "1.1.0", null, Map.of(), Set.of()).overview())
                .isEqualTo("# Custom");
    }

    @Test
    @DisplayName("未上架版本只对能管理的人可读；看不到详情的人也拿不到正文")
    void fileReusesTheDetailAccessGates() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin listed = listedPlugin(10L, 1L, "hello", PluginVisibility.NAMESPACE_ONLY);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(listed));

        assertThatThrownBy(() -> service.readPluginFile("team-a", "hello", "1.1.0", "README.md",
                null, Map.of(), Set.of()))
                .isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> service.readPluginPresentation("team-a", "hello", "1.1.0", null, Map.of(), Set.of()))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    @DisplayName("作者身份与技能侧同口径：下发 ownerId + ownerDisplayName，不再预先渲染 author 文案")
    void detailCarriesOwnerIdentityInsteadOfARenderedAuthor() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        when(ownerDisplayNames.resolveOne("author-1")).thenReturn("Alice");

        PluginDetailDTO response = service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of());

        assertThat(response.ownerId()).isEqualTo("author-1");
        assertThat(response.ownerDisplayName()).isEqualTo("Alice");
    }

    @Test
    @DisplayName("详情只下发组装提示词所需的两项事实：packageName + 最新 PUBLISHED 版本")
    void detailCarriesOnlyTheInputsForTheFrontendPrompt() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        PluginDetailDTO response = service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of());

        assertThat(response.publishedVersion().version()).isEqualTo("1.1.0");
        assertThat(response.packageName()).isEqualTo("dsh-plugin-hello");
        // 提示词整句不再由服务端渲染：DTO 上没有承载它的字段（编译期即约束）。
        assertThat(Arrays.stream(PluginDetailDTO.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList())
                .doesNotContain("installPrompt");
    }

    @Test
    @DisplayName("非管理者只看到 PUBLISHED：撤版版本不可见（与技能侧同口径）")
    void versionsHideNonPublishedRowsFromNonManagers() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        List<PluginVersion> versions = service.listVersions("team-a", "hello",
                null, Map.of(), PageRequest.of(0, 20)).getContent();

        assertThat(versions).extracting(PluginVersion::getVersion).containsExactly("1.1.0", "1.0.0");
        assertThat(versions).extracting(PluginVersion::getStatus)
                .containsOnly(PluginVersionStatus.PUBLISHED);
        assertThat(versions.getFirst().getEnginesDsh()).isEqualTo(">=1.0.0");
        assertThat(service.versionSourceTypes(versions).get(versions.getFirst().getId())).isEqualTo("npm");
    }

    @Test
    @DisplayName("管理者看到全部状态：按 lifecycleListPriority 排序，草稿与撤版在最后")
    void managersSeeEveryStatusOrderedByLifecyclePriority() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        PluginVersion pending = pendingVersion(40L, 10L, "1.2.0", PluginVersionStatus.PENDING_REVIEW);
        PluginVersion draft = pendingVersion(41L, 10L, "1.3.0", PluginVersionStatus.DRAFT);
        when(versions.findByPluginId(10L)).thenReturn(List.of(
                latestVersion(), listedVersion(20L, 10L, "1.0.0", 1_700_000_100L), yankedVersion(),
                pending, draft));

        List<PluginVersion> visible = service.listVersions("team-a", "hello",
                "author-1", Map.of(), PageRequest.of(0, 20)).getContent();

        assertThat(visible).extracting(PluginVersion::getVersion)
                .containsExactly("1.1.0", "1.0.0", "1.2.0", "0.9.0", "1.3.0");
        // 只有已上架行判定来源：在途 / 草稿 / 撤版都没有可安装制品。
        Map<Long, String> sourceTypes = service.versionSourceTypes(visible);
        assertThat(visible).extracting(version -> sourceTypes.get(version.getId()))
                .containsExactly("npm", "npm", null, null, null);
    }

    @Test
    @DisplayName("版本说明原样透出；未填写为 null（与技能侧 SkillVersion#getChangelog 同义）")
    void changelogIsPassedThroughVerbatim() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        PluginVersion annotated = latestVersion();
        annotated.setChangelog("修复安装脚本\n- 兼容 dsh 1.2");
        when(versions.findByPluginId(10L)).thenReturn(List.of(annotated));

        List<PluginVersion> visible = service.listVersions("team-a", "hello",
                "author-1", Map.of(), PageRequest.of(0, 20)).getContent();

        assertThat(visible.getFirst().getChangelog()).isEqualTo("修复安装脚本\n- 兼容 dsh 1.2");
    }

    @Test
    @DisplayName("S26 ②：版本行来源只有 npm / git，不含 registry 域名或仓库主机")
    void versionRowsExposeNoRegistryHost() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        List<PluginVersion> versions = service.listVersions("team-a", "hello",
                "author-1", Map.of(), PageRequest.of(0, 20)).getContent();

        assertThat(service.versionSourceTypes(versions).values())
                .allMatch(value -> "npm".equals(value) || "git".equals(value));
    }

    @Test
    @DisplayName("详情不再内联版本历史：版本列表只由 GET /{namespace}/{slug}/versions 提供（与技能侧一致）")
    void detailDoesNotInlineVersionHistory() {
        assertThat(java.util.Arrays.stream(PluginDetailResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName))
                .doesNotContain("versions")
                .contains("ownerId", "ownerDisplayName", "webUrl", "headlineVersion");
    }

    @Test
    @DisplayName("详情字段顺序与技能侧逐位对齐：共同字段同名同序，插件独有字段不穿插")
    void detailFieldsFollowTheSkillOrder() {
        List<String> pluginFields = java.util.Arrays.stream(PluginDetailResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        List<String> skillFields = java.util.Arrays.stream(com.scb.dshhub.dto.SkillDetailResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();

        // 共同字段在插件侧的出现次序，必须与技能侧一致（独有字段被过滤掉后逐位相等）。
        List<String> common = pluginFields.stream().filter(skillFields::contains).toList();
        assertThat(common).isEqualTo(skillFields.stream().filter(common::contains).toList());
    }

    @Test
    @DisplayName("安装目标：版本为空取最新 PUBLISHED（旧路径别名，直接 200 不重定向）")
    void installTargetFallsBackToTheLatestListedVersion() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        PluginQueryService.InstallTarget target =
                service.findInstallTarget("team-a", "hello", null).orElseThrow();

        assertThat(target.version().getVersion()).isEqualTo("1.1.0");
        assertThat(target.namespaceSlug()).isEqualTo("team-a");
        assertThat(target.source().isNpm()).isTrue();
    }

    @Test
    @DisplayName("安装目标：精确 YANKED 版本 → 404，且不回落最新版")
    void installTargetIsNotFoundForAYankedVersion() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        assertThat(service.findInstallTarget("team-a", "hello", "0.9.0")).isEmpty();
    }

    @Test
    @DisplayName("/dsh/* 侧受限范围一律 404（与详情页 403 是两套语义）")
    void installTargetIsNotFoundInsteadOfForbiddenForRestrictedPlugins() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin listed = listedPlugin(10L, 1L, "hello", PluginVisibility.NAMESPACE_ONLY);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(listed));

        // 受限范围在 /dsh/* 侧只有「不存在」一态，没有对应的 403 分支。
        assertThat(service.findInstallTarget("team-a", "hello", "1.0.0")).isEmpty();
    }

    @Test
    @DisplayName("来源 Unavailable → 安装目标 404（绝不猜一个来源）")
    void installTargetIsNotFoundWhenTheSourceIsUnavailable() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Unavailable("NPM_UNREACHABLE"));

        assertThat(service.findInstallTarget("team-a", "hello", "1.0.0")).isEmpty();
    }

    @Test
    @DisplayName("来源判定：npm 成功 → npm 来源；60s 内同一 name@version 只探测一次")
    void resolveSourceMemoizesForSixtySeconds() {
        PluginVersion version = listedVersion(1L, 1L, "1.0.0", 1_700_000_000L);
        when(resolver.resolve(eq("dsh-plugin-hello"), eq(version), any(ProbeContext.class)))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));

        assertThat(service.resolveSource("dsh-plugin-hello", version)).isPresent();
        assertThat(service.resolveSource("dsh-plugin-hello", version).orElseThrow().type())
                .isEqualTo("npm");

        verify(resolver, times(1)).resolve(eq("dsh-plugin-hello"), eq(version), any(ProbeContext.class));
    }

    @Test
    @DisplayName("来源判定：Unavailable 不进缓存（下一次仍会重新探测）")
    void resolveSourceDoesNotCacheUnavailableResults() {
        PluginVersion version = listedVersion(1L, 1L, "1.0.0", 1_700_000_000L);
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Unavailable("BUDGET_EXHAUSTED"));

        assertThat(service.resolveSource("dsh-plugin-hello", version)).isEmpty();
        assertThat(service.resolveSource("dsh-plugin-hello", version)).isEmpty();

        verify(resolver, times(2)).resolve(anyString(), any(), any());
    }

    @Test
    @DisplayName("图标：对象不存在时返回 null，让前端用首字母占位（不是 500）")
    void avatarUrlIsNullWhenTheObjectIsMissing() {
        when(iconStore.find("dsh/icons/0123456789abcdef.png")).thenReturn(Optional.empty());

        assertThat(service.avatarUrl("dsh/icons/0123456789abcdef.png")).isNull();
        assertThat(service.avatarUrl(null)).isNull();
    }

    @Test
    @DisplayName("图标：对象存在时返回绝对 URL")
    void avatarUrlIsAbsoluteWhenTheObjectExists() {
        when(iconStore.find("dsh/icons/0123456789abcdef.png")).thenReturn(
                Optional.of(new IconAsset("dsh/icons/0123456789abcdef.png", new byte[] {1}, "image/png")));

        assertThat(service.avatarUrl("dsh/icons/0123456789abcdef.png"))
                .isEqualTo(BASE_URL + "/dsh/icons/0123456789abcdef.png");
    }

    @Test
    @DisplayName("没有任何已上架版本时照常返回详情（与技能侧同口径）：没有 headline，也没有安装信息")
    void detailStaysAvailableWhenEveryVersionIsYanked() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin listed = listedPlugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(listed));
        when(versions.findPublishedByPluginIdIn(List.of(10L))).thenReturn(List.of());
        when(versions.findByPluginId(10L)).thenReturn(List.of(yankedVersion()));

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of());

        assertThat(detail.resolutionMode()).isEqualTo("NONE");
        assertThat(detail.headlineVersion()).isNull();
        assertThat(detail.publishedVersion()).isNull();
        assertThat(detail.manualInstallCommand()).isNull();
    }

    @Test
    @DisplayName("非上架历史状态（PUBLISHING 等）不出现在 versions[] 里")
    void versionsSkipStatesThatNeverWentPublic() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin listed = listedPlugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(listed));
        PluginVersion publishing = new PluginVersion(10L, "2.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(publishing, "id", 30L);
        when(versions.findByPluginId(10L)).thenReturn(List.of(listedVersion(20L, 10L, "1.0.0", 1_700_000_000L),
                publishing));
        // 非管理者走仓储层的状态过滤（与技能侧 findBySkillIdAndStatus 同一写法）。
        when(versions.findByPluginIdAndStatus(10L, PluginVersionStatus.PUBLISHED))
                .thenReturn(List.of(listedVersion(20L, 10L, "1.0.0", 1_700_000_000L)));
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));

        List<PluginVersion> visible = service.listVersions("team-a", "hello",
                null, Map.of(), PageRequest.of(0, 20)).getContent();

        assertThat(visible).extracting(PluginVersion::getVersion).containsExactly("1.0.0");
    }

    @ParameterizedTest
    @EnumSource(value = PluginVisibility.class, names = {"PUBLIC", "PRIVATE"})
    @DisplayName("T14 验收 9：Git 提交来源仍展示溯源 commit，但安装命令按 npm 分发渲染")
    void gitDetailKeepsProvenanceWhileTheInstallCommandIsNpm(PluginVisibility visibility) {
        String gitUrl = "ssh://git@git.corp.example/team/dsh-plugin.git";
        String commit = "0123456789abcdef0123456789abcdef01234567";
        PluginVersion gitVersion = new PluginVersion(10L, "2.0.0", PluginSourceType.GIT,
                PluginSubmitSource.GIT, "author-1");
        ReflectionTestUtils.setField(gitVersion, "id", 21L);
        gitVersion.setGitUrl(gitUrl);
        gitVersion.setGitCommit(commit);
        gitVersion.setGitResolvedAt(NOW);
        completeScan(gitVersion, 1L);
        gitVersion.markPublished(Instant.ofEpochSecond(1_700_000_200L));

        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(plugins.findByNamespaceIdAndSlug(1L, "hello"))
                .thenReturn(Optional.of(listedPlugin(10L, 1L, "hello", visibility)));
        when(versions.findByPluginId(10L)).thenReturn(List.of(gitVersion));
        when(versions.findPublishedByPluginIdIn(List.of(10L))).thenReturn(List.of(gitVersion));
        when(versions.findById(21L)).thenReturn(Optional.of(gitVersion));
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "hello", "2.0.0"));

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello",
                "author-1", Map.of(), Set.of());

        // 溯源信息保留："怎么传上来的"仍要展示（设计：详情页继续显示仓库与提交号）。
        assertThat(detail.gitUrl()).isEqualTo(gitUrl);
        assertThat(detail.gitCommit()).isEqualTo(commit);
        assertThat(detail.publishedVersion().version()).isEqualTo("2.0.0");
        // 但"能装什么"只剩 npm：手工命令不再出现 git+ 说明符，也就没有用户侧凭据问题。
        assertThat(detail.npmRegistry()).isEqualTo("https://registry.npmjs.org");
        assertThat(detail.manualInstallCommand()).isEqualTo(visibility == PluginVisibility.PUBLIC ? null
                : "dsh plugin --profile <profile> add dsh-plugin-hello@2.0.0");
    }

    @Test
    @DisplayName("T14 验收 9：npm 来源详情不下发 Git 溯源字段")
    void npmDetailDoesNotExposeGitFields() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello",
                null, Map.of(), Set.of());

        assertThat(detail.gitUrl()).isNull();
        assertThat(detail.gitCommit()).isNull();
    }

    // ---------------------------------------------------------------- fixtures

    /** 一次调用方身份：与 {@code PluginQueryService} 的三个身份参数一一对应。 */
    private record Caller(String userId, Map<Long, NamespaceRole> roles, Set<String> platformRoles) {
    }

    static Stream<Arguments> visibilityMatrix() {
        return Stream.of(
                Arguments.of(PluginVisibility.PUBLIC,
                        List.of(true, true, true, true, true, true), true),
                Arguments.of(PluginVisibility.NAMESPACE_ONLY,
                        List.of(false, false, true, true, true, true), false),
                Arguments.of(PluginVisibility.PRIVATE,
                        List.of(false, false, false, true, true, true), false));
    }

    @ParameterizedTest
    @MethodSource("visibilityMatrix")
    void detailAndAnonymousInstallationFollowVisibilityTable(
            PluginVisibility visibility, List<Boolean> canView, boolean inPublicIndex) {
        givenVisiblePlugin(visibility, NamespaceStatus.ACTIVE);
        // 调用方身份与技能侧同形：userId + namespaceId → role + platformRoles。
        var callers = List.of(
                new Caller(null, Map.of(), Set.of()),
                new Caller("outsider", Map.of(), Set.of()),
                new Caller("member", Map.of(1L, NamespaceRole.MEMBER), Set.of()),
                new Caller("author-1", Map.of(), Set.of()),
                new Caller("admin", Map.of(1L, NamespaceRole.ADMIN), Set.of()),
                new Caller("platform", Map.of(), Set.of("SUPER_ADMIN")));
        for (int i = 0; i < callers.size(); i++) {
            var caller = callers.get(i);
            if (canView.get(i)) {
                PluginDetailDTO detail =
                        service.getPluginDetail("team-a", "hello", caller.userId(), caller.roles(), caller.platformRoles());
                assertThat(detail.manualInstallCommand() == null).isEqualTo(inPublicIndex);
                // registry 与可见性无关：公共插件也要下发，前端拼提示词命令时带 --registry。
                assertThat(detail.npmRegistry()).isEqualTo("https://registry.npmjs.org");
            } else {
                // 看不到就是 403 异常：不再由调用方读 denial 再翻译成状态码。
                assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello",
                        caller.userId(), caller.roles(), caller.platformRoles()))
                        .isInstanceOf(DomainForbiddenException.class);
            }
        }
        var install = service.findInstallTarget("team-a", "hello", null);
        if (inPublicIndex) {
            assertThat(install).isPresent();
        } else {
            assertThat(install).isEmpty();
        }
    }

    @Test
    @DisplayName("未上架插件：作者本人拿到 OWNER_PREVIEW 详情，且不带任何安装信息")
    void ownerSeesOwnUnpublishedPluginThroughOwnerPreview() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin draft = plugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(draft));
        PluginVersion pending = pendingVersion(30L, 10L, "0.1.0", PluginVersionStatus.PENDING_REVIEW);
        when(versions.findByPluginId(10L)).thenReturn(List.of(pending));
        when(versions.findById(30L)).thenReturn(Optional.of(pending));

        PluginDetailDTO detail =
                service.getPluginDetail("team-a", "hello", "author-1", Map.of(), Set.of());

        assertThat(detail.resolutionMode()).isEqualTo("OWNER_PREVIEW");
        assertThat(detail.ownerPreviewVersion().version()).isEqualTo("0.1.0");
        assertThat(detail.ownerPreviewVersion().status()).isEqualTo("PENDING_REVIEW");
        // 草稿口径下 headline 就是这份草稿（页面只读 headlineVersion 决定展示哪一版）。
        assertThat(detail.headlineVersion()).isEqualTo(detail.ownerPreviewVersion());
        assertThat(detail.publishedVersion()).isNull();
        // 未驳回就没有审核意见，页面不渲染反馈块。
        assertThat(detail.ownerPreviewReviewComment()).isNull();
        // 未上架没有可安装制品：这一项必须为空，前端才不会拼出装不上的命令。
        assertThat(detail.publishedVersion()).isNull();
        assertThat(detail.manualInstallCommand()).isNull();
        // 草稿态不套用"已上架 / 仅命名空间 / 私有"这套判定表，状态由页面按 resolutionMode 自己渲染。
        // 投影里没有 labels / webUrl：两者由控制器装配（与技能侧同一分工），id 是控制器取标签的依据。
        assertThat(detail.id()).isEqualTo(10L);
        assertThat(detail.canManageLifecycle()).isTrue();
    }

    @Test
    @DisplayName("作者预览被审核驳回：详情带上审核原文（与技能侧 ownerPreviewReviewComment 同源）")
    void ownerPreviewCarriesTheReviewersRejectionComment() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin draft = plugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(draft));
        PluginVersion rejected = pendingVersion(31L, 10L, "0.1.1", PluginVersionStatus.REJECTED);
        when(versions.findByPluginId(10L)).thenReturn(List.of(rejected));
        when(versions.findById(31L)).thenReturn(Optional.of(rejected));
        when(reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                ReviewSubjectType.PLUGIN_VERSION, 31L, ReviewTaskStatus.REJECTED))
                .thenReturn(Optional.of(rejectedReviewTask("README 缺少安装说明")));

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello", "author-1", Map.of(), Set.of());

        assertThat(detail.ownerPreviewVersion().status()).isEqualTo("REJECTED");
        assertThat(detail.ownerPreviewReviewComment()).isEqualTo("README 缺少安装说明");
    }

    @Test
    @DisplayName("作者已不在该 TEAM 空间：详情标只读，管理权一并扣掉（与技能侧 ownerReadOnly 同口径）")
    void ownerReadOnlyDropsLifecycleManagement() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        when(ownerAccess.isReadOnly(any(), eq("author-1"), any())).thenReturn(true);

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello", "author-1", Map.of(), Set.of());

        assertThat(detail.ownerReadOnly()).isTrue();
        assertThat(detail.canManageLifecycle()).isFalse();
        // 只读只收写权：查看与安装照常，页面据此只显示提示条、不显示管理入口。
        assertThat(detail.publishedVersion()).isNotNull();
        assertThat(detail.packageName()).isEqualTo("dsh-plugin-hello");
    }

    @Test
    @DisplayName("从未上架的插件：非作者一律 404，空间管理员也不例外（与技能侧 latestVersionId == null 的闸门同义）")
    void nonOwnerNeverSeesAnUnpublishedPlugin() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin draft = plugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(draft));

        assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello",
                "stranger", Map.of(), Set.of()))
                .isInstanceOf(DomainNotFoundException.class);
        assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello",
                "admin-1", Map.of(1L, NamespaceRole.ADMIN), Set.of()))
                .isInstanceOf(DomainNotFoundException.class);
        assertThatThrownBy(() -> service.getPluginDetail("team-a", "hello", null, Map.of(), Set.of()))
                .isInstanceOf(DomainNotFoundException.class);
        // 非作者连版本表都不该查：一次查询都没有，才谈得上"不泄漏"。
        verify(versions, never()).findByPluginId(10L);
    }

    @Test
    @DisplayName("已上架插件：口径仍是 PUBLISHED，没有人能拿到在途版本（这份插件没有在途版本）")
    void publishedDetailStaysOnThePublishedResolution() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello",
                "author-1", Map.of(), Set.of());

        assertThat(detail.resolutionMode()).isEqualTo("PUBLISHED");
        // 这组夹具里没有比 1.1.0 更新的版本行，所以管理者也拿不到预览。
        assertThat(detail.ownerPreviewVersion()).isNull();
        assertThat(detail.headlineVersion()).isEqualTo(detail.publishedVersion());
        assertThat(detail.publishedVersion().version()).isEqualTo("1.1.0");
    }

    @Test
    @DisplayName("已上架 + 更新的在途版本：作者与空间管理员都随详情拿到 ownerPreviewVersion（与技能侧同口径）")
    void publishedDetailCarriesThePendingVersionForManagers() {
        givenVisiblePlugin(PluginVisibility.PUBLIC, NamespaceStatus.ACTIVE);
        PluginVersion pending = pendingVersion(40L, 10L, "1.2.0", PluginVersionStatus.PENDING_REVIEW);
        List<PluginVersion> rows = List.of(latestVersion(),
                listedVersion(20L, 10L, "1.0.0", 1_700_000_100L), yankedVersion(), pending);
        when(versions.findByPluginId(10L)).thenReturn(rows);
        when(versions.findById(40L)).thenReturn(Optional.of(pending));

        PluginDetailDTO author = service.getPluginDetail("team-a", "hello", "author-1", Map.of(), Set.of());
        PluginDetailDTO namespaceAdmin = service.getPluginDetail("team-a", "hello",
                "ns-admin", Map.of(1L, NamespaceRole.ADMIN), Set.of());
        PluginDetailDTO namespaceOwner = service.getPluginDetail("team-a", "hello",
                "ns-owner", Map.of(1L, NamespaceRole.OWNER), Set.of());
        PluginDetailDTO member = service.getPluginDetail("team-a", "hello",
                "member", Map.of(1L, NamespaceRole.MEMBER), Set.of());
        PluginDetailDTO stranger = service.getPluginDetail("team-a", "hello", "stranger", Map.of(), Set.of());

        for (PluginDetailDTO manager : List.of(author, namespaceAdmin, namespaceOwner)) {
            // headline / 安装信息仍指向已上架版本，在途版本只作为附加上下文。
            assertThat(manager.resolutionMode()).isEqualTo("PUBLISHED");
            assertThat(manager.headlineVersion().version()).isEqualTo("1.1.0");
            assertThat(manager.publishedVersion().version()).isEqualTo("1.1.0");
            assertThat(manager.ownerPreviewVersion().version()).isEqualTo("1.2.0");
        }
        // 非管理者看不到在途版本：公开口径的字节不因"你恰好是成员"而多一份草稿。
        for (PluginDetailDTO other : List.of(member, stranger)) {
            assertThat(other.ownerPreviewVersion()).isNull();
        }
    }

    @Test
    @DisplayName("未上架插件：没有任何版本行时照常返回详情（与技能侧同口径），只是没有版本可展示")
    void ownerPreviewWithoutAVersionRowStillReturnsDetail() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin draft = plugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(draft));
        when(versions.findPublishedByPluginIdIn(List.of(10L))).thenReturn(List.of());
        when(versions.findByPluginId(10L)).thenReturn(List.of());

        PluginDetailDTO detail = service.getPluginDetail("team-a", "hello", "author-1", Map.of(), Set.of());

        assertThat(detail.resolutionMode()).isEqualTo("NONE");
        assertThat(detail.headlineVersion()).isNull();
        assertThat(detail.publishedVersion()).isNull();
    }

    @Test
    @DisplayName("从未上架的插件：作者能列出自己的版本，其他人 404（与技能侧同口径）")
    void authorCanListVersionsBeforeThePluginIsEverListed() {
        Namespace namespace = namespace(1L, "team-a", "Team A", NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin draft = plugin(10L, 1L, "hello", PluginVisibility.PUBLIC);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(draft));
        when(versions.findByPluginId(10L))
                .thenReturn(List.of(pendingVersion(30L, 10L, "0.1.0", PluginVersionStatus.SCANNING)));

        assertThat(service.listVersions("team-a", "hello", "author-1", Map.of(),
                PageRequest.of(0, 20)).getContent())
                .extracting(PluginVersion::getVersion).containsExactly("0.1.0");
        assertThatThrownBy(() -> service.listVersions("team-a", "hello", "stranger", Map.of(),
                PageRequest.of(0, 20)))
                .isInstanceOf(DomainNotFoundException.class);
    }

    private static PluginVersion pendingVersion(Long id, Long pluginId, String version,
                                                PluginVersionStatus status) {
        PluginVersion row = new PluginVersion(pluginId, version, PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author-1");
        ReflectionTestUtils.setField(row, "id", id);
        ReflectionTestUtils.setField(row, "status", status);
        return row;
    }

    private void givenVisiblePlugin(PluginVisibility visibility, NamespaceStatus namespaceStatus) {
        Namespace namespace = namespace(1L, "team-a", "Team A", namespaceStatus);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        Plugin plugin = listedPlugin(10L, 1L, "hello", visibility);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(plugin));
        when(plugins.findById(10L)).thenReturn(Optional.of(plugin));
        List<PluginVersion> rows = List.of(
                latestVersion(), listedVersion(20L, 10L, "1.0.0", 1_700_000_100L), yankedVersion());
        when(versions.findByPluginId(10L)).thenReturn(rows);
        when(versions.findByPluginIdAndStatus(10L, PluginVersionStatus.PUBLISHED)).thenReturn(rows.stream()
                .filter(row -> row.getStatus() == PluginVersionStatus.PUBLISHED)
                .toList());
        // 详情 / 版本三件套由 PluginLifecycleProjectionService 解析：仓储侧同一份版本行。
        when(versions.findPublishedByPluginIdIn(List.of(10L))).thenReturn(rows.stream()
                .filter(row -> row.getStatus() == PluginVersionStatus.PUBLISHED)
                .toList());
        rows.forEach(row -> when(versions.findById(row.getId())).thenReturn(Optional.of(row)));
        // 文件正文按 (pluginId, version) 定位版本行，与 GET /versions/{v}/file 的取数方式一致。
        rows.forEach(row -> when(versions.findByPluginIdAndVersion(10L, row.getVersion()))
                .thenReturn(Optional.of(row)));
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));
        when(iconStore.find(anyString())).thenReturn(Optional.empty());
    }

    private static Namespace namespace(Long id, String slug, String displayName, NamespaceStatus status) {
        Namespace namespace = new Namespace(slug, displayName, "owner-1");
        ReflectionTestUtils.setField(namespace, "id", id);
        namespace.setStatus(status);
        return namespace;
    }

    private static Plugin plugin(Long id, Long namespaceId, String slug, PluginVisibility visibility) {
        Plugin plugin = new Plugin(namespaceId, slug, "dsh-plugin-" + slug, "author-1", visibility);
        ReflectionTestUtils.setField(plugin, "id", id);
        plugin.setDisplayName("你好插件");
        plugin.setSummary("中文简介");
        return plugin;
    }

    private static Plugin listedPlugin(Long id, Long namespaceId, String slug, PluginVisibility visibility) {
        Plugin plugin = plugin(id, namespaceId, slug, visibility);
        plugin.pointToLatestVersion(20L);
        return plugin;
    }

    private static PluginVersion listedVersion(Long id, Long pluginId, String version, long publishTimestamp) {
        PluginVersion row = new PluginVersion(pluginId, version, PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(row, "id", id);
        completeScan(row, id + 100);
        row.markPublished(Instant.ofEpochSecond(publishTimestamp));
        return row;
    }

    /** 最新 PUBLISHED 版本（带 {@code enginesDsh}，用于断言 versions[] 的字段透出）。 */
    private static PluginVersion latestVersion() {
        PluginVersion row = listedVersion(21L, 10L, "1.1.0", 1_700_000_200L);
        row.setEnginesDsh(">=1.0.0");
        return row;
    }

    private static PluginVersion yankedVersion() {        PluginVersion row = new PluginVersion(10L, "0.9.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(row, "id", 19L);
        completeScan(row, 119L);
        row.markPublished(Instant.ofEpochSecond(1_700_000_000L));
        row.yank("author-1", "yanked in test", NOW);
        return row;
    }

    private static ReviewTask rejectedReviewTask(String comment) {
        ReviewTask task = new ReviewTask(31L, 1L, "author-1");
        task.setStatus(ReviewTaskStatus.REJECTED);
        task.setReviewComment(comment);
        return task;
    }

    private static void completeScan(PluginVersion version, Long reportId) {
        version.setStatus(PluginVersionStatus.UPLOADED);
    }
}
