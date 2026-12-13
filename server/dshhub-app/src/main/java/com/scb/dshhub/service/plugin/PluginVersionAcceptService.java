package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.PluginSlugRules;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.PluginVisibilityQueryRepository;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 受理：把一次解析结果变成一个 {@code DRAFT} 版本，并同步写入制品。
 *
 * <p>与技能侧 {@code SkillPublishService} 同序：<b>先建版本行并 flush 拿到 id，再按 id 写对象</b>。
 * 顺序不能反——对象键由 versionId 决定。
 *
 * <p>整个方法一个事务：包名占用判定、撤回旧待审、同坐标复用与建版本必须原子。
 * 分开的话，两个并发受理会同时读到"未占用"，然后一个成功、一个撞唯一索引报 500。
 *
 * <p>解析（解包 / 浅克隆）在事务外完成，由 {@link PluginPublishAppService} 先行调用
 * {@link PluginPackageIntakeService}：git 克隆预算 60s，关进事务等于让数据库连接陪等。
 */
@Service
public class PluginVersionAcceptService {

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginGovernanceService governance;
    private final PluginVisibilityQueryRepository visibilityRequests;
    private final ReviewTaskRepository reviewTasks;
    private final PluginAvatarUploadService avatarUploads;
    private final PluginVersionArtifactWriter artifactWriter;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ObjectMapper objectMapper;
    private final SecurityScanService securityScanService;
    private final PluginVersionStateService versionState;
    private final com.scb.dshhub.domain.review.TeamAutoPublicationPolicy teamAutoPublicationPolicy;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks;

    public PluginVersionAcceptService(PluginRepository plugins,
                                      PluginVersionRepository versions,
                                      PluginGovernanceService governance,
                                      PluginVisibilityQueryRepository visibilityRequests,
                                      ReviewTaskRepository reviewTasks,
                                      PluginAvatarUploadService avatarUploads,
                                      PluginVersionArtifactWriter artifactWriter,
                                      AuditLogService auditLogService,
                                      RequestIdAccessor requestIdAccessor,
                                      ObjectMapper objectMapper,
                                      SecurityScanService securityScanService,
                                      PluginVersionStateService versionState,
                                      com.scb.dshhub.domain.review.TeamAutoPublicationPolicy teamAutoPublicationPolicy,
                                      org.springframework.context.ApplicationEventPublisher events,
                                      com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks) {
        this.plugins = Objects.requireNonNull(plugins);
        this.versions = Objects.requireNonNull(versions);
        this.governance = Objects.requireNonNull(governance);
        this.visibilityRequests = visibilityRequests;
        this.reviewTasks = Objects.requireNonNull(reviewTasks);
        this.avatarUploads = Objects.requireNonNull(avatarUploads);
        this.artifactWriter = Objects.requireNonNull(artifactWriter);
        this.auditLogService = Objects.requireNonNull(auditLogService);
        this.requestIdAccessor = Objects.requireNonNull(requestIdAccessor);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.securityScanService = Objects.requireNonNull(securityScanService);
        this.versionState = Objects.requireNonNull(versionState);
        this.teamAutoPublicationPolicy = Objects.requireNonNull(teamAutoPublicationPolicy);
        this.events = Objects.requireNonNull(events);
        this.buildTasks = Objects.requireNonNull(buildTasks);
    }

