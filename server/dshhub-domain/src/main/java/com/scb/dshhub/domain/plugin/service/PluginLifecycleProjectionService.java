package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * 插件侧生命周期投影，方法与技能侧 {@code SkillLifecycleProjectionService} 一一对齐。
 *
 * <p>筛选判定只允许消费这里的投影结果，不允许调用方直接拿单一 {@code PluginStatus} 比较：
 * 插件有版本态与插件态两层状态，卡片上的「待审核 / 已发布 / 已拒绝」都发生在版本层。
 */
@Service
public class PluginLifecycleProjectionService {

    /** 版本解析模式。 */
    public enum ResolutionMode {
        PUBLISHED,
        OWNER_PREVIEW,
        NONE
    }

    /** 一层版本投影；只带卡片需要的字段，不泄漏扫描证据。 */
    public record VersionProjection(Long id, String version, String status, Long publishTimestamp) {}

    /** 一个插件的完整投影：headline 优先展示已上架版本，无上架版本时展示 owner 的最新工作版本。 */
    public record Projection(VersionProjection headlineVersion,
                             VersionProjection publishedVersion,
                             VersionProjection ownerPreviewVersion,
                             ResolutionMode resolutionMode) {}

    /** owner 工作版本的新近度：createdAt + id，避免同秒写入时顺序不稳定。 */
    private static final Comparator<PluginVersion> RECENCY = Comparator
            .comparing(PluginVersion::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(PluginVersion::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    /** 已上架版本的新近度：publishTimestamp 优先，createdAt + id 兜底。 */
    private static final Comparator<PluginVersion> PUBLISHED_ORDER = Comparator
            .comparing(PluginVersion::getPublishTimestamp, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(PluginVersion::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(PluginVersion::getId, Comparator.nullsLast(Comparator.reverseOrder()));

    private final PluginVersionRepository pluginVersionRepository;

    public PluginLifecycleProjectionService(PluginVersionRepository pluginVersionRepository) {
        this.pluginVersionRepository = Objects.requireNonNull(pluginVersionRepository, "versions must not be null");
    }

    /** 作者视角：解析已上架版本 + 比它更新的工作版本。 */
    public Projection projectForOwnerSummary(Plugin plugin) {
        PluginVersion published = resolvePublishedVersion(plugin);
        PluginVersion preview = resolveNewerNonPublishedVersion(plugin, published);
        return buildProjection(published, preview);
    }

    /** 隐藏治理视图：跨 owner 的一页插件，只批量解析已上架版本，不解析 owner 预览。 */
    public Map<Long, Projection> projectPublishedSummaries(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = plugins.stream().map(Plugin::getId).filter(Objects::nonNull).distinct().toList();
        Map<Long, List<PluginVersion>> listedByPlugin = new HashMap<>();
        for (PluginVersion version : pluginVersionRepository.findPublishedByPluginIdIn(ids)) {
            listedByPlugin.computeIfAbsent(version.getPluginId(), key -> new ArrayList<>()).add(version);
        }
        listedByPlugin.values().forEach(list -> list.sort(PUBLISHED_ORDER));

        Map<Long, Projection> result = new HashMap<>();
        for (Plugin plugin : plugins) {
            List<PluginVersion> listed = listedByPlugin.getOrDefault(plugin.getId(), List.of());
            VersionProjection publishedVersion = listed.isEmpty() ? null : toProjection(listed.getFirst());
            ResolutionMode mode = publishedVersion == null ? ResolutionMode.NONE : ResolutionMode.PUBLISHED;
            result.put(plugin.getId(),
                    new Projection(publishedVersion, publishedVersion, null, mode));
        }
        return result;
    }

    private Projection buildProjection(PluginVersion published, PluginVersion preview) {
        VersionProjection publishedVersion = toProjection(published);
        VersionProjection ownerPreviewVersion = toProjection(preview);
        VersionProjection headlineVersion = publishedVersion != null ? publishedVersion : ownerPreviewVersion;
        ResolutionMode mode = headlineVersion == null ? ResolutionMode.NONE
                : publishedVersion != null ? ResolutionMode.PUBLISHED : ResolutionMode.OWNER_PREVIEW;
        return new Projection(headlineVersion, publishedVersion, ownerPreviewVersion, mode);
    }

    private PluginVersion resolvePublishedVersion(Plugin plugin) {
        return pluginVersionRepository.findPublishedByPluginIdIn(List.of(plugin.getId())).stream()
                .max(PUBLISHED_ORDER)
                .orElse(null);
    }

    /**
     * 只把比已上架版本更新的非 PUBLISHED / 非 YANKED 版本当作进行中的工作版本；
     * 早于上架版本的拒绝 / 待审历史视为已结算，不参与筛选。
     */
    private PluginVersion resolveNewerNonPublishedVersion(Plugin plugin, PluginVersion publishedVersion) {
        return pluginVersionRepository.findByPluginId(plugin.getId()).stream()
                .filter(version -> version.getStatus() != PluginVersionStatus.PUBLISHED
                        && version.getStatus() != PluginVersionStatus.YANKED)
                .filter(version -> publishedVersion == null || RECENCY.compare(version, publishedVersion) > 0)
                .max(RECENCY)
                .orElse(null);
    }

    private VersionProjection toProjection(PluginVersion version) {
        if (version == null) {
            return null;
        }
        return new VersionProjection(version.getId(), version.getVersion(), version.getStatus().name(),
                version.getPublishTimestamp());
    }
}
