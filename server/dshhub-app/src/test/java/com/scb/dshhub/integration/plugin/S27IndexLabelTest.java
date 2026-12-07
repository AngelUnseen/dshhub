package com.scb.dshhub.integration.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelDefinitionService;
import com.scb.dshhub.domain.label.LabelPermissionChecker;
import com.scb.dshhub.domain.label.LabelTranslation;
import com.scb.dshhub.domain.label.LabelTranslationRepository;
import com.scb.dshhub.domain.label.LabelType;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.index.DshIndexCategory;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.repository.PluginIndexQueryRepository;
import com.scb.dshhub.service.LabelLocalizationService;
import com.scb.dshhub.service.PublicLabelAppService;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class S27IndexLabelTest {

    @Test
    @SuppressWarnings("unchecked")
    void projectsPrimaryLabelsAndLocalizedVisibleCatalog() {
        EntityManager entityManager = mock(EntityManager.class);
        TypedQuery<Plugin> query = mock(TypedQuery.class);
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        PluginVersionRepository versions = mock(PluginVersionRepository.class);
        PluginLabelRepository links = mock(PluginLabelRepository.class);
        LabelDefinitionRepository definitions = mock(LabelDefinitionRepository.class);
        LabelTranslationRepository translations = mock(LabelTranslationRepository.class);
        var repository = new PluginIndexQueryRepository(entityManager, namespaces, versions,
                links, definitions, translations, successfulReports(), new PluginNamespaceContexts(),
                mock(PluginOwnerDisplayNames.class));

        when(entityManager.createQuery(eq(PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL), eq(Plugin.class)))
                .thenReturn(query);
        when(query.setMaxResults(anyInt())).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(
                listedPlugin(10L, 1L, "zero", PluginVisibility.PUBLIC),
                listedPlugin(11L, 1L, "one", PluginVisibility.PUBLIC),
                listedPlugin(12L, 1L, "three", PluginVisibility.PUBLIC)));
        when(namespaces.findByIdIn(List.of(1L))).thenReturn(List.of(namespace(1L, "team", NamespaceStatus.ACTIVE)));
        when(versions.findPublishedByPluginIdIn(anyList())).thenReturn(List.of(
                listedVersion(100L, 10L, "1.0.0", 1_700_000_000L),
                listedVersion(101L, 11L, "1.0.0", 1_700_000_000L),
                listedVersion(102L, 12L, "1.0.0", 1_700_000_000L)));

        var first = label(1L, "fixtures-z-first", true, 10);
        var second = label(2L, "fixtures-second", true, 10);
        var hidden = label(3L, "fixtures-hidden", false, 30);
        when(links.findByPluginIdIn(List.of(10L, 11L, 12L))).thenReturn(List.of(
                new PluginLabel(11L, 2L, "author-1"),
                new PluginLabel(12L, 3L, "author-1"),
                new PluginLabel(12L, 2L, "author-1"),
                new PluginLabel(12L, 1L, "author-1")));
        when(definitions.findByIdIn(anyList())).thenReturn(List.of(second, hidden, first));
        when(definitions.findByVisibleInFilterTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(first, second));
        when(translations.findByLabelIdIn(List.of(1L, 2L))).thenReturn(List.of(
                new LabelTranslation(1L, "zh", "首选"),
                new LabelTranslation(1L, "en", "First"),
                new LabelTranslation(2L, "en", "Second"),
                new LabelTranslation(2L, "ru", "Второй")));

        var entries = repository.loadIndexablePlugins(500).entries();
        assertThat(entries).extracting(entry -> entry.plugin().getSlug()).containsExactly("zero", "one", "three");
        assertThat(entries).extracting(PluginIndexEntry::primaryCategorySlug)
                .containsExactly(null, "fixtures-second", "fixtures-z-first");
        var categories = repository.loadVisibleCategories();
        var publicLabels = new PublicLabelAppService(
                new LabelDefinitionService(definitions, translations, mock(LabelPermissionChecker.class), 100),
                new LabelLocalizationService());
        assertThat(categories).extracting(DshIndexCategory::id)
                .containsExactlyElementsOf(publicLabels.listVisibleFilters().stream().map(LabelDto::slug).toList());
        assertThat(categories).containsExactly(
                new DshIndexCategory("fixtures-z-first", LocalizedText.of("首选", "First", "First", "First")),
                new DshIndexCategory("fixtures-second", LocalizedText.of(null, "Second", "Second", "Второй")));
    }

    private static LabelDefinition label(Long id, String slug, boolean visible, int sortOrder) {
        LabelDefinition label = new LabelDefinition(slug, LabelType.RECOMMENDED, visible, sortOrder, "operator");
        ReflectionTestUtils.setField(label, "id", id);
        return label;
    }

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
