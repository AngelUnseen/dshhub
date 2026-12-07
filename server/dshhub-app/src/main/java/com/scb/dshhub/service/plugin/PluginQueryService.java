package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.source.DistributionSource;
import com.scb.dshhub.domain.plugin.index.DshIndexSource;
import com.scb.dshhub.domain.plugin.index.PluginInstallDocTemplate;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService.ResolutionMode;
import com.scb.dshhub.domain.plugin.service.PluginNamespaceContext;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityPolicy;
import com.scb.dshhub.domain.plugin.source.ProbeContext;
import com.scb.dshhub.domain.plugin.service.VisibilityDecision;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginDetailResponse;
import com.scb.dshhub.dto.PluginLifecycleVersionResponse;
import com.scb.dshhub.dto.PluginSummaryResponse;
import com.scb.dshhub.dto.PluginVersionSummaryResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
 *   <li><b>可见性</b>只走 {@link PluginVisibilityPolicy}；详情页 403（"你看不了"）与
 *       404（"没有这个东西"）是两套语义，不合并——前者抛 {@link DomainForbiddenException}，
 *       后者抛 {@link DomainNotFoundException}；{@code /dsh/*} 一律 404；</li>
 *   <li><b>分发来源</b>只走 {@link PluginDistributionSourceResolver} 的同一个方法；
 *       这里允许一个 60s 只读缓存，且缓存只落在这一处调用点（§8.1.1「详情页复用」）；</li>
 *   <li>{@code installPrompt} 的两处版本由<b>同一个变量</b>拼两次，且等于构造响应那一刻的
 *       最新 {@code PUBLISHED} 版本；</li>
 *   <li>{@code versions[]} 只读历史，不含逐版本提示词 / 安装路径；且<b>不内联在详情里</b>，
 *       由 {@link #versionList} 单独提供（与技能侧 {@code GET /versions} 同形）。</li>
 * </ol>
 */
@Service
public class PluginQueryService {

    private static final Logger log = LoggerFactory.getLogger(PluginQueryService.class);

    /** 详情页来源判定的只读缓存时长（design §8.1.1：仅此调用点允许 60s）。 */
    private static final Duration SOURCE_CACHE_TTL = Duration.ofSeconds(60);

    /**
     * 查询结果：要么有值，要么是 404 / 403 之一。
     *
     * <p>只用于**非 JSON 对外接口**那几处：{@code /dsh/install/**} 的安装文档渲染（找不到要出 404 页面）
     * 与治理侧的扫描摘要。详情 / 版本列表这类 web API 已改为直接返回投影、用
     * {@link DomainForbiddenException} / {@link DomainNotFoundException} 表达 403 与 404——与技能侧
     * {@code SkillQueryService} 同形，控制器不再逐分支翻译判定。
     *
     * @param value 命中时的值
     * @param denial 未命中的原因
     * @param <T> 值类型
     */
    public record Lookup<T>(T value, Denial denial) {

        public static <T> Lookup<T> found(T value) {
            return new Lookup<>(value, null);
        }

        public static <T> Lookup<T> notFound() {
            return new Lookup<>(null, Denial.NOT_FOUND);
        }

        public static <T> Lookup<T> forbidden() {
            return new Lookup<>(null, Denial.FORBIDDEN);
        }

        public boolean isFound() {
            return denial == null;
        }

        /** 命中时变换值，未命中保持原判定（便于"解析目标 → 渲染文档"这类流水线）。 */
        public <R> Lookup<R> map(java.util.function.Function<? super T, ? extends R> mapper) {
            return isFound() ? Lookup.found(mapper.apply(value)) : new Lookup<>(null, denial);
        }
    }

    /** 未命中的两种原因。 */
    public enum Denial {
        NOT_FOUND,
        FORBIDDEN
    }

    /**
     * 可读插件：详情与版本列表共用的解析结果。
     *
     * @param namespace 空间聚合（调用方已通过可见性判定，可安全取值）
     * @param plugin 已上架（{@code isPublished}）的插件聚合
     * @param decision 可见性判定结果（{@code canView()} 必为 {@code true}）
     */
    private record ReadablePlugin(Namespace namespace, Plugin plugin, VisibilityDecision decision) {
    }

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
     * {@code SkillWebUrls} 生成）。控制器拿本记录装配 {@link PluginDetailResponse}。
     *
     * @param id 插件 id；控制器用它取标签
     * @param namespace 空间 slug
     * @param slug 插件 slug
     * @param packageName npm 包名
     * @param displayName 展示名
     * @param summary 一句话简介
     * @param iconUrl 图标绝对 URL
     * @param ownerId 作者用户 id
     * @param ownerDisplayName 作者展示名；账号缺失为 {@code null}
     * @param visibility 可见范围
     * @param namespaceIsPublic 所属空间是否公开
     * @param statusKey 状态文案 i18n key
     * @param noticeKey 稳定说明句 i18n key
     * @param promptCopyCount 提示词复制次数
     * @param latestVersion 当前最新已上架版本
     * @param installPrompt 服务端渲染好的整句安装提示词
     * @param npmRegistry 受限版本解析出的 registry
     * @param gitUrl Git 来源的仓库地址
     * @param gitCommit Git 来源锁定的 commit
     * @param gitBranch Git 来源锁定的分支
     * @param manualInstallCommand 受限版本的手工安装命令
     * @param canManageLifecycle 调用方能否管理该插件
     * @param status 插件状态
     * @param hidden 是否被平台隐藏
     * @param publishedVersion 最新已上架版本快照
     * @param hasPendingWork 是否有待处理的版本工作
     * @param resolutionMode 本次响应的解析口径
     * @param ownerPreviewVersion 未上架的最新版本
     */
    public record PluginDetailDTO(Long id,
                                  String namespace,
                                  String slug,
                                  String packageName,
                                  String displayName,
                                  String summary,
                                  String iconUrl,
                                  String ownerId,
                                  String ownerDisplayName,
                                  String visibility,
                                  boolean namespaceIsPublic,
                                  String statusKey,
                                  String noticeKey,
                                  long promptCopyCount,
                                  String latestVersion,
                                  String installPrompt,
                                  String npmRegistry,
                                  String gitUrl,
                                  String gitCommit,
                                  String gitBranch,
                                  String manualInstallCommand,
                                  boolean canManageLifecycle,
                                  String status,
                                  boolean hidden,
                                  PluginLifecycleVersionResponse publishedVersion,
                                  boolean hasPendingWork,
                                  String resolutionMode,
                                  PluginDetailResponse.OwnerPreviewVersion ownerPreviewVersion) {
    }

    private final PluginRepository pluginRepository;
    private final PluginVersionRepository pluginVersionRepository;
    private final NamespaceRepository namespaceRepository;
    private final PluginDistributionSourceResolver pluginDistributionSourceResolver;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;
    private final PluginIconStorePort pluginIconStorePort;
    private final PluginNamespaceContexts pluginNamespaceContexts;
    private final Clock clock;
    private final PluginOwnerDisplayNames pluginOwnerDisplayNames;
    private final com.scb.dshhub.repository.PluginVisibilityQueryRepository pluginVisibilityQueryRepository;

    /** 只读来源缓存：key = {@code name@version}，TTL 60s。 */
    private final ConcurrentHashMap<String, CachedSource> sourceCache = new ConcurrentHashMap<>();

    private record CachedSource(DshIndexSource source, Instant expiresAt) {
    }

    public PluginQueryService(PluginRepository pluginRepository,
                              PluginVersionRepository pluginVersionRepository,
                              NamespaceRepository namespaceRepository,
                              PluginDistributionSourceResolver pluginDistributionSourceResolver,
                              PluginPublicUrlBuilder pluginPublicUrlBuilder,
                              PluginIconStorePort pluginIconStorePort,
                              PluginNamespaceContexts pluginNamespaceContexts,
                              Clock clock,
                              PluginOwnerDisplayNames pluginOwnerDisplayNames,
                              com.scb.dshhub.repository.PluginVisibilityQueryRepository pluginVisibilityQueryRepository) {
        this.pluginRepository = Objects.requireNonNull(pluginRepository, "plugins must not be null");
        this.pluginVersionRepository = Objects.requireNonNull(pluginVersionRepository, "versions must not be null");
        this.namespaceRepository = Objects.requireNonNull(namespaceRepository, "namespaces must not be null");
        this.pluginDistributionSourceResolver = Objects.requireNonNull(pluginDistributionSourceResolver, "resolver must not be null");
        this.pluginPublicUrlBuilder = Objects.requireNonNull(pluginPublicUrlBuilder, "urls must not be null");
        this.pluginIconStorePort = Objects.requireNonNull(pluginIconStorePort, "iconStore must not be null");
        this.pluginNamespaceContexts = Objects.requireNonNull(pluginNamespaceContexts, "namespaceContexts must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.pluginVisibilityQueryRepository = Objects.requireNonNull(pluginVisibilityQueryRepository, "visibilityQueries must not be null");
        this.pluginOwnerDisplayNames = Objects.requireNonNull(pluginOwnerDisplayNames, "ownerDisplayNames must not be null");
    }

    /**
     * 插件详情投影（{@code GET /plugins/{namespace}/{slug}} 的数据源）。
     *
     * <p>形态与技能侧 {@code SkillQueryService#getSkillDetail} 一致：命中就返回投影，看不到就抛
     * 领域异常——{@link DomainForbiddenException}（403，"你看不了"）与
     * {@link DomainNotFoundException}（404，"没有这个东西"）由异常类型区分，不再包一层
     * {@link Lookup} 让每个调用方各写一遍判定分支。
     *
     * <p>返回 {@link PluginDetailDTO} 而不是响应 DTO：标签与 {@code webUrl} 由控制器装配
     * （与技能侧同一分工），本方法不产出它们。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方用户 id；匿名传 {@code null}（公开空间 + PUBLIC 才匿名可见）
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表
     * @param platformRoles 调用方的平台角色码
     * @return 详情投影
     * @throws DomainForbiddenException 插件存在但调用方无权查看（403）
     * @throws DomainNotFoundException 空间 / 插件不存在、未上架且调用方不是作者、或没有任何已上架版本
     */
    @Transactional(readOnly = true)
    public PluginDetailDTO detail(String namespaceSlug, String pluginSlug,
                                  String userId,
                                  Map<Long, NamespaceRole> namespaceRoles,
                                  Set<String> platformRoles) {
        Optional<ReadablePlugin> readable = readablePlugin(namespaceSlug, pluginSlug,
                userId, namespaceRoles, platformRoles);
        if (readable.isEmpty()) {
            // 404 在这里有两义："根本没有"，与"作者自己的未上架插件"——后者按 OWNER_PREVIEW 返回。
            return ownerPreview(namespaceSlug, pluginSlug, userId, namespaceRoles, platformRoles);
        }
        Namespace namespace = readable.get().namespace();
        Plugin plugin = readable.get().plugin();
        VisibilityDecision decision = readable.get().decision();
        // 再取一次空间投影：PluginNamespaceContexts.contextOf 是无 I/O 的纯投影（见其类注释）。
        PluginNamespaceContext context = pluginNamespaceContexts.contextOf(namespace);
        List<PluginVersion> history = history(plugin.getId());
        Optional<PluginVersion> latest = latestPublished(history);
        if (latest.isEmpty()) {
            // 没有任何 PUBLISHED 版本 → 详情页 404（与"未上架"同义）。
            throw notFound(pluginSlug);
        }
        // 同一个 version 变量拼两处：安装文档 URL 的 {version} 段 + name@{version}。
        String version = latest.get().getVersion();
        String installPrompt = decision.inIndex() ? installPrompt(namespaceSlug, plugin.getSlug(),
                plugin.getPackageName(), version) : null;
        // Git 溯源只取最新 PUBLISHED 版本锁定的指纹，与预检 / 物化写入的是同一组值（PRD 验收 9）。
        PluginVersion latestVersion = latest.get();
        boolean gitSource = latestVersion.getSourceType() == PluginSourceType.GIT;
        String packageName = plugin.getPackageName();
        Optional<DshIndexSource> manualSource = decision.inIndex()
                ? Optional.empty() : resolveSource(packageName, latestVersion);
        String npmRegistry = manualSource.map(DshIndexSource::registry).orElse(null);
        String manualInstallCommand = manualSource.map(source -> source.isGit()
                ? PluginInstallDocTemplate.gitCommand(source.url(), source.commit())
                : PluginInstallDocTemplate.command(packageName, version)).orElse(null);
        String gitUrl = gitSource ? blankToNull(latestVersion.getGitUrl()) : null;
        String gitCommit = gitSource ? blankToNull(latestVersion.getGitCommit()) : null;
        String gitBranch = gitSource ? blankToNull(latestVersion.getGitBranch()) : null;
        return new PluginDetailDTO(
                plugin.getId(),
                namespaceSlug,
                plugin.getSlug(),
                plugin.getPackageName(),
                blankToNull(plugin.getDisplayName()),
                blankToNull(plugin.getSummary()),
                iconUrl(plugin.getIconKey()),
                // 与技能侧同口径：作者身份下发 id + 展示名，展示名不落插件行（由 owner_id 回查账号）。
                plugin.getOwnerId(),
                blankToNull(pluginOwnerDisplayNames.resolveOne(plugin.getOwnerId())),
                plugin.getVisibility().name(),
                context.isPublic(),
                decision.statusKey(),
                decision.noticeKey(),
                plugin.getPromptCopyCount(),
                version,
                installPrompt,
                npmRegistry,
                gitUrl,
                gitCommit,
                gitBranch,
                manualInstallCommand,
                PluginLabelService.canManage(plugin, userId, namespaceRoles, platformRoles),
                plugin.getStatus().name(),
                plugin.isHidden(),
                new PluginLifecycleVersionResponse(
                        latestVersion.getId(), latestVersion.getVersion(), latestVersion.getStatus().name()),
                pluginVisibilityQueryRepository.hasPendingContent(plugin),
                ResolutionMode.PUBLISHED.name(),
                null);
    }

    /**
     * 未上架插件的作者预览（与技能侧 {@code ResolutionMode.OWNER_PREVIEW} 同口径）：
     * 「已上架 + 可见性」判定失败之后，才按作者身份取同一行插件，给出一份草稿详情。
     *
     * <p>三条硬边界：
     * <ol>
     *   <li><b>只有作者本人</b>——空间管理员与非成员一律 404，不泄漏存在性（技能侧草稿同样只对作者开放）；</li>
     *   <li><b>不返回安装信息</b>：{@code latestVersion} / {@code installPrompt} / {@code manualInstallCommand}
     *       全为 {@code null}——未上架没有可安装制品，凑一个"假版本"就等于承诺了装不上的东西（设计 §5.2）；</li>
     *   <li><b>不带可见性状态文案</b>：{@code statusKey} / {@code noticeKey} 为 {@code null}，
     *       页面按 {@code resolutionMode=OWNER_PREVIEW} 自己渲染草稿横幅——"已上架 / 仅命名空间 / 私有"
     *       这套判定表在未上架插件上没有意义。</li>
     * </ol>
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方用户 id
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表
     * @param platformRoles 调用方的平台角色码
     * @return 作者预览详情投影
     * @throws DomainNotFoundException 空间 / 插件不存在、调用方不是作者，或还没有可预览的版本行
     */
    private PluginDetailDTO ownerPreview(String namespaceSlug, String pluginSlug,
                                         String userId,
                                         Map<Long, NamespaceRole> namespaceRoles,
                                         Set<String> platformRoles) {
        Optional<Namespace> namespace = namespaceRepository.findBySlug(namespaceSlug);
        if (namespace.isEmpty()) {
            // 空间缺失与"插件缺失"分开报：与技能侧 error.namespace.slug.notFound 同形。
            throw new DomainNotFoundException("error.namespace.slug.notFound", namespaceSlug);
        }
        Optional<Plugin> candidate = pluginRepository.findByNamespaceIdAndSlug(namespace.get().getId(), pluginSlug);
        if (candidate.isEmpty() || userId == null || !userId.equals(candidate.get().getOwnerId())) {
            throw notFound(pluginSlug);
        }
        Plugin plugin = candidate.get();
        Optional<PluginVersion> preview = previewVersion(plugin.getId());
        if (preview.isEmpty()) {
            // 扫描通过之前没有版本行；那种状态连插件草稿都还没落成，没有可预览的内容。
            throw notFound(pluginSlug);
        }
        PluginVersion version = preview.get();
        PluginNamespaceContext context = pluginNamespaceContexts.contextOf(namespace.get());
        boolean manage = PluginLabelService.canManage(plugin, userId, namespaceRoles, platformRoles);
        boolean gitSource = version.getSourceType() == PluginSourceType.GIT;
        return new PluginDetailDTO(
                plugin.getId(),
                namespaceSlug,
                plugin.getSlug(),
                plugin.getPackageName(),
                blankToNull(plugin.getDisplayName()),
                blankToNull(plugin.getSummary()),
                iconUrl(plugin.getIconKey()),
                plugin.getOwnerId(),
                blankToNull(pluginOwnerDisplayNames.resolveOne(plugin.getOwnerId())),
                plugin.getVisibility().name(),
                context.isPublic(),
                null,
                null,
                plugin.getPromptCopyCount(),
                null,
                null,
                null,
                gitSource ? blankToNull(version.getGitUrl()) : null,
                gitSource ? blankToNull(version.getGitCommit()) : null,
                gitSource ? blankToNull(version.getGitBranch()) : null,
                null,
                manage,
                plugin.getStatus().name(),
                plugin.isHidden(),
                null,
                pluginVisibilityQueryRepository.hasPendingContent(plugin),
                ResolutionMode.OWNER_PREVIEW.name(),
                new PluginDetailResponse.OwnerPreviewVersion(
                        version.getVersion(),
                        version.getStatus().name(),
                        version.getSourceType().dbValue(),
                        version.getPublishAttempt(),
                        blankToNull(version.getPublishError())));
    }

    /**
     * 作者预览的版本：最新的未上架版本。
     *
     * <p>{@code REJECTED} 也算——被拒的那一份必须让作者看得见，否则他只知道"没上架"、不知道"被拒了什么"。
     * {@code YANKED} 不算：那是曾经上架、后被撤下的版本，不属于"待上架"。
     */
    private Optional<PluginVersion> previewVersion(Long pluginId) {
        return pluginVersionRepository.findByPluginId(pluginId).stream()
                .filter(version -> version.getStatus() != PluginVersionStatus.PUBLISHED
                        && version.getStatus() != PluginVersionStatus.YANKED)
                .max(Comparator
                        .comparing(PluginVersion::getCreatedAt,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(PluginVersion::getId, Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    /**
     * 解析「当前调用方可读的插件」：详情与版本列表共用的唯一入口。
     *
     * <p>抽出来的原因：这两处的 404 / 403 判定必须逐字一致。一旦各自复制
     * {@code findPublishedPlugin + PluginVisibilityPolicy}，最容易漂移的是
     * "未上架算 404、可见性不允许算 403"这条边界——两条分支共用同一个入口才守得住。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方用户 id；{@code null} 按匿名处理
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表
     * @param platformRoles 调用方的平台角色码
     * @return 命中时同时带出空间、插件与可见性判定；404（空间 / 插件不存在或未上架）用空值表达
     * @throws DomainForbiddenException 插件存在但调用方无权查看（403）
     */
    private Optional<ReadablePlugin> readablePlugin(String namespaceSlug, String pluginSlug,
                                                    String userId,
                                                    Map<Long, NamespaceRole> namespaceRoles,
                                                    Set<String> platformRoles) {
        Optional<Namespace> namespace = namespaceRepository.findBySlug(namespaceSlug);
        if (namespace.isEmpty()) {
            return Optional.empty();
        }
        Optional<Plugin> plugin = findPublishedPlugin(namespace.get().getId(), pluginSlug);
        if (plugin.isEmpty()) {
            return Optional.empty();
        }
        VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin.get(),
                pluginNamespaceContexts.contextOf(namespace.get()),
                userId, namespaceRoles, platformRoles);
        if (!decision.canView()) {
            // 403：范围外用户"看不见"，不泄漏存在性（S24）。错误码与技能侧同形（error.<资源>.access.denied）。
            throw new DomainForbiddenException("error.plugin.access.denied", pluginSlug);
        }
        return Optional.of(new ReadablePlugin(namespace.get(), plugin.get(), decision));
    }

    /**
     * 版本列表（只读历史；与技能侧 {@code GET /versions} 同形：分页 + 每行六个只读字段）。
     *
     * <p>一个插件的版本行天然有界，历史整表取出后在这里切页——对外形状与技能侧"仓储层分页"
     * 一致，但不必为一个有界小集合新增仓储方法。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方用户 id
     * @param namespaceRoles 调用方的 {@code namespaceId → role} 表
     * @param platformRoles 调用方的平台角色码
     * @param pageable 分页参数
     * @return 当页版本摘要；总数为该插件的全部版本行数
     * @throws DomainForbiddenException 插件存在但调用方无权查看（403）
     * @throws DomainNotFoundException 空间 / 插件不存在或未上架（404）
     */
    @Transactional(readOnly = true)
    public Page<PluginVersionSummaryResponse> versionList(String namespaceSlug, String pluginSlug,
                                                          String userId,
                                                          Map<Long, NamespaceRole> namespaceRoles,
                                                          Set<String> platformRoles,
                                                          Pageable pageable) {
        ReadablePlugin readable = readablePlugin(namespaceSlug, pluginSlug, userId, namespaceRoles, platformRoles)
                .orElseThrow(() -> notFound(pluginSlug));
        Plugin plugin = readable.plugin();
        List<PluginVersion> history = history(plugin.getId());
        Optional<PluginVersion> latest = latestPublished(history);
        List<PluginVersionSummaryResponse> summaries =
                versionSummaries(plugin, history, latest.map(PluginVersion::getVersion).orElse(null));
        int from = (int) Math.min(pageable.getOffset(), summaries.size());
        int to = Math.min(from + pageable.getPageSize(), summaries.size());
        return new PageImpl<>(summaries.subList(from, to), pageable, summaries.size());
    }

    /**
     * 安装文档的目标解析（{@code /dsh/install/**}）。
     *
     * <p>{@code version} 为空表示旧路径别名（最新 {@code PUBLISHED}）——直接 200 返回最新内容，
     * 不做 302；精确版本必须是该插件的 {@code PUBLISHED} 版本，{@code YANKED} 一律 404 且不重定向
     * （重定向会让用户装到"这份提示词没承诺过的版本"）。
     */
    @Transactional(readOnly = true)
    public Lookup<InstallTarget> findInstallTarget(String namespaceSlug, String pluginSlug, String version) {
        Optional<Namespace> namespace = namespaceRepository.findBySlug(namespaceSlug);
        if (namespace.isEmpty()) {
            return Lookup.notFound();
        }
        Optional<Plugin> plugin = findPublishedPlugin(namespace.get().getId(), pluginSlug);
        if (plugin.isEmpty()) {
            return Lookup.notFound();
        }
        // /dsh/* 只有匿名调用方：范围外一律 404（与详情页 403 是两套语义，不合并）。
        VisibilityDecision decision = PluginVisibilityPolicy.evaluate(plugin.get(),
                pluginNamespaceContexts.contextOf(namespace.get()), null, Map.of(), Set.of());
        if (!decision.canView()) {
            return Lookup.notFound();
        }
        List<PluginVersion> history = history(plugin.get().getId());
        Optional<PluginVersion> target = version == null || version.isBlank()
                ? latestPublished(history)
                : history.stream()
                        .filter(candidate -> candidate.getStatus() == PluginVersionStatus.PUBLISHED)
                        .filter(candidate -> candidate.getVersion().equals(version))
                        .findFirst();
        if (target.isEmpty()) {
            return Lookup.notFound();
        }
        Optional<DshIndexSource> source = resolveSource(plugin.get().getPackageName(), target.get());
        if (source.isEmpty()) {
            // 来源判定暂不可用：安装文档无法给出确定的安装路径，按 404 处理（绝不猜）。
            log.warn("Install doc source is unavailable for {}@{}", plugin.get().getPackageName(),
                    target.get().getVersion());
            return Lookup.notFound();
        }
        return Lookup.found(new InstallTarget(plugin.get(), target.get(), source.get(), namespaceSlug));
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
            case DistributionSource.Git git -> DshIndexSource.git(git.repositoryUrl(), git.commit());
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

    /** {@code installPrompt}：两处版本由同一个 {@code version} 变量拼两次（§7.2.1）。 */
    public String installPrompt(String namespaceSlug, String pluginSlug, String packageName, String version) {
        return "请按照 " + pluginPublicUrlBuilder.installDocUrl(namespaceSlug, pluginSlug, version)
                + " 安装 DSH 插件 " + packageName + "@" + version + "。";
    }

    /** 图标绝对 URL；无图标为 {@code null}（前端用首字母占位）。 */
    public String iconUrl(String iconObjectKey) {
        if (iconObjectKey == null || iconObjectKey.isBlank()) {
            return null;
        }
        if (!pluginIconStorePort.find(iconObjectKey).isPresent()) {
            return null;
        }
        return pluginPublicUrlBuilder.resolve(iconObjectKey);
    }

    private List<PluginVersionSummaryResponse> versionSummaries(Plugin plugin,
                                                               List<PluginVersion> history,
                                                               String latestVersion) {
        List<PluginVersionSummaryResponse> summaries = new ArrayList<>(history.size());
        for (PluginVersion version : history) {
            boolean yanked = version.getStatus() == PluginVersionStatus.YANKED;
            String sourceType = yanked
                    ? null
                    : resolveSource(plugin.getPackageName(), version).map(DshIndexSource::type).orElse(null);
            summaries.add(new PluginVersionSummaryResponse(
                    version.getVersion(),
                    version.getPublishTimestamp(),
                    blankToNull(version.getEnginesDsh()),
                    sourceType,
                    yanked,
                    version.getVersion().equals(latestVersion)));
        }
        return summaries;
    }

    /** 版本历史：{@code PUBLISHED} 与 {@code YANKED} 两种已对外存在过的状态，按上架时间倒序。 */
    private List<PluginVersion> history(Long pluginId) {
        List<PluginVersion> all = pluginVersionRepository.findByPluginId(pluginId);
        return all.stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED
                        || version.getStatus() == PluginVersionStatus.YANKED)
                .sorted(Comparator
                        .comparing(PluginVersion::getPublishTimestamp,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(PluginVersion::getId, Comparator.reverseOrder()))
                .toList();
    }

    private Optional<PluginVersion> latestPublished(List<PluginVersion> history) {
        return history.stream()
                .filter(version -> version.getStatus() == PluginVersionStatus.PUBLISHED)
                .max(Comparator.comparing(PluginVersion::getPublishTimestamp,
                        Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    private Optional<Plugin> findPublishedPlugin(Long namespaceId, String pluginSlug) {
        return pluginRepository.findByNamespaceIdAndSlug(namespaceId, pluginSlug)
                .filter(Plugin::isPublished);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 详情与版本列表共用同一条 404 文案，避免两处各写一个错误码后漂移。 */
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
