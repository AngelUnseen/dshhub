package com.scb.dshhub.integration.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelTranslationRepository;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.repository.PluginIndexQueryRepository;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * <b>S23：索引只收「公开空间 + PUBLIC」</b>（PRD §8.4、design §16 S23）。
 *
 * <p>判定表四行逐行钉住。反例只有两种，都会造成不可回滚的事故：
 * <ol>
 *   <li>把 {@code visibility} 写进查询条件 → 判定散落两处，改口径时必然漏一处；</li>
 *   <li>用"空间公开性"或"状态"近似可见性 → 私有插件进了公共索引。</li>
 * </ol>
 *
 * <p>因此这里断言的是<b>查询结果</b>而不是 SQL 文本（SQL 文本另由
 * {@code PluginIndexQueryRepositorySqlTest} 钉住）。
 */
class S23IndexVisibilityFilterTest {

    private static final int LIMIT = 500;

    private EntityManager entityManager;
    private TypedQuery<Plugin> typedQuery;
    private NamespaceRepository namespaces;
    private PluginVersionRepository versions;
    private PluginIndexQueryRepository repository;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        entityManager = mock(EntityManager.class);
        typedQuery = mock(TypedQuery.class);
        namespaces = mock(NamespaceRepository.class);
        versions = mock(PluginVersionRepository.class);
        when(entityManager.createQuery(eq(PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL), eq(Plugin.class)))
                .thenReturn(typedQuery);
        when(typedQuery.setMaxResults(anyInt())).thenReturn(typedQuery);
        repository = new PluginIndexQueryRepository(entityManager, namespaces, versions,
                mock(PluginLabelRepository.class), mock(LabelDefinitionRepository.class),
                mock(LabelTranslationRepository.class), successfulReports(),
                new PluginNamespaceContexts(), mock(PluginOwnerDisplayNames.class));
    }

    @Test
    @DisplayName("四行判定表：只有「公开空间 + PUBLIC」进索引")
    void onlyPublicPluginsInPublicNamespacesAreIndexed() {
        Namespace activeNamespace = namespace(1L, "team-a", NamespaceStatus.ACTIVE);
        Namespace frozenNamespace = namespace(2L, "team-b", NamespaceStatus.FROZEN);
        Plugin publicInPublicSpace = listedPlugin(10L, 1L, "public-ok", PluginVisibility.PUBLIC);
        Plugin namespaceOnly = listedPlugin(11L, 1L, "ns-only", PluginVisibility.NAMESPACE_ONLY);
        Plugin privatePlugin = listedPlugin(12L, 1L, "private", PluginVisibility.PRIVATE);
        Plugin publicInPrivateSpace = listedPlugin(13L, 2L, "public-private-space", PluginVisibility.PUBLIC);

        when(typedQuery.getResultList()).thenReturn(List.of(
                publicInPublicSpace, namespaceOnly, privatePlugin, publicInPrivateSpace));
        when(namespaces.findByIdIn(anyList())).thenReturn(List.of(activeNamespace, frozenNamespace));
        when(versions.findPublishedByPluginIdIn(anyList())).thenReturn(List.of(
                listedVersion(100L, 10L, "1.0.0", 1_700_000_000L)));

        PluginIndexQueryRepository.IndexRows rows = repository.loadIndexablePlugins(LIMIT);

        assertThat(rows.entries().stream().map(entry -> entry.plugin().getSlug()).toList())
                .containsExactly("public-ok");
        assertThat(rows.overflow()).isFalse();
    }

    @Test
    @DisplayName("被过滤的插件不会触发任何版本查询（避免为一个不进索引的插件搬数据）")
    void filteredPluginsAreNeverQueriedForVersions() {
        Plugin namespaceOnly = listedPlugin(11L, 1L, "ns-only", PluginVisibility.NAMESPACE_ONLY);
        when(typedQuery.getResultList()).thenReturn(List.of(namespaceOnly));
        when(namespaces.findByIdIn(anyList())).thenReturn(List.of(namespace(1L, "team-a", NamespaceStatus.ACTIVE)));

        PluginIndexQueryRepository.IndexRows rows = repository.loadIndexablePlugins(LIMIT);

        assertThat(rows.entries()).isEmpty();
        org.mockito.Mockito.verify(versions, org.mockito.Mockito.never()).findPublishedByPluginIdIn(anyList());
    }

    @Test
    @DisplayName("0 个 PUBLISHED 版本的插件不进索引（versions 不能为空）")
    void pluginsWithoutListedVersionsAreDropped() {
        Plugin publicInPublicSpace = listedPlugin(10L, 1L, "public-ok", PluginVisibility.PUBLIC);
        when(typedQuery.getResultList()).thenReturn(List.of(publicInPublicSpace));
        when(namespaces.findByIdIn(anyList())).thenReturn(List.of(namespace(1L, "team-a", NamespaceStatus.ACTIVE)));
        when(versions.findPublishedByPluginIdIn(anyList())).thenReturn(List.of());

        assertThat(repository.loadIndexablePlugins(LIMIT).entries()).isEmpty();
    }

    @Test
    @DisplayName("候选项超过上限时只取前 limit 个并标记 overflow（D5：只 warn，不失败）")
    void candidatesBeyondTheLimitAreTruncatedAndFlagged() {
        Namespace activeNamespace = namespace(1L, "team-a", NamespaceStatus.ACTIVE);
        Plugin first = listedPlugin(10L, 1L, "first", PluginVisibility.PUBLIC);
        Plugin second = listedPlugin(11L, 1L, "second", PluginVisibility.PUBLIC);
        when(typedQuery.getResultList()).thenReturn(List.of(first, second));
        when(namespaces.findByIdIn(anyList())).thenReturn(List.of(activeNamespace));
        when(versions.findPublishedByPluginIdIn(anyList()))
                .thenReturn(List.of(listedVersion(100L, 10L, "1.0.0", 1_700_000_000L)));

        PluginIndexQueryRepository.IndexRows rows = repository.loadIndexablePlugins(1);

        assertThat(rows.overflow()).isTrue();
        assertThat(rows.entries()).extracting(PluginIndexEntry::packageName)
                .containsExactly("dsh-plugin-first");
    }

    @Test
    @DisplayName("上限非正时返回空（不会退化成全量查询）")
    void nonPositiveLimitReturnsNothing() {
        assertThat(repository.loadIndexablePlugins(0).entries()).isEmpty();
    }

    // ---------------------------------------------------------------- fixtures

    private static Namespace namespace(Long id, String slug, NamespaceStatus status) {
        Namespace namespace = new Namespace(slug, slug, "owner-1");
        ReflectionTestUtils.setField(namespace, "id", id);
        namespace.setStatus(status);
        return namespace;
    }

    private static Plugin listedPlugin(Long id, Long namespaceId, String slug, PluginVisibility visibility) {
        Plugin plugin = new Plugin(namespaceId, slug, "dsh-plugin-" + slug, "author-1", visibility);
        ReflectionTestUtils.setField(plugin, "id", id);
        plugin.setDisplayName("Title " + slug);
        plugin.pointToLatestVersion(id + 90);
        return plugin;
    }

    private static PluginVersion listedVersion(Long id, Long pluginId, String version, long publishTimestamp) {
        PluginVersion row = new PluginVersion(pluginId, version, PluginSourceType.NPM,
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
    private static PluginScanReportRepository successfulReports() {
        var reports = mock(PluginScanReportRepository.class);
        when(reports.findLatestSucceededByVersionIdIn(org.mockito.ArgumentMatchers.anyList())).thenAnswer(call -> {
            java.util.List<Long> ids = call.getArgument(0);
            return ids.stream().map(id -> {
                return com.scb.dshhub.domain.plugin.scan.PluginScanReport.forVersion(id, 1,
                        com.scb.dshhub.domain.plugin.scan.ScanReportStatus.SUCCESS,
                        com.scb.dshhub.domain.plugin.scan.PluginScanVerdict.CLEAR, "test", 2);
            }).toList();
        });
        return reports;
    }
}
