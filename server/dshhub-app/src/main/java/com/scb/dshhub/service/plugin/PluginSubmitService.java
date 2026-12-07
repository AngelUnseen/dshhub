package com.scb.dshhub.service.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginErrorGuidance;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.metadata.PluginPackageInspection;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.validation.PluginSlugRules;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitFieldContract;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityRules;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

/**
 * 提交受理的同步校验路径；Git / npm / 上传包的预检先于受理事务运行。
 *
 * <p>一次受理只做这些事：身份/角色、提交能力开关、可见范围、字段夹带、四来源在请求内
 * 解析包坐标并冻结制品字节、包名与 {@code name@version} 占用、压缩包安全、唯一索引兜底、
 * 写审计，然后创建 {@code Plugin} 与 {@code DRAFT} {@code PluginVersion} 并返回版本 ID。
 * 扫描、审核与代发全部由版本状态机承接，受理路径不再写第二条状态记录。
 *
 * <p>四条不得违反的口径：
 * <ol>
 *   <li>提交能力与「入口置灰」共用 {@link PluginSubmitCapabilityRules} 同一判定（T04）；</li>
 *   <li>{@code visibility} 缺失或非法一律 400，<b>绝不兜底成 PUBLIC</b>；</li>
 *   <li>npm 只调 {@code resolveLatest}，用户路径永不读请求里的版本；</li>
 *   <li>红线之外的失败也必须是稳定 {@code errorCode}，不手写错误体。</li>
 * </ol>
 */