    /**
     * 建版本并写制品。
     *
     * @param decision 构建判定；{@code NO_BUILD} 时后续流程与改造前逐字节一致
     */
    @Transactional
    public PluginSubmitAccepted accept(PluginPackageIntakeService.Prepared pkg,
                                       PluginPublishCommand command,
                                       Namespace namespace,
                                       PluginVisibility visibility,
                                       String actorId,
                                       boolean autoPublish,
                                       java.util.Set<String> tokenCapabilities,
                                       AuditRequestContext auditContext,
                                       com.scb.dshhub.domain.plugin.build.PluginBuildDecision decision) {
        // 同空间已有该包名时返回聚合本身：后续「撤回旧待审 / 替换同坐标版本」都要用它。
        Plugin owner = checkPackageNameAvailability(pkg.packageName(), namespace.getId());
        if (owner != null) {
            Long pluginId = owner.getId();
            // 与技能侧 SkillReviewSubmitService 同一条闸门：存在待审的可见范围申请时，
            // 不接受新版本——否则批准时会拿到一个已经换过的版本指针。
            assertNoPendingVisibility(pluginId);
            // 顺序与技能侧 SkillPublishService 一致：先撤回旧的待审版本，再判同坐标。
            withdrawPendingVersions(pluginId, actorId);
            Optional<PluginVersion> existing = versions.findByPluginIdAndVersion(pluginId, pkg.version());
            if (existing.isPresent()) {
                PluginVersion matched = existing.get();
                // 已对外存在过的坐标绝不被顶替；只有四个「从未发布」的状态可原地复用（技能侧同集合）。
                if (!PluginGovernanceService.isReplaceableAtPublish(matched.getStatus())) {
                    throw bumpVersion(pkg, matched.getStatus().name());
                }
                governance.replaceUnpublishedVersion(owner, matched, actorId, requestIdAccessor.current());
            }
        }
        return createVersion(pkg, command, namespace, owner == null ? null : owner.getId(),
                visibility, actorId, autoPublish, tokenCapabilities, auditContext, decision);
    }

    /** 与技能侧 {@code SkillVisibilityService#assertNoPendingVisibility} 同名同义。 */
    private void assertNoPendingVisibility(Long pluginId) {
        if (visibilityRequests != null && visibilityRequests.pending(pluginId).isPresent()) {
            throw new DomainConflictException("plugin.visibility.pending");
        }
    }

