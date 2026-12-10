package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.preview.PluginPreview;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewMetadata;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewSourceType;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.PluginSlugRules;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.PluginVisibilityQueryRepository;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectMetadata;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 受理：把一个已经冻结的预检行变成一个 {@code DRAFT} 版本。
 *
 * <p>与旧的 {@code PluginSubmitService#accept} 的区别只有一句话：<b>不再解析任何东西</b>。
 * 包名、版本、sha512、来源、git commit 全部读预检行；请求体里只有 fileId、可见范围和确认项。
 * 这消除了旧路径上「请求里的版本与仓库里的版本不是同一个」这一类不一致。
 *
 * <p>幂等矩阵见决策定稿 §六。实现上只有两条判据：
 * <ol>
 *   <li>按 {@code staged_tarball_key} 反查——命中说明这个 fileId 已经被受理过，走重放；</li>
 *   <li>按 {@code name@version} 查占位——命中且不是同一 fileId，就是「版本号没升」。</li>
 * </ol>
 * 顺序不能反：先查 {@code name@version} 会把「同一个 fileId 重放」误判成版本冲突。
 *
 * <p>受理<b>不显式入队</b>：新建版本是 {@code DRAFT}，扫描派发按
 * {@code findDispatchableScans} 扫 {@code DRAFT}，入队是派发器的事。
 *
 * <p>构造器集中列出全部依赖（预检仓库、版本仓库、对象存储、审计、可见性申请），
 * 避免散落在字段注入里。
 */
@Service
public class PluginPublishAppService {

    public static final String AUDIT_ACTION_ACCEPTED = "PLUGIN_VERSION_ACCEPTED";

    /** 重放时原样返回的「进行中」状态：这些状态下的重放不该产生任何副作用。 */
    private static final Set<PluginVersionStatus> IN_FLIGHT = Set.of(
            PluginVersionStatus.DRAFT, PluginVersionStatus.SCANNING,
            PluginVersionStatus.UPLOADED, PluginVersionStatus.PENDING_REVIEW,
            PluginVersionStatus.PUBLISHING);

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginPreviewRepository previews;
    private final PluginPublishAccessGuard accessGuard;
    private final PluginGovernanceService governance;
    private final PluginVisibilityQueryRepository visibilityRequests;
    private final ReviewTaskRepository reviewTasks;
    private final PluginAvatarUploadService avatarUploads;
    private final ObjectStorageService objectStorage;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public PluginPublishAppService(PluginRepository plugins,
                                   PluginVersionRepository versions,
                                   PluginPreviewRepository previews,
                                   PluginPublishAccessGuard accessGuard,
                                   PluginGovernanceService governance,
                                   PluginVisibilityQueryRepository visibilityRequests,
                                   ReviewTaskRepository reviewTasks,
                                   PluginAvatarUploadService avatarUploads,
                                   ObjectStorageService objectStorage,
                                   AuditLogService auditLogService,
                                   RequestIdAccessor requestIdAccessor,
                                   ObjectMapper objectMapper,
                                   Clock clock) {
        this.plugins = Objects.requireNonNull(plugins);
        this.versions = Objects.requireNonNull(versions);
        this.previews = Objects.requireNonNull(previews);
        this.accessGuard = Objects.requireNonNull(accessGuard);
        this.governance = Objects.requireNonNull(governance);
        this.visibilityRequests = visibilityRequests;
        this.reviewTasks = Objects.requireNonNull(reviewTasks);
        this.avatarUploads = Objects.requireNonNull(avatarUploads);
        this.objectStorage = Objects.requireNonNull(objectStorage);
        this.auditLogService = Objects.requireNonNull(auditLogService);
        this.requestIdAccessor = Objects.requireNonNull(requestIdAccessor);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.clock = Objects.requireNonNull(clock);
    }

    /**
     * 受理一次发布。
     *
     * <p>整个方法一个事务：预检行 {@code FOR UPDATE} 与建版本必须原子。分开的话，
     * 两个并发 publish 会同时读到「未受理」，然后一个成功、一个撞唯一索引报 500，
     * 而正确语义是后者拿到 202 + 同一个 versionId。
     */
    @Transactional
    public PluginSubmitAccepted publish(PluginPublishCommand command, String actorId,
                                        Map<Long, NamespaceRole> namespaceRoles,
                                        Set<String> platformRoles,
                                        AuditRequestContext auditContext) {
        Namespace namespace = accessGuard.requireWritableNamespace(command.namespaceSlug(), actorId,
                namespaceRoles);
        PluginVisibility visibility = requireVisibility(command.visibility());
        assertAvatarCommand(command);
        String fileId = requirePreviewKey(command.fileId());
        // 与技能侧 SkillPublishService 的 isSuperAdmin 同义：直发是提交时身份，落成版本上的标记。
        boolean autoPublish = platformRoles != null && platformRoles.contains("SUPER_ADMIN");

        PluginPreview preview = previews.findByTarballKeyForUpdate(fileId)
                .orElseThrow(() -> previewError("plugin.error.previewNotFound",
                        "PLUGIN_PREVIEW_NOT_FOUND", "fileId"));
        // 归属：只校验 actor。预检不带空间，所以「A 空间预检、B 空间受理」是允许的；
        // 空间写权限已由上面的 requireWritableNamespace 把守。
        if (!preview.isOwnedBy(actorId)) {
            throw previewError("plugin.error.previewOwnershipMismatch",
                    "PLUGIN_PREVIEW_OWNERSHIP_MISMATCH", "fileId");
        }
        if (preview.isExpiredAt(Instant.now(clock))) {
            throw previewError("plugin.error.previewExpired", "PLUGIN_PREVIEW_EXPIRED", "fileId");
        }
        assertArtifactIntact(preview);
        PluginPreviewMetadata metadata = readMetadata(preview);
        assertWarningsConfirmed(metadata, command.confirmedWarnings());

        // 幂等：同一 fileId 已经受理过，就重放，绝不建第二个版本。
        Optional<PluginVersion> bound = versions.findByStagedTarballKey(fileId);
        if (bound.isPresent()) {
            return replay(bound.get());
        }

        // 同空间已有该包名时返回聚合本身，后续「撤回旧待审 / 替换同坐标版本」都要用它。
        Plugin owner = checkPackageNameAvailability(preview.getPackageName(), namespace.getId());
        Long pluginId = owner == null ? null : owner.getId();
        if (owner != null) {
            // 与技能侧 SkillReviewSubmitService 同一条闸门：存在待审的可见范围申请时，
            // 不接受新版本——否则批准时会拿到一个已经换过的版本指针。
            assertNoPendingVisibility(pluginId);
            // 顺序与技能侧 SkillPublishService 一致：先撤回旧的待审版本（6c），再判同坐标（7）。
            // 反过来的话，重传一个正在待审的同名版本会先撞 409，而技能侧允许它被替换。
            withdrawPendingVersions(pluginId, actorId);
            Optional<PluginVersion> existing = versions.findByPluginIdAndVersion(pluginId, preview.getVersion());
            if (existing.isPresent()) {
                PluginVersion matched = existing.get();
                // 已对外存在过的坐标绝不被顶替；只有四个「从未发布」的状态可原地复用（技能侧同集合）。
                if (!PluginGovernanceService.isReplaceableAtPublish(matched.getStatus())) {
                    throw bumpVersion(preview, matched.getStatus().name());
                }
                governance.replaceUnpublishedVersion(owner, matched, actorId, requestIdAccessor.current());
            }
        }
        return createVersion(preview, metadata, namespace, pluginId, visibility, command, actorId,
                autoPublish, auditContext);
    }

    /**
     * 头像动作与 uploadId 必须同进同退：{@code REPLACE} 必须带一个暂存 id，
     * {@code KEEP} 不允许夹带——与技能侧 {@code SkillPublishAppService} 的判据同形。
     */
    private void assertAvatarCommand(PluginPublishCommand command) {
        boolean replace = command.avatarAction() == PluginPublishCommand.AvatarAction.REPLACE;
        boolean hasUpload = command.avatarUploadId() != null
                && !command.avatarUploadId().isBlank();
        if (replace != hasUpload) {
            throw new DomainBadRequestException("error.badRequest");
        }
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
     *
     * @return 归一化后的三项；调用方据此写 {@code source_payload}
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
                                          PluginPreviewMetadata previewMetadata) {
        String displayName = presented.displayNameOverride() != null
                ? presented.displayNameOverride() : previewMetadata.displayName();
        String summary = presented.shortDescriptionOverride() != null
                ? presented.shortDescriptionOverride() : previewMetadata.shortDescription();
        if (displayName != null) {
            plugin.setDisplayName(displayName);
        }
        if (summary != null) {
            plugin.setSummary(summary);
        }
    }

    /** 幂等重放：进行中原样返回，上架失败附 {@code RETRY}，终态报冲突。 */
    private PluginSubmitAccepted replay(PluginVersion existing) {
        if (IN_FLIGHT.contains(existing.getStatus())
                || existing.getStatus() == PluginVersionStatus.PUBLISH_FAILED) {
            return PluginSubmitAccepted.replay(existing.getId(), existing.getStatus());
        }
        throw new DomainConflictException("plugin.error.versionExists",
                "PLUGIN_CONFLICT_VERSION_EXISTS", details(
                        "packageName", packageNameOf(existing),
                        "version", existing.getVersion(),
                        "existingStatus", existing.getStatus().name()));
    }

    private PluginSubmitAccepted createVersion(PluginPreview preview, PluginPreviewMetadata metadata,
                                               Namespace namespace, Long pluginId,
                                               PluginVisibility visibility, PluginPublishCommand command,
                                               String actorId, boolean autoPublish,
                                               AuditRequestContext auditContext) {
        String slug = PluginSlugRules.fromPackageName(preview.getPackageName());
        PluginSourceType sourceType = preview.getSourceType() == PluginPreviewSourceType.GIT
                ? PluginSourceType.GIT : PluginSourceType.NPM;
        PluginSubmitSource submissionSource = preview.getSourceType() == PluginPreviewSourceType.GIT
                ? PluginSubmitSource.GIT : PluginSubmitSource.ZIP;
        PluginVersion created;
        // 展示三项先过长度校验（与技能侧共用同一组上限），再随 source_payload 冻结进版本。
        PluginMetadata presented = presentationOf(
                new PluginMetadata(preview.getPackageName(), null, preview.getVersion(), null, Map.of()),
                command);
        try {
            Plugin plugin = pluginId == null
                    ? plugins.save(new Plugin(namespace.getId(), slug, preview.getPackageName(),
                            actorId, visibility))
                    : plugins.findById(pluginId).orElseThrow();
            // 首次建插件就把标题/简介写上：否则在「我的插件」里只能看到包名，
            // 与技能侧「首次发布即写 displayName/summary」的行为不一致。
            if (pluginId == null) {
                applyInitialPresentation(plugin, presented, metadata);
            }
            created = PluginVersion.newSubmission(plugin.getId(), preview.getVersion(), sourceType,
                    submissionSource, actorId);
            // 与技能侧同构：受理时的可见范围就是本次版本请求的范围，审核通过时写回容器。
            created.setRequestedVisibility(visibility);
            created.setAutoPublish(autoPublish);
            created.setSourcePayload(PluginSubmitPayload.withPresentation(
                    payloadFor(preview, metadata, visibility),
                    presented.displayNameOverride(), presented.shortDescriptionOverride(),
                    presented.overviewOverride()));
            if (sourceType == PluginSourceType.GIT) {
                created.setGitUrl(PluginSubmitPayload.repositoryUrl(created.getSourcePayload())
                        .orElse(null));
                created.setGitCommit(preview.getGitCommit());
                created.setGitResolvedAt(preview.getCreatedAt());
            } else {
                created.setNpmRegistry("");
            }
            created.setSha512(preview.getSha512());
            // 关键一步：版本直接指向预检对象，不做任何拷贝。回收靠「引用即保留」保护它。
            created.setStagedTarballKey(preview.getTarballKey());
            created.setTarballSizeBytes(preview.getSizeBytes());
            created = versions.save(created);
            versions.flush();
            // 头像与受理同一事务：消费暂存并把私有对象键冻结到版本上。
            // 生效时机是上架（版本上架时复制进 dsh/icons），被驳回 / 上架失败则头像不生效。
            if (command.avatarAction() == PluginPublishCommand.AvatarAction.REPLACE) {
                avatarUploads.bind(created, actorId, command.avatarUploadId());
                created = versions.save(created);
            }
        } catch (DataIntegrityViolationException e) {
            // 唯一约束是并发受理的最后一道闸，读侧检查不是原子操作。
            if (hasConstraint(e, "uq_plugin_namespace_slug")
                    || hasConstraint(e, "uq_plugin_package_name")) {
                throw new DomainConflictException("plugin.error.packageNameTaken",
                        "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN", details(
                                "packageName", preview.getPackageName(), "slug", slug,
                                "ownerNamespace", namespace.getSlug()));
            }
            throw bumpVersion(preview, PluginVersionStatus.DRAFT.name());
        }
        recordAccepted(created, preview, namespace.getId(),
                created.getAvatarObjectKey() != null, auditContext);
        return PluginSubmitAccepted.of(created.getId());
    }

    private Map<String, Object> payloadFor(PluginPreview preview, PluginPreviewMetadata metadata,
                                           PluginVisibility visibility) {
        if (preview.getSourceType() != PluginPreviewSourceType.GIT) {
            return PluginSubmitPayload.archive("", visibility);
        }
        Map<String, Object> payload = PluginSubmitPayload.git(
                metadata.repositoryUrl() == null ? "" : metadata.repositoryUrl(), visibility);
        return PluginSubmitPayload.withGitRef(payload, preview.getGitCommit(),
                preview.getCreatedAt());
    }

    /**
     * 篡改检测：受理时只做 {@code exists} + 体积快检，sha512 比对留给代发前的
     * {@code PluginPackageMaterializer}——那里本来就要把字节读出来，再算一次摘要零额外成本。
     */
    private void assertArtifactIntact(PluginPreview preview) {
        String key = preview.getTarballKey();
        if (!objectStorage.exists(key)) {
            throw mismatch(preview);
        }
        ObjectMetadata meta = objectStorage.getMetadata(key);
        if (meta == null || meta.size() != preview.getSizeBytes()) {
            throw mismatch(preview);
        }
    }

    private LocalizedDomainException mismatch(PluginPreview preview) {
        return new DomainConflictException("plugin.error.stagedPackageMismatch",
                "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", details(
                        "packageName", preview.getPackageName(), "version", preview.getVersion()));
    }

    private PluginPreviewMetadata readMetadata(PluginPreview preview) {
        String raw = preview.getMetadataJson();
        if (raw == null || raw.isBlank()) {
            return new PluginPreviewMetadata(0, 0L, List.of(), null);
        }
        try {
            return objectMapper.readValue(raw, PluginPreviewMetadata.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("failed to read plugin preview metadata", e);
        }
    }

    /**
     * 确认项必须覆盖预检产生的全部提示。
     *
     * <p>只校验「有没有漏」，不校验「有没有多」：前端可能因为版本回退多带一个旧的提示码，
     * 那不是风险，拒绝它只会制造无意义的失败。
     */
    private void assertWarningsConfirmed(PluginPreviewMetadata metadata, List<String> confirmed) {
        for (String warning : metadata.warnings()) {
            if (!confirmed.contains(warning)) {
                throw new DomainBadRequestException("plugin.error.warningsUnconfirmed",
                        "PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED",
                        details("unconfirmed", List.of(warning)));
            }
        }
    }

    private String requirePreviewKey(String fileId) {
        if (fileId == null || fileId.isBlank()) {
            throw previewError("plugin.error.previewKeyInvalid", "PLUGIN_PREVIEW_KEY_INVALID",
                    "fileId");
        }
        if (!PluginMarketContract.isPreviewObjectKey(fileId)) {
            // 前缀白名单：只认 plugin/preview/，否则一个 plugin/staging/{别人 versionId}/… 
            // 就能被当成自己的预检包发布出去。
            throw previewError("plugin.error.previewKeyInvalid", "PLUGIN_PREVIEW_KEY_INVALID",
                    "fileId");
        }
        return fileId;
    }

    private PluginVisibility requireVisibility(String raw) {
        if (raw == null || raw.isBlank()) {
            throw visibilityInvalid();
        }
        for (PluginVisibility candidate : PluginVisibility.values()) {
            if (candidate.name().equalsIgnoreCase(raw.trim())) {
                return candidate;
            }
        }
        throw visibilityInvalid();
    }

    private LocalizedDomainException visibilityInvalid() {
        return new DomainBadRequestException("plugin.error.visibilityInvalid",
                "PLUGIN_VALIDATION_VISIBILITY_INVALID", details("field", "visibility",
                "allowedValues", List.of(PluginVisibility.PUBLIC.name(),
                        PluginVisibility.NAMESPACE_ONLY.name(), PluginVisibility.PRIVATE.name())));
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

    /** 不同 fileId、同 {@code name@version}：版本号没升，不是冲突也不是幂等，是用户要改版本号。 */
    private LocalizedDomainException bumpVersion(PluginPreview preview, String existingStatus) {
        return new DomainConflictException("plugin.error.bumpVersion", "PLUGIN_CONFLICT_BUMP_VERSION",
                details("packageName", preview.getPackageName(),
                        "version", preview.getVersion(),
                        "sourceType", preview.getSourceType().dbValue(),
                        "existingStatus", existingStatus));
    }

    private String packageNameOf(PluginVersion version) {
        return plugins.findById(version.getPluginId()).map(Plugin::getPackageName).orElse("");
    }

    /** @param avatarAttached 本次受理是否带上了用户选填的头像（只记布尔，不记对象键） */
    private void recordAccepted(PluginVersion version, PluginPreview preview, Long namespaceId,
                                boolean avatarAttached, AuditRequestContext auditContext) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("packageName", preview.getPackageName());
        detail.put("version", version.getVersion());
        detail.put("sourceType", preview.getSourceType().dbValue());
        detail.put("namespaceId", namespaceId);
        detail.put("versionId", version.getId());
        detail.put("sha512", preview.getSha512());
        detail.put("avatar", avatarAttached);
        // 刻意不写 fileId / 头像对象键：裸对象 key 不进审计 detail（决策定稿 §四「不外溢」）。
        auditLogService.record(version.getCreatedBy(), AUDIT_ACTION_ACCEPTED, "PLUGIN_VERSION",
                version.getId(), requestIdAccessor.current(),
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

    /** 预检相关的 400：{@code details} 只带字段名，不带 key 本身。 */
    private static LocalizedDomainException previewError(String i18nKey, String errorCode,
                                                         String field) {
        return new DomainBadRequestException(i18nKey, errorCode, details("field", field));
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
