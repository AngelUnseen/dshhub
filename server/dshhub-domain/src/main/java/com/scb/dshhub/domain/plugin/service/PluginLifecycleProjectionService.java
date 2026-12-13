package com.scb.dshhub.domain.plugin.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.build.PluginBuildTask;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.skill.metadata.SkillMetadata;
import org.springframework.stereotype.Service;

/**
 * 插件侧生命周期投影，方法与技能侧 {@code SkillLifecycleProjectionService} 一一对齐：
 * {@code projectForViewer} / {@code projectForOwnerSummary} / {@code projectPublishedSummaries}
 * 同名同义，{@link VersionProjection} 与 {@link Projection} 也是同一组字段。
 *
 * <p>筛选判定只允许消费这里的投影结果，不允许调用方直接拿单一 {@code PluginStatus} 比较：
 * 插件有版本态与插件态两层状态，卡片上的「待审核 / 已发布 / 已拒绝」都发生在版本层。
 *
 * <p>与技能侧完全同口径，包括<b>草稿预览的可见范围</b>：作者本人 + 该空间的
 * {@code ADMIN} / {@code OWNER} 都能看到比已上架版本更新的在途版本（技能侧
 * {@code SkillLifecycleProjectionService#canManage} 同一组判定）。
 *
 * <p>「从未上架 → 只有作者」不在这层：技能侧由 {@code SkillVisibilityChecker} 挡住
 * （{@code latestVersionId == null} 只放行作者），插件侧的对应闸门在
 * {@code PluginQueryService#resolveVisiblePlugin}，两边分工一致——投影只回答"这份插件该给谁看哪一份版本"。
 */
@Service
public class PluginLifecycleProjectionService {

    /** 版本解析模式；三值与技能侧同名同义。 */
    public enum ResolutionMode {
        PUBLISHED,
        OWNER_PREVIEW,
        NONE
    }

    /**
     * 一层版本投影；只带卡片与详情需要的字段，不泄漏扫描证据。
     *
     * <p>字段与技能侧 {@code SkillLifecycleProjectionService.VersionProjection} 逐一对应：
     * {@code parsedMetadataJson} 在技能侧是 SKILL.md 解析快照，在插件侧是版本级 package 元数据快照。
     * 插件版本不落版本级展示名与简介（展示名 / 简介在插件聚合上，跨版本共享），因此
     * {@code displayName} / {@code summary} 恒为 {@code null}，保留字段只为两侧同形。
     *
     * <p>{@code publishAttempt} / {@code publishError} 是插件独有的在途诊断（技能侧没有"代发"这一步），
     * 取数来自 {@code plugin_publication_task} 的认领次数与末次错误码，不再由版本行镜像一份；
     * 不在代发态时为 {@code null}。
     *
     * <p>{@code buildAttempt} / {@code buildError} 同理，来自 {@code plugin_build_task} 与版本行：
     * 构建失败的重试按钮要能回答「这是第几次」，否则作者点第二次时看不出有没有效果。
     */
    public record VersionProjection(
            Long id,
            String version,
            String status,
            String parsedMetadataJson,
            String displayName,
            String summary,
            Integer publishAttempt,
            String publishError,
            Integer buildAttempt,
            String buildError
    ) {
        public VersionProjection(Long id, String version, String status, String parsedMetadataJson,
                                 String displayName, String summary) {
            this(id, version, status, parsedMetadataJson, displayName, summary, null, null, null, null);
        }

        public VersionProjection(Long id, String version, String status, String parsedMetadataJson) {
            this(id, version, status, parsedMetadataJson, null, null, null, null, null, null);
        }

        public VersionProjection(Long id, String version, String status) {
            this(id, version, status, null, null, null, null, null, null, null);
        }
    }

