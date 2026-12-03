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
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitFieldContract;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityRules;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
 * 提交受理的同步校验路径（design §4.1）。
 *
 * <p>这里只做毫秒级的事：身份/角色、提交能力开关、可见范围必填、字段夹带、一次
 * {@code resolveLatest} 并冻结版本、包名与 {@code name@version} 占用、压缩包安全、唯一索引兜底、
 * 写审计、返回 202。<b>不下载 tarball、不调用 scanner、不推送制品、不写索引</b>——那些全在 worker 里。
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

    private static final Logger log = LoggerFactory.getLogger(PluginSubmitService.class);

    public static final String AUDIT_ACTION_CREATED = "PLUGIN_SUBMISSION_CREATED";

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    private final PluginSubmitRepository submissions;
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
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 既有调用方（未装配 Git）保持原构造器形状。 */
    public PluginSubmitService(PluginSubmitRepository submissions,
                                   PluginRepository plugins,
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
                                   Clock clock) {
        this(submissions, plugins, versions, namespaces, namespaceMembers, npmRegistry, zipExtractor, tarballNormalizer,
                inspector, objectStorage, auditLogService, requestIdAccessor, archiveLimits,
                capabilityConfig, GitSourceConfig.disabled(), clock);
    }

    public PluginSubmitService(PluginSubmitRepository submissions,
                                   PluginRepository plugins,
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
                                   Clock clock) {
        this.submissions = submissions;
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
        Instant frozenAt = Instant.now(clock);
        // 提交时刻唯一一次 resolveLatest：结果立刻冻结进快照，后续链路只认这个值。
        NpmPackageMetadata metadata = npmRegistry.resolveLatest(packageName);
        String resolvedVersion = metadata.version();
        if (resolvedVersion == null || resolvedVersion.isBlank()) {
            throw new PluginApiException("PLUGIN_NPM_PRERELEASE_ONLY", "plugin.error.npmPrereleaseOnly",
                    details(PluginErrorGuidance.NONE, "packageName", packageName, "latestPrerelease", ""));
        }
        Map<String, Object> payload = PluginSubmitPayload.npm(
                packageName, resolvedVersion, frozenAt, visibility);
        PluginSubmit submission = new PluginSubmit(namespace.getId(), actorId,
                PluginSubmitSource.NPM, packageName, resolvedVersion);
        submission.setSourcePayload(payload);
        return persistAccepted(submission, namespace, PluginSubmitSource.NPM, auditContext);
    }

    private PluginSubmitAccepted acceptUpload(PluginSubmitCommand command, Namespace namespace,
                                                  PluginVisibility visibility,
                                                  PluginSubmitSource source, String actorId,
                                                  AuditRequestContext auditContext) {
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
        NpmTarballNormalizer.NormalizedTarball normalized = tarballNormalizer.normalize(archive);

        PluginSubmit submission = new PluginSubmit(namespace.getId(), actorId, source,
                inspection.packageName(), inspection.version());
        submission.setSourcePayload(PluginSubmitPayload.archive(
                safeFileName(command.uploadedFileName()), visibility));
        submission.setTarballSha512(normalized.sha512());
        PluginSubmitAccepted accepted = persistAccepted(submission, namespace, source, auditContext);

        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(accepted.submissionId()));
        storeStagedPackage(stagedKey, normalized);
        PluginSubmit persisted = submissions.findById(accepted.submissionId())
                .orElseThrow(() -> new IllegalStateException("submission disappeared after insert"));
        persisted.setStagedTarballKey(stagedKey);
        submissions.save(persisted);
        log.info("Staged upload accepted: submissionId={}, entries={}, bytes={}",
                accepted.submissionId(), normalized.entryCount(), normalized.uncompressedBytes());
        return accepted;
    }

    private PluginSubmitAccepted persistAccepted(PluginSubmit submission, Namespace namespace,
                                                     PluginSubmitSource source,
                                                     AuditRequestContext auditContext) {
        String packageName = submission.getPackageName();
        String version = submission.getVersion();
        Long pluginId = checkPackageNameAvailability(packageName, namespace.getId());
        if (pluginId != null) {
            versions.findByPluginIdAndVersion(pluginId, version).ifPresent(existing -> {
                throw versionExists(packageName, version, source, existing.getStatus().name());
            });
        }
        submissions.findActiveByPackageNameAndVersion(packageName, version).ifPresent(inFlight -> {
            throw new PluginApiException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT",
                    "plugin.error.submissionInFlight",
                    details(PluginErrorGuidance.NONE,
                            "packageName", packageName, "version", version,
                            "submissionId", inFlight.getId(),
                            "status", inFlight.getStatus().name()));
        });
        PluginSubmit saved;
        try {
            saved = submissions.save(submission);
            submissions.flush();
        } catch (DataIntegrityViolationException e) {
            // 部分唯一索引 uq_plugin_submission_active 兜住并发同包同版本。
            throw new PluginApiException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT",
                    "plugin.error.submissionInFlight",
                    details(PluginErrorGuidance.NONE,
                            "packageName", packageName, "version", version, "submissionId", 0L,
                            "status", "RECEIVED"));
        }
        recordCreated(saved, auditContext);
        return PluginSubmitAccepted.of(saved.getId());
    }

    /**
     * 包名占用三分支（design §4.1）：黑名单 / 已软删未释放 / 已被其他空间收录。
     *
     * @return 同空间已存在时返回其 id（新版本），未占用返回 {@code null}
     */
    private Long checkPackageNameAvailability(String packageName, Long namespaceId) {
        Optional<Plugin> existing = plugins.findActiveByPackageName(packageName);
        if (existing.isEmpty()) {
            if (plugins.existsByPackageNameAndBlockedAtIsNotNull(packageName)) {
                throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED",
                        "plugin.error.packageNameBlocked",
                        details(PluginErrorGuidance.CONTACT_ADMIN, "packageName", packageName));
            }
            return null;
        }
        Plugin plugin = existing.get();
        if (plugin.getBlockedAt() != null || plugin.getStatus() == PluginStatus.BLOCKED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED",
                    "plugin.error.packageNameBlocked",
                    details(PluginErrorGuidance.CONTACT_ADMIN, "packageName", packageName));
        }
        if (plugin.getStatus() == PluginStatus.REMOVED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED",
                    "plugin.error.packageNameReserved",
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
     * Git 来源同步受理（design §4.1）：只做字段夹带检查、地址形态与 host 白名单校验，
     * 不做 ls-remote、不克隆、不读 package.json——那些是异步物化阶段的工作。
     *
     * <p>{@code plugin_submission.package_name/version} 非空，而版本只能从克隆出的
     * package.json 得知；因此这里写入由规范化仓库地址派生的稳定占位坐标，异步物化后
     * 由 {@code PluginSubmitStateService#updateGitCoordinates} 写回真实坐标与版本指纹。
     */
    private PluginSubmitAccepted acceptGit(PluginSubmitCommand command, Namespace namespace,
                                               PluginVisibility visibility, String actorId,
                                               AuditRequestContext auditContext) {
        rejectUnsupportedFields("git", command.rawPayload());
        GitCloneUrl url = GitCloneUrl.parse(command.repositoryUrl(), gitConfig);
        Map<String, Object> payload = PluginSubmitPayload.git(url.canonicalUrl(), visibility);
        String[] coordinates = gitPlaceholderCoordinates(url.canonicalUrl());
        PluginSubmit submission = new PluginSubmit(namespace.getId(), actorId,
                PluginSubmitSource.GIT, coordinates[0], coordinates[1]);
        submission.setSourcePayload(payload);
        return persistAccepted(submission, namespace, PluginSubmitSource.GIT, auditContext);
    }

    /** 从规范化地址派生稳定占位坐标；同步阶段绝不猜包内 name/version。 */
    private static String[] gitPlaceholderCoordinates(String canonicalUrl) {
        String path = canonicalUrl;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        String repo = path.substring(path.lastIndexOf('/') + 1);
        if (repo.endsWith(".git")) {
            repo = repo.substring(0, repo.length() - 4);
        }
        String name = repo.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
        if (name.isBlank()) {
            name = "git-plugin";
        }
        if (!Character.isLetterOrDigit(name.charAt(0))) {
            name = "p-" + name;
        }
        if (name.length() > 180) {
            name = name.substring(0, 180);
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required for git placeholders", e);
        }
        String hash = java.util.HexFormat.of().formatHex(
                digest.digest(canonicalUrl.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return new String[]{name, "0.0.0+git." + hash.substring(0, 12)};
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

    private void storeStagedPackage(String stagedKey, NpmTarballNormalizer.NormalizedTarball normalized) {
        try (ByteArrayInputStream stream = new ByteArrayInputStream(normalized.bytes())) {
            objectStorage.putObject(stagedKey, stream, normalized.bytes().length, "application/gzip");
        } catch (IOException e) {
            throw new IllegalStateException("failed to stage the uploaded package", e);
        }
    }

    private void recordCreated(PluginSubmit submission, AuditRequestContext auditContext) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("packageName", submission.getPackageName());
        detail.put("version", submission.getVersion());
        detail.put("sourceType", submission.getSource().dbValue());
        detail.put("namespaceId", submission.getNamespaceId());
        auditLogService.record(submission.getSubmittedBy(), AUDIT_ACTION_CREATED, "PLUGIN_SUBMISSION",
                submission.getId(), requestIdAccessor.current(),
                auditContext == null ? null : auditContext.clientIp(),
                auditContext == null ? null : auditContext.userAgent(),
                toJson(detail));
    }

    private String toJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize the audit detail", e);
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
