package com.iflytek.dshhub.service.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.ArchiveLimits;
import com.iflytek.dshhub.domain.plugin.NpmPackageMetadata;
import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginMarketContract;
import com.iflytek.dshhub.domain.plugin.PluginPackageInspection;
import com.iflytek.dshhub.domain.plugin.PluginPackageInspector;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginSlugRules;
import com.iflytek.dshhub.domain.plugin.PluginStatus;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionFieldContract;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionPayload;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.iflytek.dshhub.infra.plugin.archive.PackageArchive;
import com.iflytek.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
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
 * <p>这里只做毫秒级的事：身份/角色、可见范围必填、字段夹带、一次 {@code resolveLatest} 并冻结版本、
 * 包名与 {@code name@version} 占用、压缩包安全、唯一索引兜底、写审计、返回 202。
 * <b>不下载 tarball、不调用 scanner、不推送制品、不写索引</b>——那些全在 worker 里。
 *
 * <p>三条不得违反的口径：
 * <ol>
 *   <li>{@code visibility} 缺失或非法一律 400，<b>绝不兜底成 PUBLIC</b>；</li>
 *   <li>npm 只调 {@code resolveLatest}，用户路径永不读请求里的版本；</li>
 *   <li>红线之外的失败也必须是稳定 {@code errorCode}，不手写错误体。</li>
 * </ol>
 */
public class PluginSubmissionService {

    private static final Logger log = LoggerFactory.getLogger(PluginSubmissionService.class);

    public static final String AUDIT_ACTION_CREATED = "PLUGIN_SUBMISSION_CREATED";

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    private final PluginSubmissionRepository submissions;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final NamespaceRepository namespaces;
    private final NpmRegistryPort npmRegistry;
    private final SafeZipExtractor zipExtractor;
    private final NpmTarballNormalizer tarballNormalizer;
    private final PluginPackageInspector inspector;
    private final ObjectStorageService objectStorage;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final ArchiveLimits archiveLimits;
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PluginSubmissionService(PluginSubmissionRepository submissions,
                                   PluginRepository plugins,
                                   PluginVersionRepository versions,
                                   NamespaceRepository namespaces,
                                   NpmRegistryPort npmRegistry,
                                   SafeZipExtractor zipExtractor,
                                   NpmTarballNormalizer tarballNormalizer,
                                   PluginPackageInspector inspector,
                                   ObjectStorageService objectStorage,
                                   AuditLogService auditLogService,
                                   RequestIdAccessor requestIdAccessor,
                                   ArchiveLimits archiveLimits,
                                   Clock clock) {
        this.submissions = submissions;
        this.plugins = plugins;
        this.versions = versions;
        this.namespaces = namespaces;
        this.npmRegistry = npmRegistry;
        this.zipExtractor = zipExtractor;
        this.tarballNormalizer = tarballNormalizer;
        this.inspector = inspector;
        this.objectStorage = objectStorage;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.archiveLimits = archiveLimits;
        this.clock = clock;
    }

    @Transactional
    public PluginSubmissionAccepted accept(PluginSubmissionCommand command,
                                           String actorId,
                                           Map<Long, NamespaceRole> namespaceRoles,
                                           AuditRequestContext auditContext) {
        Namespace namespace = requireNamespace(command.namespaceSlug());
        requireMembership(namespace.getId(), namespaceRoles);
        PluginVisibility visibility = requireVisibility(command.visibility());
        PluginSubmissionSource source = requireSource(command.sourceType());

        return switch (source) {
            case NPM -> acceptNpm(command, namespace, visibility, actorId, auditContext);
            case ZIP, FOLDER -> acceptUpload(command, namespace, visibility, source, actorId, auditContext);
            case GIT -> rejectGitSource(command);
        };
    }