    /** 与技能侧 {@code SkillGovernanceService#withdrawPendingVersion} 同义：撤回并删除待审任务。 */
    private void withdrawPendingVersions(Long pluginId, String actorId) {
        for (PluginVersion pending : versions.findByPluginIdAndStatus(pluginId,
                PluginVersionStatus.PENDING_REVIEW)) {
            reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                            ReviewSubjectType.PLUGIN_VERSION, pending.getId(), ReviewTaskStatus.PENDING)
                    .ifPresent(reviewTasks::delete);
            pending.withdrawReview();
            versions.save(pending);
            auditLogService.record(actorId, "REVIEW_WITHDRAW", "PLUGIN_VERSION", pending.getId(),
                    requestIdAccessor.current(), null, null,
                    toJson(Map.of("version", pending.getVersion(), "reason", "superseded_by_publish")));
        }
    }

    /**
     * 校验并归一化用户填写的展示信息。
     *
     * <p>长度上限与技能侧共用同一组常量（{@link PluginMetadata#MAX_DISPLAY_NAME_LENGTH} 等），
     * 因此发布页的 {@code maxLength} 与后端的拒绝条件不会漂移。空白串按「没填」处理，
     * 让用户可以靠清空输入框回到包内自带值。
     */
    private PluginMetadata presentationOf(PluginMetadata metadata, PluginPublishCommand command) {
        PluginMetadata presented = metadata;
        if (command.displayName() != null && !command.displayName().isBlank()) {
            presented = presented.withDisplayNameOverride(command.displayName());
        }
        if ((command.shortDescription() != null && !command.shortDescription().isBlank())
                || (command.overview() != null && !command.overview().isBlank())) {
            presented = presented.withPresentation(
                    blankToNull(command.shortDescription()), blankToNull(command.overview()),
                    PluginMetadata.PRESENTATION_SOURCE_PORTAL);
        }
        return presented;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /**
     * 新建插件时的初始标题与简介：用户填的优先，其次包内自带值。
     *
     * <p>两者都没有时留空，由查询侧的 {@code coalesce(display_name, package_name)} 兜底——
     * 不在这里塞一个包名进去，避免"用户从没起过名字"这件事在数据里失真。
     */
    private void applyInitialPresentation(Plugin plugin, PluginMetadata presented,
                                          PluginPackageIntakeService.Prepared pkg) {
        String displayName = presented.displayNameOverride() != null
                ? presented.displayNameOverride() : pkg.presentation().displayName();
        String summary = presented.shortDescriptionOverride() != null
                ? presented.shortDescriptionOverride() : pkg.presentation().shortDescription();
        if (displayName != null) {
            plugin.setDisplayName(displayName);
        }
        if (summary != null) {
            plugin.setSummary(summary);
        }
    }

    /** Scanner coordinates: npm uses {@code name@version}, git pins the frozen commit. */
    private static java.util.Map<String, String> scanOptions(PluginPackageIntakeService.Prepared pkg,
                                                             boolean git) {
        java.util.Map<String, String> options = new java.util.LinkedHashMap<>();
        options.put("packageName", pkg.packageName());
        options.put("version", pkg.version());
        if (git) {
            String url = pkg.repositoryUrl() == null ? "" : pkg.repositoryUrl();
            String commit = pkg.gitCommit() == null ? "" : pkg.gitCommit();
            options.put("spec", url + "@" + commit);
        } else {
            options.put("spec", pkg.packageName() + "@" + pkg.version());
        }
        return options;
    }

    private PluginSubmitAccepted createVersion(PluginPackageIntakeService.Prepared pkg,
                                               PluginPublishCommand command,
                                               Namespace namespace,
                                               Long pluginId,
                                               PluginVisibility visibility,
                                               String actorId,
                                               boolean autoPublish,
                                               java.util.Set<String> tokenCapabilities,
                                               AuditRequestContext auditContext,
                                               com.scb.dshhub.domain.plugin.build.PluginBuildDecision decision) {
        String slug = PluginSlugRules.fromPackageName(pkg.packageName());
        boolean git = pkg.source() == PluginSubmitSource.GIT;
        PluginSourceType sourceType = git ? PluginSourceType.GIT : PluginSourceType.NPM;
        // 首次受理时两者相同；重发时 source 恒为 ZIP、submissionSource 继承源版本。
        PluginSubmitSource submissionSource = pkg.submissionSource();
        // 构建路径：状态停在 BUILDING，制品的写入与「待审 / 直发 / 扫描」判定都后移到构建成功之后。
        boolean requiresBuild = decision.requiresBuild();
        // 展示三项先过长度校验（与技能侧共用同一组上限），再随 source_payload 冻结进版本。
        PluginMetadata presented = presentationOf(
                new PluginMetadata(pkg.packageName(), null, pkg.version(), null, Map.of()), command);

        // 与技能侧 SkillPublishService 同一条口径：null 表示会话（非 API token），恒可提交。
        boolean maySubmit = tokenCapabilities == null
                || tokenCapabilities.contains(com.scb.dshhub.domain.skill.service.SkillTokenCapabilityPolicy.SUBMIT);

        PluginVersion created;
        java.util.UUID autoPublicationGrant = null;
        try {
            Plugin plugin = pluginId == null
                    ? plugins.save(new Plugin(namespace.getId(), slug, pkg.packageName(),
                            actorId, visibility))
                    : plugins.findById(pluginId).orElseThrow();
            // 首次建插件就把标题/简介写上：否则在「我的插件」里只能看到包名，
            // 与技能侧「首次发布即写 displayName/summary」的行为不一致。
            if (pluginId == null) {
                applyInitialPresentation(plugin, presented, pkg);
            }
            // 与技能侧 SkillPublishService 同一条资格捕获：只有普通单插件、目标仍是
            // NAMESPACE_ONLY 的提交才可能免审直发；直发（SUPER_ADMIN）与范围变更都不在内。
            if (!autoPublish) {
                autoPublicationGrant = teamAutoPublicationPolicy.grantForSubmission(
                                namespace, plugin, pluginId == null, visibility, actorId, maySubmit)
                        .orElse(null);
            }
            created = PluginVersion.newSubmission(plugin.getId(), pkg.version(), sourceType,
                    submissionSource, actorId);
            if (requiresBuild) {
                // BUILDING 是「尚未对外存在」的位置：不进索引、不能代发、不可被同坐标顶替。
                created.startBuild();
            } else {
                // 技能直发可立即 PUBLISHED；插件 ZIP/GIT 还需平台代发，先从 UPLOADED
                // 进入 PUBLISHING，代发成功后才 PUBLISHED。扫描不改变直发版本的状态。
                created.setStatus(autoPublish || visibility == PluginVisibility.PRIVATE
                        ? PluginVersionStatus.UPLOADED : PluginVersionStatus.PENDING_REVIEW);
            }
            // 与技能侧同构：受理时的可见范围就是本次版本请求的范围，审核通过时写回容器。
            created.setRequestedVisibility(visibility);
            created.setAutoPublish(autoPublish);
            created.setSourcePayload(PluginSubmitPayload.withPresentation(
                    payloadFor(pkg, visibility),
                    presented.displayNameOverride(), presented.shortDescriptionOverride(),
                    presented.overviewOverride()));
            if (requiresBuild) {
                created.setSourcePayload(withBuildPayload(created.getSourcePayload(), decision,
                        pkg.packageName()));
            }
            if (git) {
                created.setGitUrl(pkg.repositoryUrl());
                created.setGitCommit(pkg.gitCommit());
                created.setGitResolvedAt(pkg.gitResolvedAt());
            } else {
                created.setNpmRegistry("");
            }
            if (command.avatarAction() == PluginPublishCommand.AvatarAction.REMOVE) {
                var payload = new java.util.LinkedHashMap<String, Object>(created.getSourcePayload());
                payload.put("avatarAction", "REMOVE");
                created.setSourcePayload(payload);
            }
            created = versions.save(created);
            versions.flush();
        } catch (DataIntegrityViolationException e) {
            // 唯一约束是并发受理的最后一道闸，读侧检查不是原子操作。
            if (hasConstraint(e, "uq_plugin_namespace_slug")
                    || hasConstraint(e, "uq_plugin_package_name")) {
                throw new DomainConflictException("plugin.error.packageNameTaken",
                        "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", details(
                                "packageName", pkg.packageName(), "slug", slug,
                                "ownerNamespace", namespace.getSlug()));
            }
            throw bumpVersion(pkg, PluginVersionStatus.DRAFT.name());
        }

        if (requiresBuild) {
            // Tx1 的后半段：只写「作者提交的字节」（逐文件行 + 源码快照），
            // 产物要等构建完成才存在，因此 fileCount / totalSize 此刻保持 0。
            PluginVersionArtifactWriter.WrittenSource sourceRows =
                    artifactWriter.writeSource(created.getId(), pkg.entries());
            artifactWriter.writeSourceTarball(created.getId(), pkg.tarball());
            // 指纹与 lockfile 摘要只能写完行之后才有，合并进同一个 build 记录：
            // 它们是「这份产物来自哪份源码」的唯一证据，不能等事后补。
            created.setSourcePayload(withSourceEvidence(created.getSourcePayload(), sourceRows));
            // 头像与受理同一事务：消费暂存并把私有对象键冻结到版本上。
            // 构建失败也不退票：作者改完构建脚本重试时，头像选择不该丢。
            if (command.avatarAction() == PluginPublishCommand.AvatarAction.REPLACE) {
                avatarUploads.bind(created, actorId, command.avatarUploadId());
            }
            created = versions.save(created);

            recordAccepted(created, pkg, namespace.getId(), created.getAvatarUploadId() != null,
                    auditContext);
            // 快照冻结的是**作者提交的清单**：审核看的就是这份，构建改写的清单不能反客为主。
            created = versionState.freezeMetadataSnapshot(created, PluginMetadataJson.toJson(presented));

            buildTasks.save(new com.scb.dshhub.domain.plugin.build.PluginBuildTask(
                    created.getId(), java.time.Instant.now(), autoPublicationGrant, maySubmit));
            recordBuildScheduled(created, decision, sourceRows);
            // 待审 / 直发 / 触发扫描全部后移到构建成功之后（PluginBuildWorker 的 Tx3）。
            return PluginSubmitAccepted.building(created.getId());
        }

        // 制品写入：整包 + 逐文件。键依赖 versionId，所以只能在这里做。
        PluginVersionArtifactWriter.Written written =
                artifactWriter.write(created.getId(), pkg.tarball(), pkg.entries());
        created.recordArtifact(written.tarballKey(), written.tarballSizeBytes(), written.sha512(),
                written.fileCount(), written.totalSize());
        // 头像与受理同一事务：消费暂存并把私有对象键冻结到版本上。
        // 生效时机是上架（版本上架时复制进 dsh/icons），被驳回 / 上架失败则头像不生效。
        if (command.avatarAction() == PluginPublishCommand.AvatarAction.REPLACE) {
            avatarUploads.bind(created, actorId, command.avatarUploadId());
        }
        created = versions.save(created);

        recordAccepted(created, pkg, namespace.getId(), created.getAvatarUploadId() != null,
                auditContext);

        // 元数据快照在受理时冻结：扫描完成不再需要重新读包（与技能侧解析即落库同义）。
        created = versionState.freezeMetadataSnapshot(created, PluginMetadataJson.toJson(presented));

        if (autoPublish) {
            versionState.releaseDirectlyAtAcceptance(created.getId());
        } else if (visibility != PluginVisibility.PRIVATE) {
            versionState.openReviewIfNeeded(created.getId(), namespace.getId(),
                    autoPublicationGrant, maySubmit);
        }

        securityScanService.triggerScan(created.getId(), written.tarballKey(), actorId,
                scanOptions(pkg, git));
        return PluginSubmitAccepted.of(created.getId());
    }

    private Map<String, Object> payloadFor(PluginPackageIntakeService.Prepared pkg,
                                           PluginVisibility visibility) {
        if (pkg.source() != PluginSubmitSource.GIT) {
            return PluginSubmitPayload.archive("", visibility);
        }
        Map<String, Object> payload = PluginSubmitPayload.git(
                pkg.repositoryUrl() == null ? "" : pkg.repositoryUrl(), visibility);
        return PluginSubmitPayload.withGitRef(payload, pkg.gitCommit(), pkg.gitResolvedAt());
    }

    /**
     * 把构建判定写进 {@code source_payload.build}。
     *
     * <p>写在这里而不是 worker 里：判定发生在受理那一刻，重试构建时还要据此回答
     * 「当初为什么构建它」。{@code attempt} 由任务行推进，成功后再补耗时与产物哈希。
     *
     * <p>{@code packageName} 必须一起冻结：{@code archive} / {@code git} 两种来源的载荷里没有
     * 包名，而 worker 调构建器要用它，构建产物也要按它核对坐标。
     */
    private static Map<String, Object> withBuildPayload(Map<String, Object> payload,
                                                        com.scb.dshhub.domain.plugin.build.PluginBuildDecision decision,
                                                        String packageName) {
        Map<String, Object> build = new LinkedHashMap<>();
        build.put("mode", "server");
        build.put(PluginSubmitPayload.PACKAGE_NAME, packageName);
        build.put("reason", decision.reason().name());
        build.put("packageManager", decision.packageManager() == null
                ? "" : decision.packageManager().label());
        if (decision.lockfileName() != null) {
            build.put("lockfile", decision.lockfileName());
        }
        if (decision.entryPath() != null) {
            build.put("entryPath", decision.entryPath());
            build.put("entryDeclaredBy", decision.declaredBy());
        }
        build.put("attempt", 1);
        // builder 镜像 digest 由部署侧固定，进程内拿不到；键先占位，缺值就是「本次构建没取证」。
        build.put("builderImageDigest", "");
        return PluginSubmitPayload.withBuild(payload, build);
    }

    /** 把写源码时顺手算出的取证信息合并进 {@code source_payload.build}。 */
    private static Map<String, Object> withSourceEvidence(Map<String, Object> payload,
                                                          PluginVersionArtifactWriter.WrittenSource source) {
        Map<String, Object> build = PluginSubmitPayload.build(payload);
        build.put("sourceFingerprint", source.fingerprint());
        build.put("sourceFileCount", source.fileCount());
        build.put("sourceSize", source.totalSize());
        if (source.lockfile() != null) {
            build.put("lockfile", source.lockfile());
            build.put("lockfileSha256", source.lockfileSha256());
        }
        return PluginSubmitPayload.withBuild(payload, build);
    }

    /** 受理即入队的审计：证明「这个版本为什么会出现在构建队列里」。 */
    private void recordBuildScheduled(PluginVersion version,
                                      com.scb.dshhub.domain.plugin.build.PluginBuildDecision decision,
                                      PluginVersionArtifactWriter.WrittenSource sourceRows) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("version", version.getVersion());
        detail.put("reason", decision.reason().name());
        detail.put("packageManager", decision.packageManager() == null
                ? "" : decision.packageManager().label());
        detail.put("sourceFileCount", sourceRows.fileCount());
        detail.put("sourceSize", sourceRows.totalSize());
        detail.put("sourceFingerprint", sourceRows.fingerprint());
        auditLogService.record(version.getCreatedBy(), "PLUGIN_BUILD_SCHEDULED", "PLUGIN_VERSION",
                version.getId(), requestIdAccessor.current(), null, null, toJson(detail));
    }

    /**
     * 包名占用两分支：已被归档的插件占用 / 已被其他空间收录。
     *
     * <p>直接返回聚合而不是 id：受理分支随后要做「撤回旧待审 + 替换同坐标版本」，
     * 两处都需要这个 {@code Plugin}，返回 id 会逼出一次多余的 {@code findById}，
     * 而那次查询的空分支只能现造一个前端没注册的错误码。
     *
     * @return 同空间已存在时返回该插件（新版本），未占用返回 {@code null}
     */
    private Plugin checkPackageNameAvailability(String packageName, Long namespaceId) {
        Optional<Plugin> existing = plugins.findLockedActiveByPackageName(packageName);
        if (existing.isEmpty()) {
            return null;
        }
        Plugin plugin = existing.get();
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new DomainConflictException("plugin.error.packageNameArchived",
                    "PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED", details("packageName", packageName));
        }
        if (!plugin.getNamespaceId().equals(namespaceId)) {
            throw new DomainConflictException("plugin.error.packageNameTaken",
                    "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", details("packageName", packageName,
                    "ownerNamespace", plugin.getNamespaceId()));
        }
        return plugin;
    }

    /** 同 {@code name@version} 已存在且不可替换：版本号没升。 */
    private LocalizedDomainException bumpVersion(PluginPackageIntakeService.Prepared pkg,
                                                 String existingStatus) {
        return new DomainConflictException("plugin.error.bumpVersion", "PLUGIN_CONFLICT_BUMP_VERSION",
                details("packageName", pkg.packageName(),
                        "version", pkg.version(),
                        "sourceType", pkg.source().dbValue(),
                        "existingStatus", existingStatus));
    }

    /** @param avatarAttached 本次受理是否带上了用户选填的头像（只记布尔，不记对象键） */
    private void recordAccepted(PluginVersion version, PluginPackageIntakeService.Prepared pkg,
                                Long namespaceId, boolean avatarAttached,
                                AuditRequestContext auditContext) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("packageName", pkg.packageName());
        detail.put("version", version.getVersion());
        detail.put("sourceType", pkg.source().dbValue());
        detail.put("namespaceId", namespaceId);
        detail.put("versionId", version.getId());
        detail.put("sha512", pkg.sha512());
        detail.put("avatar", avatarAttached);
        // 刻意不写对象键与上传文件名：裸对象 key 不进审计 detail（决策定稿 §四「不外溢」）。
        auditLogService.record(version.getCreatedBy(), PluginPublishAppService.AUDIT_ACTION_ACCEPTED,
                "PLUGIN_VERSION", version.getId(), requestIdAccessor.current(),
                auditContext == null ? null : auditContext.clientIp(),
                auditContext == null ? null : auditContext.userAgent(),
                toJson(detail));
    }

    private String toJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize the plugin acceptance audit detail",
                    e);
        }
    }

    private static boolean hasConstraint(Throwable error, String name) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                    && name.equalsIgnoreCase(violation.getConstraintName())) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> details(Object... pairs) {
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("details pairs must be key/value tuples");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            map.put(String.valueOf(pairs[index]), pairs[index + 1]);
        }
        return map;
    }
}
