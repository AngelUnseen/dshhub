package com.scb.dshhub.repository;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelTranslation;
import com.scb.dshhub.domain.label.LabelTranslationRepository;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.index.DshIndexCategory;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIndexEntry;
import com.scb.dshhub.domain.plugin.index.PluginIndexVersionRow;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiver;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginOwnerDisplayNames;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Repository;

/**
 * 索引候选项查询（design §8.1 收录前置条件）。**可见性判定只在这里调一次策略**。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>SQL/JPQL 里<b>不出现 {@code visibility}</b>：可见性只由
 *       {@link PluginVisibilityPolicy#evaluate} 判定（§16 S23 的反例就是"在 SQL 里按 visibility 过滤"）；</li>
 *   <li>空间公开性只由 {@link PluginNamespaceContexts#contextOf} 一处生产（裁决 D3）；</li>
 *   <li>主标签只来自 {@code plugin_label} ⋈ {@code label_definition}，<b>不读</b>
 *       {@link Plugin#getLabelIds()}（它是 {@code @Transient}，生产恒空——裁决 D7）。</li>
 * </ol>
 */
@Repository
public class PluginIndexQueryRepository {

    /**
     * 收录前置条件中的"状态 / 下架 / 释放包名"三条。
     *
     * <p>刻意<b>不含</b> {@code visibility} 与空间公开性：前者交给
     * {@link PluginVisibilityPolicy}，后者交给 {@link PluginNamespaceContexts#contextOf}。
     * 一旦在查询里加可见性条件，就会出现"S23 反例"——索引过滤逻辑散落两处，
     * 且 {@code visibility} 的语义会被 SQL 的 NULL / 大小写细节悄悄改写。
     */
    public static final String INDEXABLE_PLUGIN_JPQL =
            "select p from Plugin p"
                    + " where p.status = com.scb.dshhub.domain.plugin.PluginStatus.ACTIVE"
                    + " and p.hidden = false"
                    + " and p.latestVersionId is not null"
                    + " order by p.id";

    private final EntityManager entityManager;
    private final NamespaceRepository namespaces;
    private final PluginVersionRepository versions;
    private final PluginLabelRepository pluginLabels;
    private final LabelDefinitionRepository labelDefinitions;
    private final LabelTranslationRepository labelTranslations;
    private final PluginScanReportRepository scanReports;
    private final PluginNamespaceContexts namespaceContexts;
    private final PluginOwnerDisplayNames ownerDisplayNames;

    public PluginIndexQueryRepository(EntityManager entityManager,
                                      NamespaceRepository namespaces,
                                      PluginVersionRepository versions,
                                      PluginLabelRepository pluginLabels,
                                      LabelDefinitionRepository labelDefinitions,
                                      LabelTranslationRepository labelTranslations,
                                      PluginScanReportRepository scanReports,
                                      PluginNamespaceContexts namespaceContexts,
                                      PluginOwnerDisplayNames ownerDisplayNames) {
        this.entityManager = Objects.requireNonNull(entityManager, "entityManager must not be null");
        this.namespaces = Objects.requireNonNull(namespaces, "namespaces must not be null");
        this.versions = Objects.requireNonNull(versions, "versions must not be null");
        this.pluginLabels = Objects.requireNonNull(pluginLabels, "pluginLabels must not be null");
        this.labelDefinitions = Objects.requireNonNull(labelDefinitions, "labelDefinitions must not be null");
        this.labelTranslations = Objects.requireNonNull(labelTranslations, "labelTranslations must not be null");
        this.scanReports = Objects.requireNonNull(scanReports, "scanReports must not be null");
        this.namespaceContexts = Objects.requireNonNull(namespaceContexts,
                "namespaceContexts must not be null");
        this.ownerDisplayNames = Objects.requireNonNull(ownerDisplayNames,
                "ownerDisplayNames must not be null");
    }

    /**
     * 一次查询的产出：候选项 + 是否超过上限（超过时 worker 记 {@code log.warn}，裁决 D5）。
     *
     * @param entries 已通过收录前置条件的插件投影
     * @param overflow 候选项是否超过上限
     */
    public record IndexRows(List<PluginIndexEntry> entries, boolean overflow) {
    }