    /** 一个插件的完整投影：headline 优先展示已上架版本，无上架版本时展示 owner 的最新工作版本。 */
    public record Projection(VersionProjection headlineVersion,
                             VersionProjection publishedVersion,
                             VersionProjection ownerPreviewVersion,
                             ResolutionMode resolutionMode) {}

    /** owner 工作版本的新近度：createdAt + id，避免同秒写入时顺序不稳定。 */
    private static final Comparator<PluginVersion> RECENCY = Comparator
            .comparing(PluginVersion::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(PluginVersion::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * 已上架版本的新近度：{@code publishedAt} 优先，{@code createdAt + id} 兜底。
     *
     * <p><b>升序</b>定义（取最新用 {@code max}，按新到旧排用 {@code reversed()}）——与技能侧
     * {@code versionComparator()} 同一约定。此前这里写成反向比较器却仍用 {@code max}，
     * 实际取到的是最旧的一版。
     */
    private static final Comparator<PluginVersion> PUBLISHED_RECENCY = Comparator
            .comparing(PluginVersion::getPublishedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(PluginVersion::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(PluginVersion::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    private final PluginVersionRepository pluginVersionRepository;
    private final PluginPublicationTaskRepository publicationTasks;
    private final com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks;
    private final ObjectReader metadataReader;

    public PluginLifecycleProjectionService(PluginVersionRepository pluginVersionRepository,
                                            PluginPublicationTaskRepository publicationTasks,
                                            com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks,
                                            ObjectMapper objectMapper) {
        this.pluginVersionRepository = pluginVersionRepository;
        this.publicationTasks = publicationTasks;
        this.buildTasks = buildTasks;
        this.metadataReader = objectMapper.readerFor(PluginMetadata.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    /**
     * 调用方视角：解析已上架版本，<b>并且</b>只对可管理者（作者本人 + 空间 {@code ADMIN} /
     * {@code OWNER}）解析比它更新的工作版本——与技能侧 {@code projectForViewer} 同名同义、
     * 同一组入参、同一组判定。
     *
     * @param plugin 插件聚合
     * @param currentUserId 调用方用户 id；匿名只拿得到已上架口径
     * @param userNsRoles 调用方的 {@code namespaceId → role} 表，用于判定空间管理角色
     * @return 三件套版本投影与解析口径
     */
    public Projection projectForViewer(Plugin plugin, String currentUserId,
                                       Map<Long, NamespaceRole> userNsRoles) {
        PluginVersion published = resolvePublishedVersion(plugin);
        PluginVersion preview = canManage(plugin, currentUserId, userNsRoles)
                ? resolveNewerNonPublishedVersion(plugin, published)
                : null;
        return buildProjection(published, preview,
                loadDiagnostics(java.util.Arrays.asList(published, preview)));
    }

    /** 作者视角：解析已上架版本 + 比它更新的工作版本。 */
    public Projection projectForOwnerSummary(Plugin plugin) {
        PluginVersion published = resolvePublishedVersion(plugin);
        PluginVersion preview = resolveNewerNonPublishedVersion(plugin, published);
        return buildProjection(published, preview,
                loadDiagnostics(java.util.Arrays.asList(published, preview)));
    }

    /**
     * 作者视角的<b>整页</b>投影：一次批量读入本页所有插件的版本，再按
     * {@link #projectForOwnerSummary} 的同一套规则逐条解析。
     *
     * <p>存在意义只有一条：分页列表不能按行回查版本（一页 10 行会变成 10 次查询），
     * 而判定规则必须与单条入口逐字一致，否则列表徽标与详情页会对不上。
     *
     * @param plugins 本页插件
     * @return 插件 id → 投影；页内没有版本的插件也会得到全空的投影，调用方无需判空
     */
    public Map<Long, Projection> projectForOwnerSummaries(List<Plugin> plugins) {
        if (plugins.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = plugins.stream().map(Plugin::getId).filter(Objects::nonNull).distinct().toList();
        Map<Long, List<PluginVersion>> versionsByPlugin = new HashMap<>();
        for (PluginVersion version : pluginVersionRepository.findByPluginIdIn(ids)) {
            versionsByPlugin.computeIfAbsent(version.getPluginId(), key -> new ArrayList<>()).add(version);
        }

        Map<Long, Projection> result = new HashMap<>();
        Diagnostics diagnostics = loadDiagnostics(
                versionsByPlugin.values().stream().flatMap(List::stream).toList());
        for (Plugin plugin : plugins) {
            List<PluginVersion> versions = versionsByPlugin.getOrDefault(plugin.getId(), List.of());
            PluginVersion published = versions.stream()
                    .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED)
                    .max(PUBLISHED_RECENCY)
                    .orElse(null);
            result.put(plugin.getId(), buildProjection(published,
                    resolveNewerNonPublishedVersion(versions, published), diagnostics));
        }
        return result;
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
        listedByPlugin.values().forEach(list -> list.sort(PUBLISHED_RECENCY.reversed()));

        Map<Long, Projection> result = new HashMap<>();
        for (Plugin plugin : plugins) {
            List<PluginVersion> listed = listedByPlugin.getOrDefault(plugin.getId(), List.of());
            VersionProjection publishedVersion = listed.isEmpty() ? null
                    : toProjection(listed.getFirst(), Diagnostics.EMPTY);
            ResolutionMode mode = publishedVersion == null ? ResolutionMode.NONE : ResolutionMode.PUBLISHED;
            result.put(plugin.getId(),
                    new Projection(publishedVersion, publishedVersion, null, mode));
        }
        return result;
    }

    private Projection buildProjection(PluginVersion published, PluginVersion preview,
                                       Diagnostics diagnostics) {
        VersionProjection publishedVersion = toProjection(published, diagnostics);
        VersionProjection ownerPreviewVersion = toProjection(preview, diagnostics);
        VersionProjection headlineVersion = publishedVersion != null ? publishedVersion : ownerPreviewVersion;
        ResolutionMode mode = headlineVersion == null ? ResolutionMode.NONE
                : publishedVersion != null ? ResolutionMode.PUBLISHED : ResolutionMode.OWNER_PREVIEW;
        return new Projection(headlineVersion, publishedVersion, ownerPreviewVersion, mode);
    }

    /**
     * 在途版本对谁可见：作者本人 + 该空间 {@code ADMIN} / {@code OWNER}。
     *
     * <p>与技能侧 {@code SkillLifecycleProjectionService#canManage} 逐字同义（同一组入参、
     * 同一个 {@link NamespaceRole} 判定）。匿名调用方一律 {@code false}。
     */
    private boolean canManage(Plugin plugin, String currentUserId, Map<Long, NamespaceRole> userNsRoles) {
        if (currentUserId == null) {
            return false;
        }
        Map<Long, NamespaceRole> roles = userNsRoles != null ? userNsRoles : Map.of();
        NamespaceRole role = roles.get(plugin.getNamespaceId());
        return plugin.getOwnerId().equals(currentUserId)
                || role == NamespaceRole.ADMIN
                || role == NamespaceRole.OWNER;
    }

    private PluginVersion resolvePublishedVersion(Plugin plugin) {
        return pluginVersionRepository.findPublishedByPluginIdIn(List.of(plugin.getId())).stream()
                .max(PUBLISHED_RECENCY)
                .orElse(null);
    }

    /**
     * 只把比已上架版本更新的非 PUBLISHED / 非 YANKED 版本当作进行中的工作版本；
     * 早于上架版本的拒绝 / 待审历史视为已结算，不参与筛选。
     */
    private PluginVersion resolveNewerNonPublishedVersion(Plugin plugin, PluginVersion publishedVersion) {
        return resolveNewerNonPublishedVersion(pluginVersionRepository.findByPluginId(plugin.getId()), publishedVersion);
    }

    /**
     * 单插件与整页投影共用的规则实现：只把比已上架版本更新的非 PUBLISHED / 非 YANKED 版本当作在途工作版本。
     * 两处若各写一遍，列表与详情的徽标迟早会分叉。
     */
    private PluginVersion resolveNewerNonPublishedVersion(List<PluginVersion> versions,
                                                         PluginVersion publishedVersion) {
        return versions.stream()
                .filter(version -> version.getStatus() != PluginVersionStatus.PUBLISHED
                        && version.getStatus() != PluginVersionStatus.YANKED)
                .filter(version -> publishedVersion == null || RECENCY.compare(version, publishedVersion) > 0)
                .max(RECENCY)
                .orElse(null);
    }

    private VersionProjection toProjection(PluginVersion version, Diagnostics diagnostics) {
        if (version == null) {
            return null;
        }
        PluginMetadata metadata = null;
        if (version.getParsedMetadataJson() != null) {
            try {
                metadata = metadataReader.readValue(version.getParsedMetadataJson());
            } catch (java.io.IOException ignored) {
                // Legacy versions can have no usable snapshot; keep the existing container fallback.
            }
        }
        PluginPublicationTask task = diagnostics.publicationOf(version.getId());
        PluginBuildTask build = diagnostics.buildOf(version.getId());
        return new VersionProjection(
                version.getId(),
                version.getVersion(),
                version.getStatus().name(),
                version.getParsedMetadataJson(),
                metadata == null ? null : metadata.displayName(),
                metadata == null ? null : metadata.shortDescription(),
                task == null ? null : task.getAttemptCount(),
                task == null ? null : task.getLastErrorCode(),
                build == null ? null : build.getAttemptCount(),
                version.getBuildError());
    }

    /**
     * 在途诊断的两张表；空表比 {@code null} 更好用，调用方不必判空。
     */
    private record Diagnostics(Map<Long, PluginPublicationTask> publication,
                               Map<Long, PluginBuildTask> build) {

        static final Diagnostics EMPTY = new Diagnostics(Map.of(), Map.of());

        PluginPublicationTask publicationOf(Long versionId) {
            return versionId == null ? null : publication.get(versionId);
        }

        PluginBuildTask buildOf(Long versionId) {
            return versionId == null ? null : build.get(versionId);
        }
    }

    /**
     * 一次性取回本批版本的在途诊断。
     *
     * <p>代发诊断只有 {@code PUBLISHING} / {@code PUBLISH_FAILED} 才有；构建诊断同样只在
     * {@code BUILDING} / {@code BUILD_FAILED} 期间有意义，其余状态不发查询——列表页上
     * 在途版本通常是零个。
     */
    private Diagnostics loadDiagnostics(List<PluginVersion> versions) {
        List<Long> publishing = versions.stream()
                .filter(Objects::nonNull)
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHING
                        || version.getStatus() == PluginVersionStatus.PUBLISH_FAILED)
                .map(PluginVersion::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<Long> building = versions.stream()
                .filter(Objects::nonNull)
                .filter(version -> version.getStatus() == PluginVersionStatus.BUILDING
                        || version.getStatus() == PluginVersionStatus.BUILD_FAILED)
                .map(PluginVersion::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (publishing.isEmpty() && building.isEmpty()) {
            return Diagnostics.EMPTY;
        }
        Map<Long, PluginPublicationTask> publication = new HashMap<>();
        if (!publishing.isEmpty()) {
            for (PluginPublicationTask task : publicationTasks.findByVersionIdIn(publishing)) {
                publication.put(task.getPluginVersionId(), task);
            }
        }
        Map<Long, PluginBuildTask> build = new HashMap<>();
        if (!building.isEmpty()) {
            for (PluginBuildTask task : buildTasks.findByVersionIdIn(building)) {
                build.put(task.getPluginVersionId(), task);
            }
        }
        return new Diagnostics(publication, build);
    }
}
