package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelTranslationRepository;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 索引不再读扫描结论：只有"已上架"决定一个版本能否收录。
 *
 * <p>旧实现按最新成功报告过滤（红线/无报告即排除，放行需匹配指纹）。红线门禁下线后，
 * 这套判定就是纯冗余——它会让"扫描没跑完的已上架版本"从索引里消失，而技能侧从不这么做。
 */
class PluginIndexScanGateTest {

    private final EntityManager em = mock(EntityManager.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);

    private Plugin plugin;
    private PluginIndexQueryRepository query;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        TypedQuery<Plugin> candidates = mock(TypedQuery.class);
        when(em.createQuery(eq(PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL), eq(Plugin.class)))
                .thenReturn(candidates);
        when(candidates.setMaxResults(anyInt())).thenReturn(candidates);

        plugin = new Plugin(10L, "pkg", "pkg", "owner", PluginVisibility.PUBLIC);
        org.springframework.test.util.ReflectionTestUtils.setField(plugin, "id", 1L);
        plugin.pointToLatestVersion(2L);
        when(candidates.getResultList()).thenReturn(List.of(plugin));

        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(10L);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        when(namespace.getSlug()).thenReturn("team");
        when(namespace.getDisplayName()).thenReturn("Team");
        when(namespaces.findByIdIn(List.of(10L))).thenReturn(List.of(namespace));

        var publishedRows = List.of(published(2L, "2.0.0", 2L), published(3L, "1.0.0", 1L));
        when(versions.findPublishedByPluginIdIn(List.of(1L))).thenReturn(publishedRows);

        query = new PluginIndexQueryRepository(em, namespaces, versions,
                mock(PluginLabelRepository.class), mock(LabelDefinitionRepository.class),
                mock(LabelTranslationRepository.class),
                new PluginNamespaceContexts(), mock(PluginOwnerDisplayNames.class));
    }

    @Test
    void everyPublishedVersionIsIndexedWithoutAnyScanRow() {
        var entries = query.loadIndexablePlugins(20).entries();

        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().versions()).hasSize(2);
    }

    @Test
    void emptyRequestDoesNotLoadVersions() {
        assertThat(query.loadIndexablePlugins(0).entries()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(versions);
    }

    private static PluginVersion published(Long id, String version, long publishedAtEpochSecond) {
        PluginVersion row = new PluginVersion(1L, version, PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "owner");
        org.springframework.test.util.ReflectionTestUtils.setField(row, "id", id);
        row.setSha512("sha-" + version);
        row.setStatus(PluginVersionStatus.UPLOADED);
        row.markPublished(Instant.ofEpochSecond(publishedAtEpochSecond));
        return row;
    }
}
