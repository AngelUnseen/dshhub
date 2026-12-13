package com.scb.dshhub.integration.plugin;

import com.scb.dshhub.domain.shared.exception.DomainInternalException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.index.DshIndexDocument;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexAssembler;
import com.scb.dshhub.domain.plugin.index.IndexValidationError;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.index.PluginIndexInput;
import com.scb.dshhub.domain.plugin.index.PluginIndexVersionRow;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.domain.PageRequest;

/**
 * <b>S18：分发来源只有一个判定入口</b>（design §8.1.1、§16 S18）。
 *
 * <p>索引生成与详情页必须调<b>同一个</b> {@link PluginDistributionSourceResolver}，
 * 且 {@code Unavailable} 在两侧都<b>不降级</b>：
 * <ul>
 *   <li>索引侧：构建失败（{@code V16}），保留上一版；</li>
 *   <li>详情侧：{@code sourceType} 为 {@code null}，<b>不</b>回落到
 *       {@code plugin_version.source_type}（那是用户提交方式，不是可安装来源）。</li>
 * </ul>
 *
 * <p>反例：从 {@code submission_source} 回填来源。它看起来"总是有值"，但那个值说的是
 * "用户当初怎么传上来的"，跟"现在能不能装"没有任何关系。
 */
class S18DistributionSourceSinglePointTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");
    /** {@code <任意字段名>Resolver.resolve(}：调用点字段名不固定，按后缀匹配才不会被重命名漏掉。 */
    private static final Pattern RESOLVER_CALL = Pattern.compile("\\w*[Rr]esolver\\.resolve\\(");

    private PluginDistributionSourceResolver resolver;
    private PluginQueryService queryService;
    private PluginIndexAssembler assembler;
    private PluginPublicUrlBuilder urls;

    @BeforeEach
    void setUp() {
        resolver = mock(PluginDistributionSourceResolver.class);
        urls = new PluginPublicUrlBuilder("https://dshhub.example.com", "/");
        assembler = new PluginIndexAssembler(resolver, urls, Clock.fixed(NOW, ZoneOffset.UTC));

        PluginRepository plugins = mock(PluginRepository.class);
        PluginVersionRepository versions = mock(PluginVersionRepository.class);
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        Namespace namespace = new Namespace("team-a", "Team A", "owner-1");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        namespace.setStatus(NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(plugin()));
        when(plugins.findById(10L)).thenReturn(Optional.of(plugin()));
        when(versions.findByPluginId(10L)).thenReturn(List.of(version()));
        when(versions.findByPluginIdAndStatus(10L, PluginVersionStatus.PUBLISHED))
                .thenReturn(List.of(version()));
        when(versions.findPublishedByPluginIdIn(List.of(10L))).thenReturn(List.of(version()));
        when(versions.findById(any())).thenReturn(Optional.of(version()));
        queryService = new PluginQueryService(plugins, versions,
                mock(com.scb.dshhub.domain.plugin.PluginFileRepository.class),
                mock(com.scb.dshhub.storage.ObjectStorageService.class),
                namespaces, resolver, urls,
                mock(PluginIconStorePort.class),
                Clock.fixed(NOW, ZoneOffset.UTC),
                mock(PluginOwnerDisplayNames.class),
                new com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService(versions,
                        mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class),
                        mock(com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository.class),
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                org.mockito.Mockito.mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class),
                new com.scb.dshhub.domain.plugin.PluginVisibilityChecker(),
                org.mockito.Mockito.mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class));
    }

    @Test
    @DisplayName("同一次判定结果同时决定索引 source 与详情 sourceType（同一个入口，收敛后只有 npm）")
    void theSameResolutionDrivesBothTheIndexAndTheDetailPage() {
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));

        String indexSourceType = assembleDocument().plugins().getFirst().versions().getFirst().source().type();
        String detailSourceType = detailSourceType();

        assertThat(indexSourceType).isEqualTo("npm");
        assertThat(detailSourceType).isEqualTo("npm");
    }

    @Test
    @DisplayName("Unavailable：索引侧构建失败（V16），详情侧 sourceType 为 null，两边都不降级")
    void unavailableNeverDegradesToTheSubmittedSourceType() {
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Unavailable("NPM_UNREACHABLE"));

        assertThatThrownBy(this::assembleDocument)
                .isInstanceOfSatisfying(DomainInternalException.class, failure ->
                        assertThat(IndexValidationError.violationsOf(failure))
                                .extracting(IndexValidationError::toChinesePhrase)
                                .containsExactly("分发来源无法确定"));

        // 版本行的 submission_source 是 NPM，但"能装什么"与"怎么传上来的"是两件事。
        assertThat(version().getSourceType()).isEqualTo(PluginSourceType.NPM);
        assertThat(detailSourceType()).isNull();
    }

    @Test
    @DisplayName("索引与详情传给 resolver 的 (包名, 版本) 完全一致")
    void bothCallSitesPassTheSamePackageAndVersion() {
        when(resolver.resolve(anyString(), any(), any()))
                .thenReturn(new DistributionSource.Npm("https://registry.npmjs.org", "dsh-plugin-hello", "1.0.0"));

        assembleDocument();
        detailSourceType();

        org.mockito.ArgumentCaptor<String> packages = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<PluginVersion> versions =
                org.mockito.ArgumentCaptor.forClass(PluginVersion.class);
        org.mockito.Mockito.verify(resolver, org.mockito.Mockito.atLeastOnce())
                .resolve(packages.capture(), versions.capture(), any(ProbeContext.class));

        assertThat(packages.getAllValues()).isNotEmpty().containsOnly("dsh-plugin-hello");
        assertThat(versions.getAllValues()).extracting(PluginVersion::getVersion).containsOnly("1.0.0");
    }

    @Test
    @DisplayName("源码里只有两处调用判定入口：索引装配器与查询服务")
    void onlyTwoCallSitesInvokeTheResolver() {
        Set<String> callers = resolverCallSites();

        assertThat(callers).containsExactlyInAnyOrder("PluginIndexAssembler.java", "PluginQueryService.java");
    }

    // ---------------------------------------------------------------- fixtures

    private DshIndexDocument assembleDocument() {
        PluginIndexInput input = new PluginIndexInput(
                LocalizedText.of("Acme 插件市场", "Acme Plugin Market", null, null), null, List.of(),
                List.of(new PluginIndexEntry(plugin(), "team-a", "Team A", "Alice", null, null,
                        List.of(PluginIndexVersionRow.of(version())))));
        return assembler.assemble(input,
                new ProbeContext(Duration.ofSeconds(5), 2, Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    private String detailSourceType() {
        List<PluginVersion> versions = queryService.listVersions("team-a", "hello",
                null, Map.of(), PageRequest.of(0, 20)).getContent();
        return versions.isEmpty() ? null
                : queryService.versionSourceTypes(versions).get(versions.getFirst().getId());
    }

    private static Plugin plugin() {
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author-1", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 10L);
        plugin.setDisplayName("Hello plugin");
        plugin.pointToLatestVersion(20L);
        return plugin;
    }

    private static PluginVersion version() {
        PluginVersion version = new PluginVersion(10L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author-1");
        ReflectionTestUtils.setField(version, "id", 20L);
        promoteToPublished(version, 20L, 1_700_000_000L);
        return version;
    }

    /** A listed row must walk the real lifecycle: a PUBLISHED version always carries a verdict. */
    private static void promoteToPublished(PluginVersion version, Long reportId, long publishTimestamp) {
        version.setStatus(PluginVersionStatus.UPLOADED);
        version.markPublished(Instant.ofEpochSecond(publishTimestamp));
    }

    /** 扫描主代码：谁在调 {@code resolver.resolve(...)}。 */
    private static Set<String> resolverCallSites() {
        Set<String> callSites = new TreeSet<>();
        for (Path root : mainSourceRoots()) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(path -> path.toString().endsWith(".java"))
                        .forEach(path -> {
                            String text = read(path);
                            // 只认"注入了 PluginDistributionSourceResolver 并调用它"的文件：
                            // 其它模块也有叫 resolver 的字段（技能 slug 解析），不能只按方法名匹配。
                            // 字段名不固定（PluginQueryService 用全名、PluginIndexAssembler 用 resolver），
                            // 所以匹配串按"*resolver.resolve(" 而非字面量 "resolver.resolve("。
                            if (text.contains("PluginDistributionSourceResolver")
                                    && RESOLVER_CALL.matcher(text).find()) {
                                callSites.add(path.getFileName().toString());
                            }
                        });
            } catch (IOException e) {
                throw new UncheckedIOException("failed to scan " + root, e);
            }
        }
        return callSites;
    }

    private static List<Path> mainSourceRoots() {
        Path base = Paths.get("").toAbsolutePath();
        List<Path> candidates = new ArrayList<>(List.of(
                base.resolve("src/main/java"),
                base.resolve("../dshhub-domain/src/main/java"),
                base.resolve("server/dshhub-app/src/main/java"),
                base.resolve("server/dshhub-domain/src/main/java")));
        List<Path> roots = candidates.stream().filter(Files::isDirectory).distinct().toList();
        assertThat(roots).as("at least the app and domain source roots must be resolvable").hasSizeGreaterThanOrEqualTo(2);
        return roots;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read " + path, e);
        }
    }
}
