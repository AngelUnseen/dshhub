package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.index.DshIndexSource;
import com.scb.dshhub.domain.plugin.index.PluginInstallDocTemplate;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService.Projection;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService.VersionProjection;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.dto.PluginPresentationResponse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件详情、版本列表与安装目标的唯一查询入口（design §7.2.1、§4.5）。
 *
 * <p>四条硬约束：
 * <ol>
 *   <li><b>可见性</b>只走 {@link PluginVisibilityChecker}（与技能侧同一判定器）；详情页 403（"你看不了"）与
 *       404（"没有这个东西"）是两套语义，不合并——前者抛 {@link DomainForbiddenException}，
 *       后者抛 {@link DomainNotFoundException}；{@code /dsh/*} 一律 404；</li>
 *   <li><b>分发来源</b>只走 {@link PluginDistributionSourceResolver} 的同一个方法；
 *       这里允许一个 60s 只读缓存，且缓存只落在这一处调用点（§8.1.1「详情页复用」）；</li>
 *   <li>安装提示词由<b>前端</b>按 {@code packageName} + 最新 {@code PUBLISHED} 版本组装，
 *       服务端只下发这两个事实字段，不再渲染整句；</li>
 *   <li>{@code versions[]} 只读历史，不含逐版本提示词 / 安装路径；且<b>不内联在详情里</b>，
 *       由 {@link #listVersions} 单独提供（与技能侧 {@code GET /versions} 同形）。</li>
 * </ol>
 */
@Service
public class PluginQueryService {

    private static final Logger log = LoggerFactory.getLogger(PluginQueryService.class);

    /** 详情页来源判定的只读缓存时长（design §8.1.1：仅此调用点允许 60s）。 */
    private static final Duration SOURCE_CACHE_TTL = Duration.ofSeconds(60);

    /**
     * 安装目标：{@code /dsh/install/**} 渲染所需的全部输入。
     *
     * @param plugin 插件聚合
     * @param version 精确版本（已确认 {@code PUBLISHED}）
     * @param source 分发来源判定结果
     * @param namespaceSlug 空间 slug
     */
    public record InstallTarget(Plugin plugin, PluginVersion version, DshIndexSource source,
                                String namespaceSlug) {
    }

    /**
     * 详情投影：与技能侧 {@code SkillQueryService.SkillDetailDTO} 同一分工。
     *
     * <p>查询服务只产出"资源本身"的字段，<b>不含</b> {@code labels} 与 {@code webUrl}：
     * 标签是挂载关系、由控制器调标签应用服务取回（与 {@code GET /labels} 共用同一实现），
     * 详情页 URL 由控制器按已解析到的 namespace / slug 拼（技能侧同样在控制器里用
     * {@code SkillWebUrls} 生成）。
     *
     * @param id 插件 id；控制器用它取标签
     * @param namespace 空间 slug
     * @param slug 插件 slug
     * @param packageName npm 包名
     * @param displayName 展示名
     * @param summary 一句话简介
     * @param activeAvatarId 图标对象键；DTO 只持存储标识，绝对 URL 由控制器换出
     *        （与技能侧 {@code activeAvatarId} → {@code avatarUrl} 同位置同分工）
     * @param ownerId 作者用户 id
     * @param ownerDisplayName 作者展示名；账号缺失为 {@code null}
     * @param visibility 可见范围
     * @param promptCopyCount 提示词复制次数
     * @param npmRegistry 已上架版本解析出的 registry（提示词命令与受限手工命令共用；未上架或无来源为 {@code null}）
     * @param gitUrl Git 来源的仓库地址
     * @param gitCommit Git 来源锁定的 commit
     * @param manualInstallCommand 受限版本的手工安装命令
     * @param canManageLifecycle 调用方能否管理该插件
     * @param status 插件状态
     * @param hidden 是否被平台隐藏
     * @param headlineVersion 页面应当展示的版本：已上架优先，无上架版本时是作者预览那份
     * @param publishedVersion 最新已上架版本快照
     * @param resolutionMode 本次响应的解析口径
     * @param ownerPreviewVersion 作者预览的版本快照
     * @param ownerPreviewReviewComment 作者预览版本的审核驳回意见；未驳回为 {@code null}
     *        （与技能侧同名字段同源：审核任务上的 {@code reviewComment}）
     *
     * <p>版本三件套直接承载领域投影 {@link VersionProjection}，不在这里转成响应快照——
     * DTO 只回答"该给谁看哪一版"，摊平成 API 契约是控制器的事（与技能侧 {@code SkillDetailDTO}
     * 同一分工：领域投影出域，控制器做最后一步装配）。
     */
    /**
     * 详情装配的中间形态，字段顺序与技能侧 {@code SkillQueryService.SkillDetailDTO} 逐位对齐：
     * 共同字段按技能侧次序排列，插件独有的安装与来源字段作为一整块收尾
     * （技能侧安装信息由前端拼装，没有对应字段）。
     */
    public record PluginDetailDTO(Long id,
                                  String slug,
                                  String displayName,
                                  String ownerId,
                                  String ownerDisplayName,
                                  String summary,
                                  String visibility,
                                  String status,
                                  Long promptCopyCount,
                                  boolean hidden,
                                  Long namespaceId,
                                  boolean canManageLifecycle,
                                  VersionProjection headlineVersion,
                                  VersionProjection publishedVersion,
                                  VersionProjection ownerPreviewVersion,
                                  String ownerPreviewReviewComment,
                                  String resolutionMode,
                                  String activeAvatarId,
                                  boolean ownerReadOnly,
                                  String packageName,
                                  String npmRegistry,
                                  String gitUrl,
                                  String gitCommit,
                                  String manualInstallCommand) {
    }

    private final PluginRepository pluginRepository;
    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final com.scb.dshhub.storage.ObjectStorageService objectStorage;
    private final NamespaceRepository namespaceRepository;
    private final PluginDistributionSourceResolver pluginDistributionSourceResolver;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;
    private final PluginIconStorePort pluginIconStorePort;
    private final Clock clock;
    private final PluginOwnerDisplayNames pluginOwnerDisplayNames;
    private final PluginLifecycleProjectionService pluginLifecycleProjectionService;
    private final ReviewTaskRepository reviewTaskRepository;
    private final PluginVisibilityChecker pluginVisibilityChecker;
    private final PluginOwnerAccessPolicy ownerAccess;

    /** 只读来源缓存：key = {@code name@version}，TTL 60s。 */
    private final ConcurrentHashMap<String, CachedSource> sourceCache = new ConcurrentHashMap<>();

    private record CachedSource(DshIndexSource source, Instant expiresAt) {
    }

    public PluginQueryService(PluginRepository pluginRepository,
                              PluginVersionRepository pluginVersionRepository,
                              PluginFileRepository pluginFileRepository,
                              com.scb.dshhub.storage.ObjectStorageService objectStorage,
                              NamespaceRepository namespaceRepository,
                              PluginDistributionSourceResolver pluginDistributionSourceResolver,
                              PluginPublicUrlBuilder pluginPublicUrlBuilder,
                              PluginIconStorePort pluginIconStorePort,
                              Clock clock,
                              PluginOwnerDisplayNames pluginOwnerDisplayNames,
                              PluginLifecycleProjectionService pluginLifecycleProjectionService,
                              ReviewTaskRepository reviewTaskRepository,
                              PluginVisibilityChecker pluginVisibilityChecker,
                              PluginOwnerAccessPolicy ownerAccess) {
        this.pluginRepository = pluginRepository;
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.objectStorage = objectStorage;
        this.namespaceRepository = namespaceRepository;
        this.pluginDistributionSourceResolver = pluginDistributionSourceResolver;
        this.pluginPublicUrlBuilder = pluginPublicUrlBuilder;
        this.pluginIconStorePort = pluginIconStorePort;
        this.clock = clock;
        this.pluginLifecycleProjectionService = pluginLifecycleProjectionService;
        this.reviewTaskRepository = reviewTaskRepository;
        this.pluginOwnerDisplayNames = pluginOwnerDisplayNames;
        this.pluginVisibilityChecker = pluginVisibilityChecker;
        this.ownerAccess = ownerAccess;
    }

    /**
     * 获取插件详情
     */
    public PluginDetailDTO getPluginDetail(String namespaceSlug, String pluginSlug,
                                           String userId,
                                           Map<Long, NamespaceRole> namespaceRoles) {
        return getPluginDetailInternal(namespaceSlug, pluginSlug, userId, namespaceRoles, Set.of());
    }

    /**
     * 详情装配：与技能侧 {@code SkillQueryService#getSkillDetailInternal} 同一条流水线——
     * 解析空间 → 解析插件 → 归档闸门 → 可见性闸门 → 生命周期投影 → 装配投影。
     */
    private PluginDetailDTO getPluginDetailInternal(
            String namespaceSlug,
            String pluginSlug,
            String userId,
            Map<Long, NamespaceRole> namespaceRoles,
            Set<String> platformRoles) {
        Namespace namespace = findNamespace(namespaceSlug);
        Plugin plugin = resolveVisiblePlugin(namespace.getId(), pluginSlug, userId);

        if (namespace.getStatus() == NamespaceStatus.ARCHIVED
                && !isNamespaceMember(namespace.getId(), userId, namespaceRoles)) {
            throw new DomainForbiddenException("error.namespace.archived", namespaceSlug);
        }

        if (!pluginVisibilityChecker.canAccess(plugin, userId, namespaceRoles, platformRoles)) {
            throw new DomainForbiddenException("error.plugin.access.denied", pluginSlug);
        }

        Projection projection = pluginLifecycleProjectionService.projectForViewer(plugin, userId, namespaceRoles);
        VersionProjection headlineVersion = projection.headlineVersion();
        VersionProjection publishedVersion = projection.publishedVersion();
        VersionProjection ownerPreviewVersion = projection.ownerPreviewVersion();
        String ownerPreviewReviewComment = ownerPreviewReviewComment(ownerPreviewVersion);
        String ownerDisplayName = blankToNull(pluginOwnerDisplayNames.resolveOne(plugin.getOwnerId()));

        // 安装信息与 Git 溯源都挂在版本行上：一行版本都没有时照常返回详情（与技能侧同口径），
        // 页面按 resolutionMode 自己渲染草稿态。
        PluginVersion headline = headlineVersion == null ? null
                : pluginVersionRepository.findById(headlineVersion.id()).orElse(null);
        boolean published = publishedVersion != null && headline != null;
        // 「已上架」决定安装字段是否下发；「完全公开」只影响手工命令（公开侧走安装提示词）。
        boolean publiclyVisible = pluginVisibilityChecker.canAccess(plugin, null, Map.of(), Set.of());
        boolean gitSource = headline != null && headline.getSourceType() == PluginSourceType.GIT;
        String version = published ? headline.getVersion() : null;
        // registry 对所有已上架版本都解析：内网源的包不显式带 `--registry` 会装到公网同名包或直接 404，
        // 因此前端拼提示词命令时也要用它（不再只服务于受限插件的手工命令）。
        Optional<DshIndexSource> installSource = published
                ? resolveSource(plugin.getPackageName(), headline)
                : Optional.empty();
        // 受限范围打不开公开安装文档（{@code /dsh/install/**} 匿名一律 404），才额外给手工命令。
        // 来源收敛为 npm 后只有一种命令形态，不再按 git/npm 分支。
        String manualInstallCommand = published && !publiclyVisible && installSource.isPresent()
                ? PluginInstallDocTemplate.command(plugin.getPackageName(), version)
                : null;
        boolean isReadOnly = ownerAccess.isReadOnly(plugin, userId, platformRoles);

        return new PluginDetailDTO(
                plugin.getId(),
                plugin.getSlug(),
                plugin.getDisplayName(),
                plugin.getOwnerId(),
                ownerDisplayName,
                plugin.getSummary(),
                plugin.getVisibility().name(),
                plugin.getStatus().name(),
                plugin.getPromptCopyCount(),
                plugin.isHidden(),
                namespace.getId(),
                canManageRestrictedPlugin(plugin, userId, namespaceRoles)
                        && !isReadOnly,
                headlineVersion,
                publishedVersion,
                ownerPreviewVersion,
                ownerPreviewReviewComment,
                projection.resolutionMode().name(),
                plugin.getActiveAvatarId(),
                isReadOnly,
                plugin.getPackageName(),
                installSource.map(DshIndexSource::registry).orElse(null),
                gitSource ? headline.getGitUrl() : null,
                gitSource ? headline.getGitCommit() : null,
                manualInstallCommand);
    }

    /**
     * 读取指定版本的概述正文（README）。
     *
     * <p>端点形状与技能侧完全同形：{@code GET /{ns}/{slug}/versions/{version}/file?path=README.md}
     * （见 {@code SkillController#getFileContent}），取数口径也与技能侧
     * {@code SkillQueryService#getFileContentByVersionId} 一致：按 {@code plugin_file} 行找到该文件的
     * 冻结对象（{@code storage_key}）再读正文，版本行上不再另存一份快照。因此：
     * <ul>
     *   <li>{@code path} 必须是包根 README 的候选名字（与 {@code PackageEntries#findReadme} 同一组，
     *       大小写不敏感），其余路径一律按「文件不存在」回 404——不假装能读任意文件；</li>
     *   <li>正文按 {@code PluginPackageInspector#MAX_README_CHARS} 截断，与入库时的口径一致；</li>
     *   <li>版本不可见（未上架且调用方管不了）时与技能侧 {@code assertPreviewAccessible} 同口径回 400。</li>
     * </ul>
     *
     * <p>权限与详情同一套闸门且同序（空间 → 插件 → 归档 → 可见性），能拿到正文的人与能看到详情的人
     * 是同一批人。
     *
     * @return README 正文；包内没有 README 时为 {@code empty}，控制器据此回 204，前端按「无 README」
     *         空态渲染，不编内容
     */
    @Transactional(readOnly = true)
    public Optional<String> readPluginFile(String namespaceSlug,
                                           String pluginSlug,
                                           String version,
                                           String path,
                                           String userId,
                                           Map<Long, NamespaceRole> namespaceRoles,
                                           Set<String> platformRoles) {
        PluginVersion versionRow = assertVersionReadable(namespaceSlug, pluginSlug, version, userId,
                namespaceRoles, platformRoles);
        if (!isReadmePath(path)) {
            throw new DomainNotFoundException("error.plugin.fileNotFound", path);
        }
        return findReadmeFile(versionRow.getId()).flatMap(this::readFileContent);
    }

    /**
     * 在包内文件中定位 README：候选顺序与 {@code PackageEntries#findReadme} 同一组，
     * 并同样兼容「根目录直放」与「多一层顶层目录」两种打包习惯。
     */
    private Optional<PluginFile> findReadmeFile(Long versionId) {
        List<PluginFile> files = pluginFileRepository.findByVersionId(versionId);
        for (String candidate : PackageEntries.readmeCandidates()) {
            Optional<PluginFile> exact = files.stream()
                    .filter(file -> file.getFilePath().equals(candidate))
                    .findFirst();
            if (exact.isPresent()) {
                return exact;
            }
            Optional<PluginFile> nested = files.stream()
                    .filter(file -> file.getFilePath().endsWith("/" + candidate))
                    .filter(file -> file.getFilePath().indexOf('/') == file.getFilePath().length() - candidate.length() - 1)
                    .findFirst();
            if (nested.isPresent()) {
                return nested;
            }
        }
        return Optional.empty();
    }

    /** 读冻结对象；对象缺失按「文件不存在」处理，与技能侧 {@code findFile} 同口径。 */
    private Optional<String> readFileContent(PluginFile file) {
        if (!objectStorage.exists(file.getStorageKey())) {
            throw new DomainNotFoundException("error.plugin.fileNotFound", file.getFilePath());
        }
        int limit = PluginPackageInspector.MAX_README_CHARS;
        try (InputStream content = objectStorage.getObject(file.getStorageKey())) {
            String text = new String(content.readNBytes(limit * 4 + 4), StandardCharsets.UTF_8);
            return Optional.of(text.length() <= limit ? text : text.substring(0, limit));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read plugin file content", e);
        }
    }

    /**
     * 读取指定版本冻结的展示覆盖（自定义简介 / 概览）。
     *
     * <p>与 {@link #readPluginFile} 复用同一套权限闸门：能读正文的人才能读这份覆盖，
     * 未上架版本同样只对能管理的人开放。返回值只来自该版本的 {@code sourcePayload.presentation}，
     * 不回落到当前包内容——「这个版本当时写了什么」是版本事实，不是现在的包事实。
     *
     * @return 该版本的自定义简介与概览；没有覆盖的字段为 {@code null}
     */
    @Transactional(readOnly = true)
    public PluginPresentationResponse readPluginPresentation(String namespace, String slug,
            String version, String actor, Map<Long, NamespaceRole> roles, Set<String> platformRoles) {
        PluginVersion row = assertVersionReadable(namespace, slug, version, actor, roles, platformRoles);
        Map<String, String> presentation = PluginSubmitPayload.presentation(row.getSourcePayload());
        return new PluginPresentationResponse(presentation.get("shortDescription"), presentation.get("overview"));
    }

    /** Effective version overview from its frozen metadata, without the README fallback. */
    @Transactional(readOnly = true)
    public PluginPresentationResponse readPluginDetailOverview(String namespace, String slug,
            String version, String actor, Map<Long, NamespaceRole> roles, Set<String> platformRoles) {
        PluginVersion row = assertVersionReadable(namespace, slug, version, actor, roles, platformRoles);
        PluginMetadata metadata = PluginMetadataJson.fromJson(row.getParsedMetadataJson());
        String overview = metadata == null ? null
                : metadata.overviewOverride() != null ? metadata.overviewOverride() : metadata.packageOverview();
        return new PluginPresentationResponse(null, overview);
    }

    /** Authorize a detail-page file request before any entries or stored file is opened. */
    @Transactional(readOnly = true)
    public PluginVersion readableFileVersion(String namespace, String slug, String version,
            String actor, Map<Long, NamespaceRole> roles, Set<String> platformRoles) {
        return assertVersionReadable(namespace, slug, version, actor, roles, platformRoles);
    }

    /**
     * 版本的读权限闸门：空间 → 插件 → 归档 → 可见性 → 版本可见性，与详情同序。
     *
     * <p>正文（README）与展示覆盖都走这一处，避免两条读路径各写一份判据而漂移。
     */
    private PluginVersion assertVersionReadable(String namespaceSlug,
                                                String pluginSlug,
                                                String version,
                                                String userId,
                                                Map<Long, NamespaceRole> namespaceRoles,
                                                Set<String> platformRoles) {
        Namespace namespace = findNamespace(namespaceSlug);
        Plugin plugin = resolveVisiblePlugin(namespace.getId(), pluginSlug, userId);

        if (namespace.getStatus() == NamespaceStatus.ARCHIVED
                && !isNamespaceMember(namespace.getId(), userId, namespaceRoles)) {
            throw new DomainForbiddenException("error.namespace.archived", namespaceSlug);
        }
        if (!pluginVisibilityChecker.canAccess(plugin, userId, namespaceRoles, platformRoles)) {
            throw new DomainForbiddenException("error.plugin.access.denied", pluginSlug);
        }

        PluginVersion versionRow = pluginVersionRepository
                .findByPluginIdAndVersion(plugin.getId(), version)
                .orElseThrow(() -> new DomainNotFoundException("error.plugin.version.notFound", version));
        // 与技能侧 assertPreviewAccessible 同口径：已上架版本人人可读，其余版本只有能管理的人可读。
        if (versionRow.getStatus() != PluginVersionStatus.PUBLISHED
                && !canManageRestrictedPlugin(plugin, userId, namespaceRoles)) {
            throw new DomainBadRequestException("error.plugin.version.notPublished", version);
        }
        return versionRow;
    }

    /**
     * 包根 README 的候选文件名，与 {@code PackageEntries#readmeCandidates} 同一组规则（大小写不敏感，
     * 只认包根一层）；{@code path} 只允许这一组名字，避免把「读 README」伪装成「读任意文件」。
     */
    private static boolean isReadmePath(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String normalized = path.strip();
        // 只认包根：带目录分隔符、或以 / 开头的一律不是 README（与快照的取数位置一致）。
        if (normalized.indexOf('/') >= 0 || normalized.indexOf('\\') >= 0) {
            return false;
        }
        return PackageEntries.readmeCandidates().stream().anyMatch(name -> name.equalsIgnoreCase(normalized));
    }

    /**
     * 获取插件详情
     */
    public PluginDetailDTO getPluginDetail(String namespaceSlug, String pluginSlug,
                                           String userId,
                                           Map<Long, NamespaceRole> namespaceRoles,
                                           Set<String> platformRoles) {
        return getPluginDetailInternal(namespaceSlug, pluginSlug, userId, namespaceRoles, platformRoles);
    }

    /**
     * 审核驳回意见：与技能侧 {@code resolveOwnerPreviewReviewComment} 同一取值口径——
     * 只有作者预览那一份处于 {@code REJECTED} 时才有意见，取自审核任务上的 {@code reviewComment}。
     */
    private String ownerPreviewReviewComment(VersionProjection ownerPreviewVersion) {
        if (ownerPreviewVersion == null || !PluginVersionStatus.REJECTED.name().equals(ownerPreviewVersion.status())) {
            return null;
        }
        return reviewTaskRepository.findBySubjectTypeAndSubjectVersionIdAndStatus(
                        ReviewSubjectType.PLUGIN_VERSION, ownerPreviewVersion.id(), ReviewTaskStatus.REJECTED)
                .map(task -> blankToNull(task.getReviewComment()))
                .orElse(null);
    }

    /**
     * 列出可见版本
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方用户 id
     * @param userNsRoles 调用方的 {@code namespaceId → role} 表
     * @param pageable 分页参数
     * @return 当页版本行；总数为调用方可见的全部版本数
     */
    @Transactional(readOnly = true)
    public Page<PluginVersion> listVersions(String namespaceSlug,
                                            String pluginSlug,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            Pageable pageable) {
        Namespace namespace = findNamespace(namespaceSlug);
        Plugin plugin = resolveVisiblePlugin(namespace.getId(), pluginSlug, userId);
        assertPublishedAccessible(namespace, plugin, userId, userNsRoles);

        Comparator<PluginVersion> newestFirst = Comparator
                .comparing(PluginVersion::getPublishedAt,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PluginVersion::getCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PluginVersion::getId, Comparator.reverseOrder());
        List<PluginVersion> visibleVersions;
        if (canManageRestrictedPlugin(plugin, userId, userNsRoles)) {
            visibleVersions = pluginVersionRepository.findByPluginId(plugin.getId()).stream()
                    .sorted(Comparator
                            .comparingInt((PluginVersion version) ->
                                    lifecycleListPriority(version.getStatus()))
                            .thenComparing(newestFirst))
                    .toList();
        } else {
            visibleVersions = pluginVersionRepository
                    .findByPluginIdAndStatus(plugin.getId(), PluginVersionStatus.PUBLISHED).stream()
                    .sorted(newestFirst)
                    .toList();
        }

        // Filter and order the complete visible result before pagination.
        int start = Math.min((int) pageable.getOffset(), visibleVersions.size());
        int end = Math.min(start + pageable.getPageSize(), visibleVersions.size());
        List<PluginVersion> pageContent = visibleVersions.subList(start, end);

        return new PageImpl<>(pageContent, pageable, visibleVersions.size());
    }

    /**
     * 该页版本行的分发来源类型
     *
     * @param versions 同一插件的版本行（{@link #listVersions} 的当页结果）
     * @return 版本 id → 来源类型；未上架或判定不可用的行不在表中（缺值即"来源未知"）
     */
    @Transactional(readOnly = true)
    public Map<Long, String> versionSourceTypes(List<PluginVersion> versions) {
        if (versions.isEmpty()) {
            return Map.of();
        }
        // 版本行取自 listVersions，插件行必然存在；读不到就当"来源未知"，不让一个展示字段把只读接口打成 500。
        return pluginRepository.findById(versions.getFirst().getPluginId())
                .map(plugin -> sourceTypesOf(plugin, versions))
                .orElseGet(Map::of);
    }

    private Map<Long, String> sourceTypesOf(Plugin plugin, List<PluginVersion> versions) {
        Map<Long, String> sourceTypes = new HashMap<>();
        for (PluginVersion version : versions) {
            String sourceType = version.getStatus() == PluginVersionStatus.PUBLISHED
                    ? resolveSource(plugin.getPackageName(), version).map(DshIndexSource::type).orElse(null)
                    : null;
            if (sourceType != null) {
                sourceTypes.put(version.getId(), sourceType);
            }
        }
        return sourceTypes;
    }

    /**
     * 安装文档的目标解析（{@code /dsh/install/**}）。
     *
     * <p>{@code version} 为空表示旧路径别名（最新 {@code PUBLISHED}）——直接 200 返回最新内容，
     * 不做 302；精确版本必须是该插件的 {@code PUBLISHED} 版本，{@code YANKED} 一律 404 且不重定向
     * （重定向会让用户装到"这份提示词没承诺过的版本"）。
     *
     * <p>只有两态（命中 / 未命中），所以用 {@link Optional}：{@code /dsh/*} 只有匿名调用方，
     * 不可见一律按不存在处理，不存在"403"这一分支。
     *
     * @return 安装目标；不存在 / 未上架 / 受限范围 / 来源不可判定一律为空（调用方 404）
     */
    @Transactional(readOnly = true)
    public Optional<InstallTarget> findInstallTarget(String namespaceSlug, String pluginSlug, String version) {
        Optional<Namespace> namespace = namespaceRepository.findBySlug(namespaceSlug);
        if (namespace.isEmpty()) {
            return Optional.empty();
        }
        Optional<Plugin> plugin = findPublishedPlugin(namespace.get().getId(), pluginSlug);
        if (plugin.isEmpty()) {
            return Optional.empty();
        }
        // /dsh/* 只有匿名调用方：公开可见以外一律 404（与详情页 403 是两套语义，不合并）。
        if (!pluginVisibilityChecker.canAccess(plugin.get(), null, Map.of(), Set.of())) {
            return Optional.empty();
        }
        List<PluginVersion> history = history(plugin.get().getId());
        Optional<PluginVersion> target = version == null || version.isBlank()
                ? latestPublished(history)
                : history.stream()
                        .filter(candidate -> candidate.getStatus() == PluginVersionStatus.PUBLISHED)
                        .filter(candidate -> candidate.getVersion().equals(version))
                        .findFirst();
        if (target.isEmpty()) {
            return Optional.empty();
        }
        Optional<DshIndexSource> source = resolveSource(plugin.get().getPackageName(), target.get());
        if (source.isEmpty()) {
            // 来源判定暂不可用：安装文档无法给出确定的安装路径，按 404 处理（绝不猜）。
            log.warn("Install doc source is unavailable for {}@{}", plugin.get().getPackageName(),
                    target.get().getVersion());
            return Optional.empty();
        }
        return Optional.of(new InstallTarget(plugin.get(), target.get(), source.get(), namespaceSlug));
    }

    /**
     * 分发来源判定结果（只读缓存 60s，且**只有这一处**允许缓存）。
     *
     * @param packageName npm 包名
     * @param version 版本行
     * @return 判定结果；{@code Unavailable} 时为空
     */
    public Optional<DshIndexSource> resolveSource(String packageName, PluginVersion version) {
        if (packageName == null || version == null) {
            return Optional.empty();
        }
        String key = packageName + "@" + version.getVersion();
        Instant now = Instant.now(clock);
        CachedSource cached = sourceCache.get(key);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return Optional.ofNullable(cached.source());
        }
        ProbeContext ctx = new ProbeContext(Duration.ofSeconds(2), 1, clock);
        DistributionSource resolved = pluginDistributionSourceResolver.resolve(packageName, version, ctx);
        DshIndexSource source = switch (resolved) {
            case DistributionSource.Npm npm -> DshIndexSource.npm(npm.registryUrl());
            case DistributionSource.Unavailable unavailable -> {
                log.debug("Distribution source unavailable for {}: {}", key, unavailable.reasonCode());
                yield null;
            }
        };
        if (source != null) {
            sourceCache.put(key, new CachedSource(source, now.plus(SOURCE_CACHE_TTL)));
        }
        return Optional.ofNullable(source);
    }

    /** 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）。 */
    public String avatarUrl(String activeAvatarId) {
        if (activeAvatarId == null || activeAvatarId.isBlank()) {
            return null;
        }
        if (!pluginIconStorePort.find(activeAvatarId).isPresent()) {
            return null;
        }
        return pluginPublicUrlBuilder.resolve(activeAvatarId);
    }

    /**
     * 管理者视角的版本顺序：与技能侧 {@code SkillQueryService#lifecycleListPriority} 同一优先级、
     * 同一写法，插件多出的几个状态插在语义相邻的位置（{@code BUILDING} 等同"构建中"，
     * {@code PUBLISHING} 等同"上架中"，{@code BUILD_FAILED} / {@code PUBLISH_FAILED} /
     * {@code REJECTED} 同为"需要人看一眼的失败结果"）。
     *
     * <p>{@code BUILDING} 与 {@code SCANNING} 同档：两者都是「机器正在干活，界面上等一会儿」，
     * 谁先谁后只影响同一时刻两条在途版本的排列，不影响语义。
     */
    private int lifecycleListPriority(PluginVersionStatus status) {
        if (status == PluginVersionStatus.PUBLISHED) {
            return 0;
        }
        if (status == PluginVersionStatus.SCANNING) {
            return 1;
        }
        if (status == PluginVersionStatus.BUILDING) {
            return 1;
        }
        if (status == PluginVersionStatus.SCAN_FAILED) {
            return 1;
        }
        if (status == PluginVersionStatus.UPLOADED) {
            return 2;
        }
        if (status == PluginVersionStatus.PUBLISHING) {
            return 2;
        }
        if (status == PluginVersionStatus.REJECTED) {
            return 3;
        }
        if (status == PluginVersionStatus.PUBLISH_FAILED) {
            return 3;
        }
        if (status == PluginVersionStatus.BUILD_FAILED) {
            return 3;
        }
        if (status == PluginVersionStatus.PENDING_REVIEW) {
            return 4;
        }
        if (status == PluginVersionStatus.DRAFT) {
            return 5;
        }
        if (status == PluginVersionStatus.YANKED) {
            return 5;
        }
        return 3;
    }

    /** 版本历史：{@code PUBLISHED} 与 {@code YANKED} 两种已对外存在过的状态，按上架时间倒序。 */
    private List<PluginVersion> history(Long pluginId) {
        List<PluginVersion> all = pluginVersionRepository.findByPluginId(pluginId);
        return all.stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .sorted(Comparator
                        .comparing(PluginVersion::getPublishedAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(PluginVersion::getId, Comparator.reverseOrder()))
                .toList();
    }

    private Optional<PluginVersion> latestPublished(List<PluginVersion> history) {
        return history.stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED)
                .max(Comparator.comparing(PluginVersion::getPublishedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    private Optional<Plugin> findPublishedPlugin(Long namespaceId, String pluginSlug) {
        return pluginRepository.findByNamespaceIdAndSlug(namespaceId, pluginSlug)
                .filter(Plugin::isPublished);
    }

    /** 空间解析：与技能侧 {@code SkillQueryService#findNamespace} 同位置、同作用。 */
    private Namespace findNamespace(String slug) {
        return namespaceRepository.findBySlug(slug)
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.slug.notFound", slug));
    }

    /**
     * 插件解析：与技能侧 {@code resolveVisibleSkill} 同位置——只负责"存在性"，
     * 以及"从未上架只有作者本人看得到"（其余按不存在处理，不泄漏存在性）；权限交给
     * {@link #assertPublishedAccessible} 统一裁决。
     */
    private Plugin resolveVisiblePlugin(Long namespaceId, String pluginSlug, String userId) {
        Plugin plugin = pluginRepository.findByNamespaceIdAndSlug(namespaceId, pluginSlug)
                .orElseThrow(() -> notFound(pluginSlug));
        if (!plugin.isPublished() && !isOwner(plugin, userId)) {
            // 技能侧同义：没有已上架版本时只放行作者，空间管理员也不例外。
            throw notFound(pluginSlug);
        }
        return plugin;
    }

    /**
     * 可见性裁决
     */
    private void assertPublishedAccessible(
            Namespace namespace,
            Plugin plugin,
            String currentUserId,
            Map<Long, NamespaceRole> userNsRoles) {
        assertPublishedAccessible(namespace, plugin, currentUserId, userNsRoles, Set.of());
    }

    /**
     * 可见性裁决
     */
    private void assertPublishedAccessible(Namespace namespace,
                                           Plugin plugin,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           Set<String> platformRoles) {
        if (namespace.getStatus() == NamespaceStatus.ARCHIVED
                && !isNamespaceMember(namespace.getId(), userId, userNsRoles)) {
            throw new DomainForbiddenException("error.namespace.archived", namespace.getSlug());
        }
        if (plugin.getStatus() != PluginStatus.ACTIVE && !canManageRestrictedPlugin(plugin, userId, userNsRoles)) {
            throw new DomainForbiddenException("error.plugin.access.denied", plugin.getSlug());
        }
        if (plugin.isHidden() && !canManageRestrictedPlugin(plugin, userId, userNsRoles)) {
            throw new DomainForbiddenException("error.plugin.access.denied", plugin.getSlug());
        }
        if (!pluginVisibilityChecker.canAccess(plugin, userId, userNsRoles, platformRoles)) {
            throw new DomainForbiddenException("error.plugin.access.denied", plugin.getSlug());
        }
    }

    private boolean canManageRestrictedPlugin(Plugin plugin, String userId, Map<Long, NamespaceRole> userNsRoles) {
        if (userId == null) {
            return false;
        }
        NamespaceRole role = userNsRoles.get(plugin.getNamespaceId());
        return plugin.getOwnerId().equals(userId)
                || role == NamespaceRole.ADMIN
                || role == NamespaceRole.OWNER;
    }

    private boolean isOwner(Plugin plugin, String userId) {
        return userId != null && userId.equals(plugin.getOwnerId());
    }

    private boolean isNamespaceMember(Long namespaceId, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return userId != null && userNsRoles.containsKey(namespaceId);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 详情 / 版本列表的 404。
     *
     * <p>错误码带插件 slug，与技能侧 {@code error.skill.notFound} 同形——页面把服务端消息直接展示时，
     * "未找到插件: xxx" 比笼统的 "Resource not found" 可定位。
     */
    private static DomainNotFoundException notFound(String pluginSlug) {
        return new DomainNotFoundException("error.plugin.notFound", pluginSlug);
    }

    /** 供市场页统计使用：索引单行状态里的 {@code gen}（不含内容）。 */
    public static long generationOf(PluginIndexState state) {
        return state == null ? 0L : state.getGen();
    }
}