    private PluginSubmissionAccepted acceptNpm(PluginSubmissionCommand command, Namespace namespace,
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
                    Map.of("packageName", packageName, "latestPrerelease", ""));
        }
        Map<String, Object> payload = PluginSubmissionPayload.npm(
                packageName, resolvedVersion, frozenAt, visibility);
        PluginSubmission submission = new PluginSubmission(namespace.getId(), actorId,
                PluginSubmissionSource.NPM, packageName, resolvedVersion);
        submission.setSourcePayload(payload);
        return persistAccepted(submission, namespace, PluginSubmissionSource.NPM, auditContext);
    }

    private PluginSubmissionAccepted acceptUpload(PluginSubmissionCommand command, Namespace namespace,
                                                  PluginVisibility visibility,
                                                  PluginSubmissionSource source, String actorId,
                                                  AuditRequestContext auditContext) {
        requireUploadPayload(command);
        if (command.uploadedSize() > MAX_UPLOAD_BYTES) {
            throw new PluginApiException("PLUGIN_ARCHIVE_TOO_LARGE", "plugin.error.archiveTooLarge",
                    Map.of("actualBytes", command.uploadedSize(), "limitBytes", MAX_UPLOAD_BYTES));
        }
        PackageArchive archive = zipExtractor.extract(
                new ByteArrayInputStream(command.uploadedBytes()),
                archiveLimits, command.uploadedSize());
        PackageArchive.File packageJson = archive.findRootFile("package.json")
                .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage", Map.of("sourceType", source.dbValue())));
        PluginPackageInspection inspection = inspector.inspectPackageJson(packageJson.bytes());
        NpmTarballNormalizer.NormalizedTarball normalized = tarballNormalizer.normalize(archive);

        PluginSubmission submission = new PluginSubmission(namespace.getId(), actorId, source,
                inspection.packageName(), inspection.version());
        submission.setSourcePayload(PluginSubmissionPayload.archive(
                safeFileName(command.uploadedFileName()), visibility));
        submission.setTarballSha512(normalized.sha512());
        PluginSubmissionAccepted accepted = persistAccepted(submission, namespace, source, auditContext);

        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(accepted.submissionId()));
        storeStagedPackage(stagedKey, normalized);
        PluginSubmission persisted = submissions.findById(accepted.submissionId())
                .orElseThrow(() -> new IllegalStateException("submission disappeared after insert"));
        persisted.setStagedTarballKey(stagedKey);
        submissions.save(persisted);
        log.info("Staged upload accepted: submissionId={}, entries={}, bytes={}",
                accepted.submissionId(), normalized.entryCount(), normalized.uncompressedBytes());
        return accepted;
    }

    private PluginSubmissionAccepted persistAccepted(PluginSubmission submission, Namespace namespace,
                                                     PluginSubmissionSource source,
                                                     AuditRequestContext auditContext) {
        String packageName = submission.getPackageName();
        String version = submission.getVersion();
        Long pluginId = checkPackageNameAvailability(packageName, namespace.getId());
        if (pluginId != null) {
            versions.findByPluginIdAndVersion(pluginId, version).ifPresent(existing -> {
                throw versionExists(packageName, version, source);
            });
        }
        submissions.findActiveByPackageNameAndVersion(packageName, version).ifPresent(inFlight -> {
            throw new PluginApiException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT",
                    "plugin.error.submissionInFlight",
                    Map.of("packageName", packageName, "version", version,
                            "submissionId", inFlight.getId(),
                            "status", inFlight.getStatus().name()));
        });
        PluginSubmission saved;
        try {
            saved = submissions.save(submission);
            submissions.flush();
        } catch (DataIntegrityViolationException e) {
            // 部分唯一索引 uq_plugin_submission_active 兜住并发同包同版本。
            throw new PluginApiException("PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT",
                    "plugin.error.submissionInFlight",
                    Map.of("packageName", packageName, "version", version, "submissionId", 0L,
                            "status", "RECEIVED"));
        }
        recordCreated(saved, auditContext);
        return PluginSubmissionAccepted.of(saved.getId());
    }

    /**
     * 包名占用三分支（design §4.1）：黑名单 / 已软删未释放 / 已被其他空间收录。
     *
     * @return 同空间已存在时返回其 id（新版本），未占用返回 {@code null}
     */
    private Long checkPackageNameAvailability(String packageName, Long namespaceId) {
        Optional<Plugin> existing = plugins.findActiveByPackageName(packageName);
        if (existing.isEmpty()) {
            return null;
        }
        Plugin plugin = existing.get();
        if (plugin.getStatus() == PluginStatus.BLOCKED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED",
                    "plugin.error.packageNameBlocked", Map.of("packageName", packageName));
        }
        if (plugin.getStatus() == PluginStatus.REMOVED) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED",
                    "plugin.error.packageNameReserved", Map.of("packageName", packageName));
        }
        if (!plugin.getNamespaceId().equals(namespaceId)) {
            throw new PluginApiException("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
                    "plugin.error.packageNameTaken",
                    Map.of("packageName", packageName, "ownerNamespace", plugin.getNamespaceId()));
        }
        return plugin.getId();
    }

    private PluginApiException versionExists(String packageName, String version,
                                             PluginSubmissionSource source) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("packageName", packageName);
        details.put("version", version);
        details.put("sourceType", source.dbValue());
        details.put("guidance", "BUMP_VERSION");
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
        details.put("guidance", "NONE");
        return new PluginApiException("PLUGIN_VALIDATION_VISIBILITY_INVALID",
                "plugin.error.visibilityInvalid", details);
    }

    private PluginSubmissionSource requireSource(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        try {
            return PluginSubmissionSource.fromDbValue(raw.trim().toLowerCase(java.util.Locale.ROOT));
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
                    "plugin.error.invalidPackage", Map.of("field", "name", "reason", "not an npm name"));
        }
        return trimmed;
    }

    private void rejectUnsupportedFields(String source, Map<String, Object> payload) {
        List<String> forbidden = PluginSubmissionFieldContract.findUnsupportedFields(source, payload);
        if (forbidden.isEmpty()) {
            return;
        }
        String errorCode = "git".equals(source)
                ? PluginSubmissionFieldContract.GIT_FIELD_ERROR_CODE
                : PluginSubmissionFieldContract.NPM_VERSION_ERROR_CODE;
        String i18nKey = "git".equals(source)
                ? "plugin.error.gitFieldNotSupported"
                : "plugin.error.versionFieldNotSupported";
        throw new PluginApiException(errorCode, i18nKey, Map.of("forbiddenFields", forbidden));
    }

    /**
     * Git 来源的受理链路在 T14 交付（版本解析与浅克隆都是重网络调用，不在同步预算内）。
     * 这里<b>不猜、不降级</b>：字段拦截照常生效，正常请求按"来源尚不可用"fail closed。
     */
    private PluginSubmissionAccepted rejectGitSource(PluginSubmissionCommand command) {
        rejectUnsupportedFields("git", command.rawPayload());
        throw new PluginApiException("PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED",
                "plugin.error.uploadSourceDisabled", Map.of("reasonCode", "gitSourceNotReady"));
    }

    private void requireUploadPayload(PluginSubmissionCommand command) {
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

    private void recordCreated(PluginSubmission submission, AuditRequestContext auditContext) {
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
}