    public boolean isPublicIcon(String objectKey) {
        return entityManager.createQuery("""
                select p from Plugin p where p.iconKey = :key
                and p.status = com.scb.dshhub.domain.plugin.PluginStatus.ACTIVE
                and p.hidden = false
                and p.latestVersionId is not null
                """, Plugin.class).setParameter("key", objectKey).getResultList().stream()
                .anyMatch(plugin -> namespaces.findById(plugin.getNamespaceId())
                        .map(namespaceContexts::contextOf)
                        .map(namespace -> PluginVisibilityPolicy.evaluate(plugin, namespace,
                                PluginVisibilityActor.anonymous()).inIndex())
                        .orElse(false));
    }

    /**
     * 加载索引候选项。
     *
     * @param limit 上限（{@code PluginMarketContract.INDEX_MAX_PLUGINS}）
     */
    public IndexRows loadIndexablePlugins(int limit) {
        if (limit <= 0) {
            return new IndexRows(List.of(), false);
        }
        List<Plugin> candidates = entityManager.createQuery(INDEXABLE_PLUGIN_JPQL, Plugin.class)
                .setMaxResults(limit + 1)
                .getResultList();
        boolean overflow = candidates.size() > limit;
        if (overflow) {
            candidates = candidates.subList(0, limit);
        }

        Map<Long, Namespace> namespacesById = loadNamespaces(candidates);
        List<Plugin> indexable = new ArrayList<>(candidates.size());
        for (Plugin plugin : candidates) {
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            if (namespace == null) {
                // 空间缺失是数据完整性问题，不作为索引内容；记 warn 由调用方在装配阶段发现数量差异。
                continue;
            }
            // 唯一判定入口：只读 inIndex 一个布尔，不看 statusKey（§8.1）。
            if (PluginVisibilityPolicy.evaluate(plugin, namespaceContexts.contextOf(namespace),
                            PluginVisibilityActor.anonymous())
                    .inIndex()) {
                indexable.add(plugin);
            }
        }
        if (indexable.isEmpty()) {
            return new IndexRows(List.of(), overflow);
        }

        List<Long> pluginIds = indexable.stream().map(Plugin::getId).toList();
        Map<Long, List<PluginVersion>> versionsByPlugin = loadVersions(pluginIds);
        List<Long> versionIds = versionsByPlugin.values().stream().flatMap(List::stream).map(PluginVersion::getId).toList();
        Map<Long, PluginScanReport> latestReports = versionIds.isEmpty() ? Map.of() : scanReports.findLatestSucceededByVersionIdIn(versionIds).stream()
                .collect(java.util.stream.Collectors.toMap(PluginScanReport::getPluginVersionId, java.util.function.Function.identity()));
        List<String> redFingerprints = latestReports.values().stream().filter(r -> r.getVerdict() == PluginScanVerdict.RED)
                .map(PluginScanReport::getFingerprint).filter(Objects::nonNull).distinct().toList();
        List<PluginScanWaiver> effectiveWaivers = redFingerprints.isEmpty() ? List.of() : entityManager.createQuery(
                "select w from PluginScanWaiver w where w.fingerprint in :fingerprints and w.revokedAt is null and w.revokedBy is null", PluginScanWaiver.class)
                .setParameter("fingerprints", redFingerprints).getResultList();
        Map<Long, String> primaryCategoryByPlugin = loadPrimaryCategories(pluginIds);
        Map<String, String> ownerNames = ownerDisplayNames.resolve(
                indexable.stream().map(Plugin::getOwnerId).toList());

        List<PluginIndexEntry> entries = new ArrayList<>(indexable.size());
        for (Plugin plugin : indexable) {
            List<PluginVersion> listedVersions = versionsByPlugin.getOrDefault(plugin.getId(), List.of());
            if (listedVersions.isEmpty() || listedVersions.stream().filter(v -> Objects.equals(v.getId(), plugin.getLatestVersionId()))
                    .noneMatch(v -> allowedReport(plugin, v, latestReports.get(v.getId()), effectiveWaivers))) {
                // 0 个 PUBLISHED 版本 → 整个插件不进索引（versions 不能为空）。
                continue;
            }
            Namespace namespace = namespacesById.get(plugin.getNamespaceId());
            List<PluginIndexVersionRow> rows = new ArrayList<>(listedVersions.size());
            for (PluginVersion version : listedVersions) {
                PluginScanReport report = latestReports.get(version.getId());
                if (allowedReport(plugin, version, report, effectiveWaivers)) rows.add(new PluginIndexVersionRow(version, report.getTarballSha512()));
            }
            entries.add(new PluginIndexEntry(plugin, namespace.getSlug(), namespace.getDisplayName(),
                    ownerNames.get(plugin.getOwnerId()), primaryCategoryByPlugin.get(plugin.getId()),
                    plugin.getIconKey(), rows));
        }
        return new IndexRows(entries, overflow);
    }

