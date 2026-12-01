package com.iflytek.dshhub.integration.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.label.LabelDefinition;
import com.iflytek.dshhub.domain.label.LabelDefinitionRepository;
import com.iflytek.dshhub.domain.label.LabelDefinitionService;
import com.iflytek.dshhub.domain.label.LabelPermissionChecker;
import com.iflytek.dshhub.domain.label.LabelTranslation;
import com.iflytek.dshhub.domain.label.LabelTranslationRepository;
import com.iflytek.dshhub.domain.label.LabelType;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.plugin.DshIndexCategory;
import com.iflytek.dshhub.domain.plugin.LocalizedText;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginIndexEntry;
import com.iflytek.dshhub.domain.plugin.PluginLabel;
import com.iflytek.dshhub.domain.plugin.PluginLabelRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.dto.SkillLabelDto;
import com.iflytek.dshhub.repository.PluginIndexQueryRepository;
import com.iflytek.dshhub.service.LabelLocalizationService;
import com.iflytek.dshhub.service.PublicLabelAppService;
import com.iflytek.dshhub.service.plugin.PluginNamespaceContexts;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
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
                links, definitions, translations, mock(PluginScanReportRepository.class), new PluginNamespaceContexts());

        when(entityManager.createQuery(eq(PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL), eq(Plugin.class)))
                .thenReturn(query);
        when(query.setMaxResults(anyInt())).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(
                listedPlugin(10L, 1L, "zero", PluginVisibility.PUBLIC),
                listedPlugin(11L, 1L, "one", PluginVisibility.PUBLIC),
                listedPlugin(12L, 1L, "three", PluginVisibility.PUBLIC)));
        when(namespaces.findByIdIn(List.of(1L))).thenReturn(List.of(namespace(1L, "team", NamespaceStatus.ACTIVE)));
        when(versions.findListedByPluginIdIn(anyList())).thenReturn(List.of(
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
                .containsExactlyElementsOf(publicLabels.listVisibleFilters().stream().map(SkillLabelDto::slug).toList());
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
        plugin.setTitleEn("Title " + slug);
        plugin.markListed(id + 100);
        return plugin;
    }

    private static PluginVersion listedVersion(Long id, Long pluginId, String version, long publishTimestamp) {
        PluginVersion row = new PluginVersion(pluginId, version, PluginSourceType.NPM,
                PluginSubmissionSource.NPM, "author-1");
        ReflectionTestUtils.setField(row, "id", id);
        row.markListed(publishTimestamp);
        return row;
    }
}