public class PluginSubmitService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.scb.dshhub.repository.PluginVisibilityQueryRepository visibilityRequests;

    private static final Logger log = LoggerFactory.getLogger(PluginSubmitService.class);

    public static final String AUDIT_ACTION_CREATED = "PLUGIN_VERSION_ACCEPTED";

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final NamespaceRepository namespaces;
    private final NpmRegistryPort npmRegistry;
    private final com.scb.dshhub.domain.namespace.NamespaceMemberService namespaceMembers;
    private final SafeZipExtractor zipExtractor;
    private final NpmTarballNormalizer tarballNormalizer;
    private final PluginPackageInspector inspector;
    private final ObjectStorageService objectStorage;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ArchiveLimits archiveLimits;
    private final PluginSubmitCapabilityConfig capabilityConfig;
    private final GitSourceConfig gitConfig;
    private final PluginGitPreflight gitPreflight;
    private final PluginNpmPreflight npmPreflight;
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PluginSubmitService(PluginRepository plugins,
                               PluginVersionRepository versions,
                               NamespaceRepository namespaces,
                               com.scb.dshhub.domain.namespace.NamespaceMemberService namespaceMembers,
                               NpmRegistryPort npmRegistry,
                               SafeZipExtractor zipExtractor,
                               NpmTarballNormalizer tarballNormalizer,
                               PluginPackageInspector inspector,
                               ObjectStorageService objectStorage,
                               AuditLogService auditLogService,
                               RequestIdAccessor requestIdAccessor,
                               ArchiveLimits archiveLimits,
                               PluginSubmitCapabilityConfig capabilityConfig,
                               GitSourceConfig gitConfig,
                               PluginGitPreflight gitPreflight,
                               PluginNpmPreflight npmPreflight,
                               Clock clock) {
        this.plugins = plugins;
        this.versions = versions;
        this.namespaces = namespaces;
        this.namespaceMembers = namespaceMembers;
        this.npmRegistry = npmRegistry;
        this.zipExtractor = zipExtractor;
        this.tarballNormalizer = tarballNormalizer;
        this.inspector = inspector;
        this.objectStorage = objectStorage;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.archiveLimits = archiveLimits;
        this.capabilityConfig = capabilityConfig;
        this.gitConfig = gitConfig == null ? GitSourceConfig.disabled() : gitConfig;
        this.gitPreflight = gitPreflight;
        this.npmPreflight = npmPreflight;
        this.clock = clock;
    }

    @Transactional
    public PluginSubmitAccepted accept(PluginSubmitCommand command,
                                           String actorId,
                                           Map<Long, NamespaceRole> namespaceRoles,
                                           AuditRequestContext auditContext) {
        Namespace namespace = requireNamespace(command.namespaceSlug());
        requireMembership(namespace.getId(), namespaceRoles);
        // 能力开关是同步校验的第一段：与 GET /submit-capabilities 用同一规则（T04）。
        requireSubmitCapability(namespace);
        PluginVisibility visibility = requireVisibility(command.visibility());
        PluginSubmitSource source = requireSource(command.sourceType());

        return switch (source) {
            case NPM -> acceptNpm(command, namespace, visibility, actorId, auditContext);
            case ZIP, FOLDER -> acceptUpload(command, namespace, visibility, source, actorId, auditContext);
            case GIT -> acceptGit(command, namespace, visibility, actorId, auditContext);
        };
    }

    /** Runs Git network and archive inspection before opening the acceptance transaction. */
    public PluginSubmitCommand prepare(PluginSubmitCommand command, String actorId,
                                       Map<Long, NamespaceRole> namespaceRoles) {
        PluginSubmitSource source = requireSource(command.sourceType());
        if (actorId == null || actorId.isBlank()) {
            throw new DomainForbiddenException("plugin.error.noPermission");
        }
        Namespace namespace = requireNamespace(command.namespaceSlug());
        requireMembership(namespace.getId(), namespaceRoles);
        requireSubmitCapability(namespace);
        requireVisibility(command.visibility());
        if (source == PluginSubmitSource.ZIP || source == PluginSubmitSource.FOLDER) {
            return command.withPreparedUpload(prepareUpload(command, source));
        }
        if (source == PluginSubmitSource.NPM) {
            rejectUnsupportedFields("npm", command.rawPayload());
            if (npmPreflight == null) {
                throw new IllegalStateException("npm preflight is not configured");
            }
            return command.withPreparedNpm(npmPreflight.inspect(
                    requirePackageName(command.packageName()), Instant.now(clock)));
        }
        rejectUnsupportedFields("git", command.rawPayload());
        GitCloneUrl url = GitCloneUrl.parse(command.repositoryUrl(), gitConfig);
        if (gitPreflight == null) {
            throw new IllegalStateException("git preflight is not configured");
        }
        return command.withPreparedGit(gitPreflight.inspect(url));
    }

    /**
     * 提交入口可用性的唯一判定来源（design §7.2，tasks.md T04）。
     *
     * <p>只读三处：全局止血开关、团队空间开关、该用户可见空间的状态与类型（一个空间一行）。
     * 顶层 {@code available} = 任一空间可用；顶层 {@code reasonCode} 在无可用空间时给出，
     * 取值按 {@link PluginSubmitCapabilityRules} 的优先级取第一个失败原因（全局关优先）。
     *
     * @param namespaceRoles 当前用户在哪些空间里、什么角色；{@code null}/空表示没有空间
     */
    @Transactional(readOnly = true)
    public PluginSubmitCapabilitiesResponse resolveCapability(Map<Long, NamespaceRole> namespaceRoles) {
        List<Namespace> visible = new ArrayList<>();
        if (namespaceRoles != null && !namespaceRoles.isEmpty()) {
            visible.addAll(namespaces.findByIdIn(namespaceRoles.keySet().stream().toList()));
        }
        visible.sort(Comparator.comparing(Namespace::getSlug,
                Comparator.nullsLast(Comparator.naturalOrder())));

        List<PluginSubmitCapabilitiesResponse.NamespaceCapability> capabilities = new ArrayList<>();
        for (Namespace namespace : visible) {
            if (namespace == null) {
                continue;
            }
            boolean needsReview = needsReview(namespace);
            PluginSubmitCapabilityRules.Capability capability = evaluateCapability(namespace, needsReview);
            capabilities.add(PluginSubmitCapabilitiesResponse.NamespaceCapability.of(
                    namespace.getSlug(),
                    needsReview ? PluginSubmitCapabilityRules.KIND_TEAM : PluginSubmitCapabilityRules.KIND_PERSONAL,
                    capability));
        }

        boolean available = capabilities.stream()
                .anyMatch(PluginSubmitCapabilitiesResponse.NamespaceCapability::available);
        return new PluginSubmitCapabilitiesResponse(available, available ? null : topLevelReason(capabilities),
                capabilities);
    }

    /**
     * 顶层原因码：全局关优先，其次团队未开放，最后空间未开放。
     * 一个空间都没有时按「空间未开放」处理（fail-closed，绝不返回「可用」）。
     */
    private String topLevelReason(List<PluginSubmitCapabilitiesResponse.NamespaceCapability> capabilities) {
        if (!capabilityConfig.globalPublishEnabled()) {
            return PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED;
        }
        boolean teamNotReady = capabilities.stream()
                .anyMatch(capability -> PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY
                        .equals(capability.reasonCode()));
        if (teamNotReady) {
            return PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY;
        }
        return PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED;
    }

    private boolean needsReview(Namespace namespace) {
        return PluginSubmitCapabilityRules.isTeam(namespace.getType())
                && !namespaceMembers.isSingleMemberTeam(namespace);
    }

    private PluginSubmitCapabilityRules.Capability evaluateCapability(Namespace namespace, boolean needsReview) {
        return PluginSubmitCapabilityRules.evaluate(namespace.getType(), namespace.getStatus(),
                capabilityConfig.globalPublishEnabled(), capabilityConfig.teamSpaceSubmitEnabled() || !needsReview);
    }

    /**
     * 绕过 UI 直连时的拒绝：判定与「入口置灰」完全同源，不可用时不可能过。
     *
     * <p>错误码归属（<b>不新增码</b>，design §7.4.1 只有两条 403 能力码）：
     * <ul>
     *   <li>{@code publishDisabled}（全局止血）→ {@code PLUGIN_AUTH_PUBLISH_DISABLED}（403）；</li>
     *   <li>{@code reviewNotReady}（团队空间开关未开）→ {@code PLUGIN_AUTH_REVIEW_NOT_READY}（403）；</li>
     *   <li>{@code spaceNotEnabled}（空间冻结/归档）→ 复用<b>既有</b>命名空间生命周期守卫
     *       {@link #assertNamespaceWritable}，与技能发布链路
     *       （{@code SkillPublishService#assertNamespaceWritable}）同一套消息码
     *       （{@code error.namespace.frozen} / {@code error.namespace.archived}，400）。
     *       这里不为「空间生命周期」再造插件错误码：平台对冻结/归档空间的写入拦截本来就是
     *       400 + 命名空间语义，插件提交沿用同一条口径，前端据 400 渲染「空间不可写入」。</li>
     * </ul>
     */
    private void requireSubmitCapability(Namespace namespace) {
        PluginSubmitCapabilityRules.Capability capability = evaluateCapability(namespace, needsReview(namespace));
        if (capability.available()) {
            return;
        }
        String reasonCode = capability.reasonCode();
        if (PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED.equals(reasonCode)) {
            throw new PluginApiException("PLUGIN_AUTH_PUBLISH_DISABLED",
                    "plugin.error.uploadSourceDisabled",
                    details(PluginErrorGuidance.CONTACT_ADMIN, "reasonCode", reasonCode));
        }
        if (PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY.equals(reasonCode)) {
            throw new PluginApiException("PLUGIN_AUTH_REVIEW_NOT_READY",
                    "plugin.error.uploadSourceDisabled",
                    details(PluginErrorGuidance.NONE, "reasonCode", reasonCode));
        }
        assertNamespaceWritable(namespace, reasonCode);
    }

    /**
     * 空间生命周期守卫：非 {@code ACTIVE} 的空间一律不可写入。
     *
     * <p>与 {@code SkillPublishService#assertNamespaceWritable}（domain 层技能发布路径）
     * 逐字对齐：<b>同一个异常类型、同一组消息码</b>，不另起一套。
     * 兜底分支（状态既不是 FROZEN 也不是 ARCHIVED，含 {@code null}）按能力不足拒绝，
     * <b>绝不放行</b>——未知状态视为不可写才是 fail-closed。
     */
    private void assertNamespaceWritable(Namespace namespace, String reasonCode) {
        NamespaceStatus status = namespace.getStatus();
        if (status == NamespaceStatus.FROZEN) {
            throw new DomainBadRequestException("error.namespace.frozen", namespace.getSlug());
        }
        if (status == NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.archived", namespace.getSlug());
        }
        throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION",
                "plugin.error.noPermission",
                details(PluginErrorGuidance.NONE, "reasonCode", reasonCode));
    }

    private PluginSubmitAccepted acceptNpm(PluginSubmitCommand command, Namespace namespace,
                                               PluginVisibility visibility, String actorId,
                                               AuditRequestContext auditContext) {
        rejectUnsupportedFields("npm", command.rawPayload());
        String packageName = requirePackageName(command.packageName());
        // 提交时刻唯一一次 resolveLatest：结果立刻冻结进快照，后续链路只认这个值。
        PluginNpmPreflight.Result prepared = command.preparedNpm();
        Instant frozenAt = prepared == null ? Instant.now(clock) : prepared.resolvedAt();
        NpmPackageMetadata metadata = prepared == null ? npmRegistry.resolveLatest(packageName) : null;
        String resolvedVersion = prepared == null ? metadata.version() : prepared.version();
        if (resolvedVersion == null || resolvedVersion.isBlank()) {
            throw new PluginApiException("PLUGIN_NPM_PRERELEASE_ONLY", "plugin.error.npmPrereleaseOnly",
                    details(PluginErrorGuidance.NONE, "packageName", packageName, "latestPrerelease", ""));
        }
        Map<String, Object> payload = PluginSubmitPayload.npm(
                packageName, resolvedVersion, frozenAt, visibility);
        return acceptVersion(namespace, PluginSubmitSource.NPM, visibility, actorId, packageName,
                resolvedVersion, payload, null,
                prepared == null ? null : prepared.tarball(),
                prepared == null ? null : prepared.sha512(), auditContext);
    }

    private void stagePreparedBytes(String key, byte[] bytes) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            if (status != STATUS_COMMITTED) {
                                try { objectStorage.deleteObject(key); }
                                catch (RuntimeException e) { log.warn("Failed to clean rolled-back plugin staging object"); }
                            }
                        }
                    });
        }
        objectStorage.putObject(key, new ByteArrayInputStream(bytes), bytes.length, "application/gzip");
    }

    private PluginSubmitAccepted acceptUpload(PluginSubmitCommand command, Namespace namespace,
                                                  PluginVisibility visibility,
                                                  PluginSubmitSource source, String actorId,
                                                  AuditRequestContext auditContext) {
        PluginSubmitCommand.PreparedUpload prepared = command.preparedUpload() == null
                ? prepareUpload(command, source) : command.preparedUpload();
        PluginPackageInspection inspection = prepared.inspection();
        NpmTarballNormalizer.NormalizedTarball normalized = prepared.tarball();
        Map<String, Object> payload = PluginSubmitPayload.archive(
                safeFileName(command.uploadedFileName()), visibility);
        PluginSubmitAccepted accepted = acceptVersion(namespace, source, visibility, actorId,
                inspection.packageName(), inspection.version(), payload, null,
                normalized.bytes(), normalized.sha512(), auditContext);
        log.info("Staged upload accepted: versionId={}, entries={}, bytes={}",
                accepted.versionId(), normalized.entryCount(), normalized.uncompressedBytes());
        return accepted;
    }

    private PluginSubmitCommand.PreparedUpload prepareUpload(PluginSubmitCommand command,
                                                              PluginSubmitSource source) {
        if (!npmRegistry.supportsPublication()) {
            throw new PluginApiException("PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED", "plugin.error.uploadSourceDisabled");
        }
        requireUploadPayload(command);
        if (command.uploadedSize() > MAX_UPLOAD_BYTES) {
            throw new PluginApiException("PLUGIN_ARCHIVE_TOO_LARGE", "plugin.error.archiveTooLarge",
                    details(PluginErrorGuidance.FIX_ARCHIVE,
                            "actualBytes", command.uploadedSize(), "limitBytes", MAX_UPLOAD_BYTES));
        }
        PackageArchive archive = zipExtractor.extract(
                new ByteArrayInputStream(command.uploadedBytes()),
                archiveLimits, command.uploadedSize());
        PackageArchive.File packageJson = archive.findRootFile("package.json")
                .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage",
                        details(PluginErrorGuidance.FIX_PACKAGE_JSON, "sourceType", source.dbValue())));
        PluginPackageInspection inspection = inspector.inspectPackageJson(packageJson.bytes());
        return new PluginSubmitCommand.PreparedUpload(inspection, tarballNormalizer.normalize(archive));
    }

    /**
     * 受理事务唯一写入点：冲突检查 → 建插件/取插件 → 建 {@code DRAFT} 版本 → 按版本 ID 暂存。
     *
     * <p>对象存储写入发生在事务内，但回滚时由 {@link #stagePreparedBytes} 注册的
     * afterCompletion 清理，绝不让数据库回滚留下一个孤儿对象。
     */
    private PluginSubmitAccepted acceptVersion(Namespace namespace, PluginSubmitSource source,
                                               PluginVisibility visibility, String actorId,
                                               String packageName, String version,
                                               Map<String, Object> payload, PluginGitPreflight.Result git,
                                               byte[] stagedBytes, String sha512,
                                               AuditRequestContext auditContext) {
        Long pluginId = checkPackageNameAvailability(packageName, namespace.getId());
        if (pluginId != null) {
            versions.findByPluginIdAndVersion(pluginId, version).ifPresent(existing -> {
                throw versionExists(packageName, version, source, existing.getStatus().name());
            });
        }
        String slug = PluginSlugRules.fromPackageName(packageName);
        if (pluginId == null && plugins.findByNamespaceIdAndSlug(namespace.getId(), slug).isPresent()) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
                    "plugin.error.packageNameTaken",
                    details(PluginErrorGuidance.CONTACT_OWNER,
                            "packageName", packageName, "slug", slug,
                            "ownerNamespace", namespace.getSlug()));
        }
        PluginVersion acceptedVersion;
        try {
            Plugin plugin = pluginId == null
                    ? plugins.save(new Plugin(namespace.getId(), slug, packageName, actorId, visibility))
                    : plugins.findById(pluginId).orElseThrow();
            PluginSourceType sourceType = source == PluginSubmitSource.GIT
                    ? PluginSourceType.GIT : PluginSourceType.NPM;
            acceptedVersion = PluginVersion.newSubmission(plugin.getId(), version,
                    sourceType, source, actorId);
            acceptedVersion.setSourcePayload(payload);
            if (sourceType == PluginSourceType.GIT) {
                acceptedVersion.setGitUrl(PluginSubmitPayload.repositoryUrl(payload).orElseThrow());
                acceptedVersion.setGitCommit(git.ref().commit());
                acceptedVersion.setGitBranch(git.ref().branch());
                acceptedVersion.setGitResolvedAt(git.ref().resolvedAt());
            } else {
                acceptedVersion.setNpmRegistry("");
            }
            if (sha512 != null) {
                acceptedVersion.setSha512(sha512);
            }
            acceptedVersion = versions.save(acceptedVersion);
            versions.flush();
        } catch (DataIntegrityViolationException e) {
            // Unique constraints serialize concurrent acceptance after the read-side checks.
            if (hasConstraint(e, "uq_plugin_namespace_slug")
                    || hasConstraint(e, "uq_plugin_package_name")) {
                throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
                        "plugin.error.packageNameTaken",
                        details(PluginErrorGuidance.CONTACT_OWNER,
                                "packageName", packageName, "slug", slug,
                                "ownerNamespace", namespace.getSlug()));
            }
            throw versionExists(packageName, version, source, "DRAFT");
        }
        if (stagedBytes != null) {
            String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(acceptedVersion.getId()));
            stagePreparedBytes(stagedKey, stagedBytes);
            acceptedVersion.setStagedTarballKey(stagedKey);
            acceptedVersion.setTarballSizeBytes((long) stagedBytes.length);
            versions.save(acceptedVersion);
        }
        recordCreated(acceptedVersion, source, namespace.getId(), auditContext);
        return PluginSubmitAccepted.of(acceptedVersion.getId());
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

    /**
     * 包名占用两分支（design §4.1）：已被归档的插件占用 / 已被其他空间收录。
     *
     * @return 同空间已存在时返回其 id（新版本），未占用返回 {@code null}
     */
    private Long checkPackageNameAvailability(String packageName, Long namespaceId) {
        Optional<Plugin> existing = plugins.findLockedActiveByPackageName(packageName);
        if (existing.isEmpty()) {
            return null;
        }
        Plugin plugin = existing.get();
        if (visibilityRequests != null && visibilityRequests.pending(plugin.getId()).isPresent())
            throw new com.scb.dshhub.domain.shared.exception.DomainConflictException("error.skill.visibility.pending");
        if (plugin.getStatus() == PluginStatus.ARCHIVED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED",
                    "plugin.error.packageNameArchived",
                    details(PluginErrorGuidance.CONTACT_ADMIN, "packageName", packageName));
        }
        if (!plugin.getNamespaceId().equals(namespaceId)) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
                    "plugin.error.packageNameTaken",
                    details(PluginErrorGuidance.CONTACT_OWNER, "packageName", packageName,
                            "ownerNamespace", plugin.getNamespaceId()));
        }
        return plugin.getId();
    }

    /**
     * 同 {@code name@version} 已存在（409）。
     *
     * <p>{@code details} 必须带 {@code sourceType} 与 {@code existingStatus}：两句提示
     * （git「请先在仓库中升级版本号再提交」/ npm「请先在上游 npm 发布新版本后重新提交」）
     * 由 {@code details.sourceType} 决定，<b>绝不由文案反推来源</b>（design §7.4.1 B 族）。
     */
    private PluginApiException versionExists(String packageName, String version,
                                             PluginSubmitSource source, String existingStatus) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("packageName", packageName);
        details.put("version", version);
        details.put("sourceType", source.dbValue());
        details.put("existingStatus", existingStatus);
        details.put(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.BUMP_VERSION.code());
        return new PluginApiException("PLUGIN_CONFLICT_VERSION_EXISTS", "plugin.error.versionExists", details);
    }

    private Namespace requireNamespace(String namespaceSlug) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainForbiddenException("plugin.error.noPermission"));
    }

    private void requireMembership(Long namespaceId, Map<Long, NamespaceRole> namespaceRoles) {
        if (namespaceRoles == null || !namespaceRoles.containsKey(namespaceId)) {
            throw new DomainForbiddenException("plugin.error.noPermission");
        }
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

    private PluginApiException visibilityInvalid() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("field", "visibility");
        details.put("allowedValues", List.of(PluginVisibility.PUBLIC.name(),
                PluginVisibility.NAMESPACE_ONLY.name(), PluginVisibility.PRIVATE.name()));
        details.put(PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code());
        return new PluginApiException("PLUGIN_VALIDATION_VISIBILITY_INVALID",
                "plugin.error.visibilityInvalid", details);
    }

    private PluginSubmitSource requireSource(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        try {
            return PluginSubmitSource.fromDbValue(raw.trim().toLowerCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new DomainBadRequestException("error.badRequest");
        }
    }

    private String requirePackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        String trimmed = packageName.trim();
        if (!trimmed.matches("^(?:@[a-z0-9][a-z0-9._-]*/)?[a-z0-9][a-z0-9._-]*$")) {
            throw new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
                    "plugin.error.invalidPackage",
                    details(PluginErrorGuidance.FIX_PACKAGE_JSON,
                            "field", "name", "reason", "not an npm name"));
        }
        return trimmed;
    }

    private void rejectUnsupportedFields(String source, Map<String, Object> payload) {
        List<String> forbidden = PluginSubmitFieldContract.findUnsupportedFields(source, payload);
        if (forbidden.isEmpty()) {
            return;
        }
        String errorCode = "git".equals(source)
                ? PluginSubmitFieldContract.GIT_FIELD_ERROR_CODE
                : PluginSubmitFieldContract.NPM_VERSION_ERROR_CODE;
        String i18nKey = "git".equals(source)
                ? "plugin.error.gitFieldNotSupported"
                : "plugin.error.versionFieldNotSupported";
        throw new PluginApiException(errorCode, i18nKey,
                details(PluginErrorGuidance.NONE, "forbiddenFields", forbidden));
    }

    /**
     * Git 来源在受理时解析默认分支、浅克隆并读取根目录 package.json；
     * 真实坐标和版本指纹一起写入来源快照。
     */
    private PluginSubmitAccepted acceptGit(PluginSubmitCommand command, Namespace namespace,
                                               PluginVisibility visibility, String actorId,
                                               AuditRequestContext auditContext) {
        rejectUnsupportedFields("git", command.rawPayload());
        GitCloneUrl url = GitCloneUrl.parse(command.repositoryUrl(), gitConfig);
        Map<String, Object> payload = PluginSubmitPayload.git(url.canonicalUrl(), visibility);
        if (gitPreflight == null) {
            throw new IllegalStateException("git preflight is not configured");
        }
        PluginGitPreflight.Result inspected = command.preparedGit() == null
                ? gitPreflight.inspect(url) : command.preparedGit();
        payload = PluginSubmitPayload.withGitRef(payload, inspected.ref().branch(),
                inspected.ref().commit(), inspected.ref().resolvedAt());
        return acceptVersion(namespace, PluginSubmitSource.GIT, visibility, actorId,
                inspected.packageName(), inspected.version(), payload, inspected,
                inspected.tarball(), inspected.sha512(), auditContext);
    }

    private void requireUploadPayload(PluginSubmitCommand command) {
        if (!command.isUpload() || command.uploadedSize() == 0) {
            throw new DomainBadRequestException("error.badRequest");
        }
    }

    private String safeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }
        String name = rawName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        return base.length() <= 255 ? base : base.substring(base.length() - 255);
    }

    private void recordCreated(PluginVersion version, PluginSubmitSource source, Long namespaceId,
                               AuditRequestContext auditContext) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("packageName", plugins.findById(version.getPluginId())
                .map(Plugin::getPackageName).orElse(""));
        detail.put("version", version.getVersion());
        detail.put("sourceType", source.dbValue());
        detail.put("namespaceId", namespaceId);
        detail.put("versionId", version.getId());
        auditLogService.record(version.getCreatedBy(), AUDIT_ACTION_CREATED, "PLUGIN_VERSION",
                version.getId(), requestIdAccessor.current(),
                auditContext == null ? null : auditContext.clientIp(),
                auditContext == null ? null : auditContext.userAgent(),
                toJson(detail));
    }

    private String toJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize the audit getPluginDetail", e);
        }
    }

    /** 供 T04 复用的包名派生规则入口（slug 唯一来源）。 */
    public static String slugFor(String packageName) {
        return PluginSlugRules.fromPackageName(packageName);
    }

    /**
     * 组 {@code details}：先放关键字段，最后统一放 {@code guidance}。
     *
     * <p>design §7.4.1 的每条错误都必带 {@code guidance}（可自修动作枚举 / {@code NONE}），
     * 前端据它决定渲染哪个按钮，而不是读文案。缺了它前端只能猜，因此这里用统一入口把它补齐。
     *
     * <p>参数是 {@link PluginErrorGuidance} 而不是 {@code String}：8 个取值只有一处定义，
     * 抛点写错编译不过，不会出现「服务端下发前端不认识的动作值」。
     *
     * @param guidance §7.4.1 的可自修动作枚举
     * @param pairs    交替的 key/value，长度必须为偶数
     */
    private static Map<String, Object> details(PluginErrorGuidance guidance, Object... pairs) {
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("details pairs must be key/value tuples");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            map.put(String.valueOf(pairs[index]), pairs[index + 1]);
        }
        map.put(PluginErrorGuidance.DETAILS_KEY, guidance.code());
        return map;
    }
}