    /** 可见标签清单（{@code label_definition.visible_in_filter = TRUE}，按 {@code sort_order} 升序）。 */
    public List<DshIndexCategory> loadVisibleCategories() {
        List<LabelDefinition> definitions = labelDefinitions.findByVisibleInFilterTrueOrderBySortOrderAscIdAsc();
        if (definitions.isEmpty()) {
            return List.of();
        }
        List<Long> labelIds = definitions.stream().map(LabelDefinition::getId).toList();
        Map<Long, Map<String, String>> translations = new HashMap<>();
        for (LabelTranslation translation : labelTranslations.findByLabelIdIn(labelIds)) {
            translations.computeIfAbsent(translation.getLabelId(), key -> new HashMap<>())
                    .put(translation.getLocale(), translation.getDisplayName());
        }
        List<DshIndexCategory> categories = new ArrayList<>(definitions.size());
        for (LabelDefinition definition : definitions) {
            Map<String, String> byLocale = translations.getOrDefault(definition.getId(), Map.of());
            categories.add(new DshIndexCategory(definition.getSlug(),
                    LocalizedText.of(byLocale.get("zh"), byLocale.getOrDefault("en", definition.getSlug()),
                            byLocale.get("ko"), byLocale.get("ru"))));
        }
        return categories;
    }

    private Map<Long, Namespace> loadNamespaces(List<Plugin> plugins) {
        List<Long> namespaceIds = plugins.stream()
                .map(Plugin::getNamespaceId)
                .distinct()
                .toList();
        Map<Long, Namespace> result = new LinkedHashMap<>();
        for (Namespace namespace : namespaces.findByIdIn(namespaceIds)) {
            result.put(namespace.getId(), namespace);
        }
        return result;
    }

    private Map<Long, List<PluginVersion>> loadVersions(List<Long> pluginIds) {
        Map<Long, List<PluginVersion>> result = new LinkedHashMap<>();
        for (PluginVersion version : versions.findPublishedByPluginIdIn(pluginIds)) {
            result.computeIfAbsent(version.getPluginId(), key -> new ArrayList<>()).add(version);
        }
        result.values().forEach(list -> list.sort(Comparator
                .comparing(PluginVersion::getPublishTimestamp, Comparator.reverseOrder())
                .thenComparing(PluginVersion::getId, Comparator.reverseOrder())));
        return result;
    }

    /** 主标签：{@code sort_order} 数值最小者的 slug（{@code PRD §8.3} v2.21）。 */
    private Map<Long, String> loadPrimaryCategories(List<Long> pluginIds) {
        List<PluginLabel> links = pluginLabels.findByPluginIdIn(pluginIds);
        if (links.isEmpty()) {
            return Map.of();
        }
        List<Long> labelIds = links.stream().map(PluginLabel::getLabelId).distinct().toList();
        Map<Long, LabelDefinition> definitions = new HashMap<>();
        for (LabelDefinition definition : labelDefinitions.findByIdIn(labelIds)) {
            definitions.put(definition.getId(), definition);
        }
        Map<Long, LabelDefinition> primary = new HashMap<>();
        for (PluginLabel link : links) {
            LabelDefinition definition = definitions.get(link.getLabelId());
            if (definition == null) {
                continue;
            }
            primary.merge(link.getPluginId(), definition,
                    java.util.function.BinaryOperator.minBy(Comparator.comparingInt(LabelDefinition::getSortOrder)
                            .thenComparing(LabelDefinition::getId)));
        }
        Map<Long, String> result = new HashMap<>();
        primary.forEach((pluginId, definition) -> result.put(pluginId, definition.getSlug()));
        return result;
    }

    private boolean allowedReport(Plugin plugin, PluginVersion version, PluginScanReport report, List<PluginScanWaiver> waivers) {
        if (report == null || report.getVerdict() == null) return false;
        if (report.getVerdict() != PluginScanVerdict.RED) return true;
        return report.getFingerprint() != null && waivers.stream().anyMatch(waiver -> waiver.isEffective()
                && plugin.getPackageName().equals(waiver.getPackageName()) && version.getVersion().equals(waiver.getVersion())
                && report.getFingerprint().equals(waiver.getFingerprint()));
    }
}
