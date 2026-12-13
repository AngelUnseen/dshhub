package com.scb.dshhub.service;

import com.scb.dshhub.service.plugin.PluginStoredFileReader;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.DomainUnauthenticatedException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.domain.shared.exception.DomainGoneException;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.cache.PluginStagedFileIndexCache;
import com.scb.dshhub.config.PluginStagedFileProperties;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginArchiveReaderPort;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.dto.ReviewSkillDetailResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 插件审核的版本详情、扫描证据与暂存包文件读取。
 */
@Service
public class ReviewPluginDetailAppService {

    private static final Logger log = LoggerFactory.getLogger(ReviewPluginDetailAppService.class);

    private static final String METRIC_NAME = "dshhub.plugin.staged_file";
    private static final int SHA512_PREFIX_LENGTH = 16;
    private static final int MAX_PATH_LENGTH = 1024;

    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final PluginRepository pluginRepository;
    private final NamespaceRepository namespaceRepository;
    private final ReviewPermissionChecker reviewPermissionChecker;
    private final RbacService rbacService;
    private final ObjectStorageService objectStorageService;
    private final PluginArchiveReaderPort pluginArchiveReaderPort;
    private final PluginStoredFileReader storedFileReader;
    private final PluginStagedFileIndexCache pluginStagedFileIndexCache;
    private final PluginStagedFileProperties pluginStagedFileProperties;
    private final ArchiveLimits archiveLimits;
    /** 构建开关与源码上限：审核看的是源码行，逐文件行数可能超过发布包上限。 */
    private final com.scb.dshhub.config.PluginBuildProperties buildProperties;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final RequestIdAccessor requestIdAccessor;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final com.scb.dshhub.domain.security.SecurityAuditRepository audits;
    private final PluginIconStorePort pluginIconStorePort;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;
    private final ExecutorService readExecutor;

    public ReviewPluginDetailAppService(PluginVersionRepository pluginVersionRepository,
                                        PluginFileRepository pluginFileRepository,
                                        ReviewTaskRepository reviewTaskRepository,
                                        PluginRepository pluginRepository,
                                        NamespaceRepository namespaceRepository,
                                        ReviewPermissionChecker reviewPermissionChecker,
                                        RbacService rbacService,
                                        ObjectStorageService objectStorageService,
                                        PluginArchiveReaderPort pluginArchiveReaderPort,
                                        PluginStoredFileReader storedFileReader,
                                        PluginStagedFileIndexCache pluginStagedFileIndexCache,
                                        PluginStagedFileProperties pluginStagedFileProperties,
                                        ArchiveLimits archiveLimits,
                                        com.scb.dshhub.config.PluginBuildProperties buildProperties,
                                        AuditLogService auditLogService, ObjectMapper objectMapper,
                                        RequestIdAccessor requestIdAccessor,
                                        MeterRegistry meterRegistry,
                                        Clock clock,
                                        com.scb.dshhub.domain.security.SecurityAuditRepository audits,
                                        PluginIconStorePort pluginIconStorePort,
                                        PluginPublicUrlBuilder pluginPublicUrlBuilder) {
        this.pluginVersionRepository = pluginVersionRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.reviewTaskRepository = reviewTaskRepository;
        this.pluginRepository = pluginRepository;
        this.namespaceRepository = namespaceRepository;
        this.reviewPermissionChecker = reviewPermissionChecker;
        this.rbacService = rbacService;
        this.objectStorageService = objectStorageService;
        this.pluginArchiveReaderPort = pluginArchiveReaderPort;
        this.storedFileReader = storedFileReader;
        this.pluginStagedFileIndexCache = pluginStagedFileIndexCache;
        this.pluginStagedFileProperties = pluginStagedFileProperties;
        this.archiveLimits = archiveLimits;
        this.buildProperties = buildProperties;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.requestIdAccessor = requestIdAccessor;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.audits = audits;
        this.pluginIconStorePort = pluginIconStorePort;
        this.pluginPublicUrlBuilder = pluginPublicUrlBuilder;
        this.readExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 释放读取执行器（应用关闭或测试结束时调用）。
     */
    @PreDestroy
    public void shutdown() {
        readExecutor.shutdownNow();
    }

    /**
     * 单文件读取结果。文本时 {@code bytes} 是逐字节原始内容；二进制时 {@code bytes} 为
     * {@code null}（不返回任何字节，由前端引导走下载端点）。
     */
    public record StagedFilePayload(StagedFileEntry entry, byte[] bytes, boolean binary,
                                    String detectedType) {
    }

    public ReviewPluginDetailResponse getReviewPluginDetail(Long reviewId, String userId,
                                                            Map<Long, NamespaceRole> roles) {
        ReviewTask task = reviewTaskRepository.findById(reviewId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewId));
        if (!canViewReview(task, userId, roles == null ? Map.of() : roles)) {
            throw new DomainForbiddenException("review.no_permission");
        }
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainNotFoundException("review_task.not_found", reviewId);
        }

        PluginVersion version = version(task);
        Plugin plugin = plugin(task);
        PluginMetadata metadata = metadata(version);
        Map<String, Object> build = com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload
                .build(version.getSourcePayload());
        String readme = metadata == null ? null : stringOrNull(metadata.body());
        // 与技能侧逐段对位：身份 → 版本 → 状态 → 展示三段 → 说明文档 → 下载 → 可见性扫描 → 构建证据 → 变更对照。
        return new ReviewPluginDetailResponse(
                new ReviewPluginDetailResponse.PluginProfile(plugin.getId(), namespaceOf(task), plugin.getSlug(),
                        plugin.getPackageName(),
                        metadata != null ? metadata.displayName()
                                : stringOrNull(plugin.getDisplayName()) != null ? plugin.getDisplayName() : plugin.getPackageName(),
                        metadata != null ? metadata.shortDescription() : plugin.getSummary(),
                        plugin.getVisibility() == null ? null : plugin.getVisibility().name(),
                        avatarUrl(plugin, version)),
                version.getVersion(), version.getId(),
                version.getStatus() == null ? null : version.getStatus().name(),
                presentation(metadata, plugin),
                readme == null ? null : README_PATH, readme,
                "/api/v1/reviews/" + reviewId + "/download",
                visibilityChange(task, version),
                new ReviewPluginDetailResponse.Build(stringOrNull(build.get("sourceFingerprint")),
                        stringOrNull(build.get("builderImageDigest")),
                        stringOrNull(build.get("packageManager"))),
                comparison(plugin, version, metadata));
    }

    /** 空间 slug：插件行只存 {@code namespace_id}，与审核可见性判定走同一个仓储。 */
    private String namespaceOf(ReviewTask task) {
        return namespaceRepository.findById(task.getNamespaceId())
                .map(namespace -> namespace.getSlug())
                .orElse(null);
    }

    /**
     * 展示三段与概述来源，口径与 {@code PluginMetadata} 一致：
     * 门户覆盖（{@code WEB}）→ 包内 {@code dsh.overview}（{@code PACKAGE}）→ README 快照（{@code README}）→ {@code NONE}。
     *
     * <p>与技能侧 {@code ReviewSkillDetailResponse.Presentation} 是同一个记录：审核员在两种主体上
     * 看到的是同一组字段，前端也据此复用同一段「概述来源」判断。
     */
    private static ReviewSkillDetailResponse.Presentation presentation(PluginMetadata metadata, Plugin plugin) {
        if (metadata == null) {
            String displayName = stringOrNull(plugin.getDisplayName()) != null
                    ? plugin.getDisplayName() : plugin.getPackageName();
            return new ReviewSkillDetailResponse.Presentation(displayName, plugin.getSummary(), null, "NONE");
        }
        if (metadata.overviewOverride() != null) {
            return new ReviewSkillDetailResponse.Presentation(metadata.displayName(), metadata.shortDescription(),
                    metadata.overviewOverride(), "WEB");
        }
        if (metadata.packageOverview() != null) {
            return new ReviewSkillDetailResponse.Presentation(metadata.displayName(), metadata.shortDescription(),
                    metadata.packageOverview(), "PACKAGE");
        }
        if (stringOrNull(metadata.body()) != null) {
            return new ReviewSkillDetailResponse.Presentation(metadata.displayName(), metadata.shortDescription(),
                    metadata.body(), "README");
        }
        return new ReviewSkillDetailResponse.Presentation(metadata.displayName(), metadata.shortDescription(),
                null, "NONE");
    }

    /**
     * 跨版本对照：上一已上架版本 → 本次受理版本。
     *
     * <p>与技能侧的 {@code Comparison} 同一个记录，同样只对照「展示三段 + 成员文件」——
     * 插件版本的成员文件有逐行 {@code plugin_file}（含 {@code sha256}），因此文件级增删改可以
     * 直接从行上算，不必读两个 tar 包。没有已上架版本时返回 {@code null}，前端据此不显示「变更」页签。
     */
    private ReviewSkillDetailResponse.Comparison comparison(Plugin plugin, PluginVersion version,
                                                            PluginMetadata metadata) {
        Long baselineId = plugin.getLatestVersionId();
        if (baselineId == null || baselineId.equals(version.getId())) {
            return null;
        }
        Optional<PluginVersion> baseline = pluginVersionRepository.findById(baselineId);
        if (baseline.isEmpty()) {
            return null;
        }
        PluginMetadata baselineMetadata = metadata(baseline.get());
        return new ReviewSkillDetailResponse.Comparison(baseline.get().getVersion(),
                presentation(baselineMetadata, plugin), presentation(metadata, plugin),
                fileChanges(baselineId, version.getId()),
                versionStats(baseline.get()), versionStats(version));
    }

    /**
     * 对照两侧的版本事实。
     *
     * <p>{@code file_count} / {@code total_size} 是提交时随包写入的行上事实，不需要再读 tar；
     * {@code changelog} 是提交者填的变更说明，与技能侧同一列同名，插件因此也第一次能在「变更」
     * 页签里说清「这一版改了什么」。
     */
    private static ReviewSkillDetailResponse.VersionStats versionStats(PluginVersion version) {
        if (version == null) return null;
        return new ReviewSkillDetailResponse.VersionStats(version.getFileCount(),
                version.getTotalSize(), version.getChangelog());
    }

    /** 文件级增删改：按路径对齐，内容用 {@code sha256} 判定；历史行没有 sha256 时退化为大小比较。 */
    private List<ReviewSkillDetailResponse.FileChange> fileChanges(Long baselineId, Long currentId) {
        Map<String, String> before = fileFingerprints(baselineId);
        Map<String, String> after = fileFingerprints(currentId);
        List<ReviewSkillDetailResponse.FileChange> changes = new ArrayList<>();
        for (Map.Entry<String, String> entry : before.entrySet()) {
            String now = after.get(entry.getKey());
            if (now == null) {
                changes.add(new ReviewSkillDetailResponse.FileChange(entry.getKey(), "REMOVED"));
            } else if (!now.equals(entry.getValue())) {
                changes.add(new ReviewSkillDetailResponse.FileChange(entry.getKey(), "MODIFIED"));
            }
        }
        for (String path : after.keySet()) {
            if (!before.containsKey(path)) {
                changes.add(new ReviewSkillDetailResponse.FileChange(path, "ADDED"));
            }
        }
        changes.sort(java.util.Comparator.comparing(ReviewSkillDetailResponse.FileChange::path));
        return changes;
    }

    private Map<String, String> fileFingerprints(Long versionId) {
        Map<String, String> fingerprints = new LinkedHashMap<>();
        for (PluginFile file : pluginFileRepository.findByVersionId(versionId)) {
            String sha = stringOrNull(file.getSha256());
            fingerprints.put(file.getFilePath(),
                    sha != null ? sha : "#" + (file.getFileSize() == null ? 0L : file.getFileSize()));
        }
        return fingerprints;
    }

    /**
     * 该审核任务是否插件版本审核。
     *
     * <p>整包下载挂在 {@code /reviews/{id}/download} 这个共用出口上，控制器需要先知道该走
     * 技能还是插件。这里只回答「是哪种主体」，不做权限判定——权限判定在两支各自的下载方法里。
     */
    public boolean isPluginVersionReview(Long reviewId) {
        return reviewTaskRepository.findById(reviewId)
                .map(task -> task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION)
                .orElse(false);
    }

    /**
     * 审核版本的整包下载。
     *
     * <p>与技能侧 {@code GET /reviews/{id}/download} 同一个出口：审核员下载的就是本次
     * 受理的暂存包，不是已上架产物。授权沿用审核可见性判定，字节仍在对象存储里，
     * 这里只做存在性检查与审计——包被保留策略清理时给 410，而不是空文件。
     */
    public com.scb.dshhub.domain.skill.service.SkillDownloadService.DownloadResult downloadReviewPackage(
            Long reviewId, String userId, Map<Long, NamespaceRole> roles) {
        ReviewTask task = reviewTaskRepository.findById(reviewId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewId));
        if (!canViewReview(task, userId, roles == null ? Map.of() : roles)) {
            throw new DomainForbiddenException("review.no_permission");
        }
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainNotFoundException("review_task.not_found", reviewId);
        }
        PluginVersion version = version(task);
        Plugin plugin = plugin(task);
        String key = version.getTarballKey();
        if (key == null || key.isBlank() || !objectStorageService.exists(key)) {
            throw new DomainGoneException("plugin.error.stagedPackagePurged", "PLUGIN_FILE_PACKAGE_PURGED", Map.of());
        }
        auditVersionQuietly(Operation.PACKAGE, userId, null, version.getId(),
                versionDetail(version.getId(), clock.millis()).putAll(Map.of("result", "ok")));
        String filename = plugin.getPackageName().replace('/', '-') + "-" + version.getVersion() + ".tgz";
        long size = version.getTarballSizeBytes() == null ? -1L : version.getTarballSizeBytes();
        return new com.scb.dshhub.domain.skill.service.SkillDownloadService.DownloadResult(
                () -> objectStorageService.getObject(key), filename, size, "application/gzip", null, false);
    }

    /** 说明文档在包根的名字；快照里不留路径，审核页按约定名定位。 */
    private static final String README_PATH = "README.md";

    /** 版本元数据快照；历史行没有快照或快照损坏时按「没有展示信息」处理，不让审核页 500。 */
    private static PluginMetadata metadata(PluginVersion version) {
        try {
            return PluginMetadataJson.fromJson(version.getParsedMetadataJson());
        } catch (IllegalStateException corrupted) {
            log.warn("Unreadable plugin metadata snapshot [versionId={}]", version.getId());
            return null;
        }
    }

    /** 版本自带图标优先，其次插件当前图标；与插件详情页 {@code avatarUrl} 同一条解析路径。 */
    private String avatarUrl(Plugin plugin, PluginVersion version) {
        for (String candidate : new String[]{version.getAvatarUploadId(), plugin.getActiveAvatarId()}) {
            if (candidate != null && !candidate.isBlank() && pluginIconStorePort.find(candidate).isPresent()) {
                return pluginPublicUrlBuilder.resolve(candidate);
            }
        }
        return null;
    }

    /** 构建记录里的可选文本；空串与缺键一律当「没有取证」，不让界面显示一个空占位。 */
    private static String stringOrNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private PluginVersion version(ReviewTask task) {
        return pluginVersionRepository.findById(task.getSubjectVersionId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    private Plugin plugin(ReviewTask task) {
        return pluginRepository.findById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    /** 与技能侧 {@code ReviewSkillDetailAppService#visibilityChange} 同一条推导，连记录类型都共用。 */
    private ReviewSkillDetailResponse.VisibilityChange visibilityChange(ReviewTask task, PluginVersion version) {
        if (task.getPluginRequestedVisibility() == null) {
            return null;
        }
        var scan = audits.findLatestActiveByVersionIdAndSubjectTypeAndScannerType(version.getId(),
                com.scb.dshhub.domain.security.SecuritySubjectType.PLUGIN_VERSION,
                com.scb.dshhub.domain.security.ScannerType.PLUGIN_SCANNER)
                .filter(audit -> java.util.Objects.equals(task.getVisibilityScanTaskId(), audit.getTaskId()));
        String status = scan.isEmpty() ? "FAILED"
                : scan.get().getScannedAt() == null ? "PENDING"
                : scan.get().getFailureReason() == null
                        && Boolean.TRUE.equals(scan.get().getIsSafe()) ? "PASSED" : "FAILED";
        return new ReviewSkillDetailResponse.VisibilityChange(
                task.getPluginPreviousVisibility() == null ? null : task.getPluginPreviousVisibility().name(),
                task.getPluginRequestedVisibility().name(), status, "PASSED".equals(status));
    }

    private List<String> summary(String json) {
        List<String> values = new ArrayList<>();
        try {
            for (var item : objectMapper.readTree(json)) {
                if (item.isTextual()) {
                    values.add(item.asText());
                } else if (item.path("code").isTextual()) {
                    values.add(item.path("code").asText());
                } else if (item.path("name").isTextual()) {
                    values.add(item.path("name").asText());
                }
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Invalid stored scan summary", exception);
        }
        return values;
    }

    private enum Operation {
        LIST("PLUGIN_VERSION_FILES_VIEWED"),
        TEXT("PLUGIN_VERSION_FILE_VIEWED"),
        DOWNLOAD("PLUGIN_VERSION_FILE_DOWNLOADED"),
        /** 整包下载：审核员离线核对整个暂存包，与逐文件下载同为可追溯动作。 */
        PACKAGE("PLUGIN_VERSION_PACKAGE_DOWNLOADED");

        private final String versionAction;

        Operation(String versionAction) {
            this.versionAction = versionAction;
        }
    }

    /**
     * Version-owned staged file browsing; no submission lookup is needed.
     *
     * @param userId      登录用户 id（{@code String} 全链路身份），由调用方保证已登录
     * @param userNsRoles 该用户在各命名空间的 {@link NamespaceRole}，可为 {@code null}
     * @param transport   传输层审计字段（clientIp / userAgent），可为 {@code null}
     */
    public StagedFileListing listVersion(Long versionId, String userId,
                                         Map<Long, NamespaceRole> userNsRoles,
                                         AuditRequestContext transport) {
        long startedAt = clock.millis();
        requireEnabled();
        PluginVersion version = resolveReadableVersion(versionId, userId, userNsRoles, transport, Operation.LIST);
        return listAuthorizedVersion(version, userId, transport);
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public StagedFileListing listAuthorizedVersion(PluginVersion version, String userId,
                                                   AuditRequestContext transport) {
        long startedAt = clock.millis();
        requireEnabled();
        Long versionId = version.getId();
        try (VersionContentSource source = openSource(version, Operation.LIST)) {
            StagedFileListing listing = source.listing();
            meter("ok");
            auditVersion(Operation.LIST, userId, transport, versionId, versionDetail(versionId, startedAt)
                    .putAll(Map.of("result", "ok", "entryCount", listing.entryCount(),
                            "sha512", shaPrefix(source.sha512()))));
            return listing;
        }
    }

    public StagedFilePayload readVersionText(Long versionId, String path, String userId,
                                             Map<Long, NamespaceRole> userNsRoles,
                                             AuditRequestContext transport) {
        long startedAt = clock.millis();
        requireEnabled();
        PluginVersion version = resolveReadableVersion(versionId, userId, userNsRoles, transport, Operation.TEXT);
        return readAuthorizedVersionText(version, path, userId, transport);
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public StagedFilePayload readAuthorizedVersionText(PluginVersion version, String path,
                                                       String userId, AuditRequestContext transport) {
        long startedAt = clock.millis();
        requireEnabled();
        Long versionId = version.getId();
        requireValidPath(path);
        try (VersionContentSource source = openSource(version, Operation.TEXT)) {
            StagedFileEntry entry = findEntry(source.listing(), path);
            if (entry.binary()) {
                meter("binary");
                auditVersion(Operation.TEXT, userId, transport, versionId, versionFileDetail(versionId, startedAt, entry)
                        .putAll(Map.of("result", "binary")));
                return new StagedFilePayload(entry, null, true, "application/octet-stream");
            }
            if (entry.size() > archiveLimits.maxTextBytes()) {
                meter("limit");
                auditVersion(Operation.TEXT, userId, transport, versionId, versionFileDetail(versionId, startedAt, entry)
                        .putAll(Map.of("result", "limit")));
                throw new DomainPayloadTooLargeException("plugin.error.stagedFileTooLarge", "PLUGIN_FILE_TOO_LARGE", Map.of("path", path, "actualBytes", entry.size(), "limitBytes", archiveLimits.maxTextBytes()));
            }
            StagedEntryBytes content = readEntry(source, entry, version, userId, transport,
                    Operation.TEXT, startedAt);
            // 行内清单按路径判定，读取时再按内容复核：内容其实是二进制的，不按文本返回。
            if ("application/octet-stream".equals(content.contentType())) {
                meter("binary");
                auditVersion(Operation.TEXT, userId, transport, versionId, versionFileDetail(versionId, startedAt, entry)
                        .putAll(Map.of("result", "binary")));
                return new StagedFilePayload(entry, null, true, "application/octet-stream");
            }
            meter("text");
            auditVersion(Operation.TEXT, userId, transport, versionId, versionFileDetail(versionId, startedAt, entry)
                    .putAll(Map.of("result", "text")));
            return new StagedFilePayload(entry, content.bytes(), false, content.contentType());
        }
    }

    public StagedFilePayload openVersionDownload(Long versionId, String path, String userId,
                                                 Map<Long, NamespaceRole> userNsRoles,
                                                 AuditRequestContext transport) {
        long startedAt = clock.millis();
        requireEnabled();
        PluginVersion version = resolveReadableVersion(versionId, userId, userNsRoles, transport, Operation.DOWNLOAD);
        return downloadAuthorizedVersionFile(version, path, userId, transport);
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public StagedFilePayload downloadAuthorizedVersionFile(PluginVersion version, String path,
                                                           String userId, AuditRequestContext transport) {
        long startedAt = clock.millis();
        requireEnabled();
        Long versionId = version.getId();
        requireValidPath(path);
        try (VersionContentSource source = openSource(version, Operation.DOWNLOAD)) {
            StagedFileEntry entry = findEntry(source.listing(), path);
            if (entry.size() > archiveLimits.maxEntryBytes()) {
                meter("limit");
                auditVersion(Operation.DOWNLOAD, userId, transport, versionId, versionFileDetail(versionId, startedAt, entry)
                        .putAll(Map.of("result", "limit")));
                throw new DomainPayloadTooLargeException("plugin.error.stagedFileTooLarge", "PLUGIN_FILE_TOO_LARGE", Map.of("path", path, "actualBytes", entry.size(), "limitBytes", archiveLimits.maxEntryBytes()));
            }
            StagedEntryBytes content = readEntry(source, entry, version, userId, transport,
                    Operation.DOWNLOAD, startedAt);
            meter("ok");
            auditVersion(Operation.DOWNLOAD, userId, transport, versionId, versionFileDetail(versionId, startedAt, entry)
                    .putAll(Map.of("result", "ok")));
            return new StagedFilePayload(entry, content.bytes(), true, "application/octet-stream");
        }
    }

    // ------------------------------------------------------------------
    // 访问控制与可用性（§7.6.6 + §7.6.4），全部在读归档之前完成
    // ------------------------------------------------------------------

    private void requireEnabled() {
        if (!pluginStagedFileProperties.browseEnabled()) {
            throw new DomainUnavailableException("plugin.error.fileBrowseDisabled", "PLUGIN_FILE_BROWSE_DISABLED", Map.of());
        }
    }

    private PluginVersion resolveReadableVersion(Long versionId, String userId,
                                                 Map<Long, NamespaceRole> userNsRoles,
                                                 AuditRequestContext transport,
                                                 Operation operation) {
        Map<Long, NamespaceRole> roles = userNsRoles == null ? Map.of() : userNsRoles;
        boolean authenticated = userId != null && !userId.isBlank();
        PluginVersion version = pluginVersionRepository.findById(versionId).orElseThrow(() -> {
            auditVersionQuietly(operation, userId, transport, versionId,
                    versionDetail(versionId, clock.millis()).putAll(Map.of("result", "notfound")));
            meter("notfound");
            // 错误码是冻结对外的机器契约（design §7.4.1），运行目标改成版本后仍沿用此码。
            return new DomainNotFoundException("plugin.error.stagedSubmissionNotFound", "PLUGIN_FILE_SUBMISSION_NOT_FOUND", Map.of());
        });
        Plugin plugin = pluginRepository.findById(version.getPluginId())
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", versionId));
        NamespaceRole role = roles.get(plugin.getNamespaceId());
        boolean authorized = authenticated
                && (userId.equals(version.getCreatedBy())
                || role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN
                || reviewTaskRepository.findBySubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
                        ReviewSubjectType.PLUGIN_VERSION, plugin.getId(), version.getVersion()).stream()
                .filter(task -> versionId.equals(task.getSubjectVersionId()))
                .anyMatch(task -> canViewReview(task, userId, roles)));
        if (!authorized) {
            auditVersionQuietly(operation, userId, transport, versionId,
                    versionDetail(versionId, clock.millis()).putAll(Map.of("result", "denied")));
            meter("denied");
            throw !authenticated
                    ? new DomainUnauthenticatedException("plugin.error.unauthenticated", "PLUGIN_AUTH_UNAUTHENTICATED", Map.of())
                    : new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        String key = version.getTarballKey();
        if (key == null || key.isBlank() || !objectStorageService.exists(key)) {
            auditVersionQuietly(operation, userId, transport, versionId,
                    versionDetail(versionId, clock.millis()).putAll(Map.of("result", "purged")));
            meter("purged");
            throw new DomainGoneException("plugin.error.stagedPackagePurged", "PLUGIN_FILE_PACKAGE_PURGED", Map.of());
        }
        return version;
    }

    private boolean canViewReview(ReviewTask task, String userId, Map<Long, NamespaceRole> userNsRoles) {
        var namespace = namespaceRepository.findById(task.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", task.getNamespaceId()));
        return reviewPermissionChecker.canViewReview(task, userId, namespace.getType(), userNsRoles, rbacService.getUserRoleCodes(userId));
    }

    /**
     * 三层路径防护的第二层：请求语法校验（400）。白名单逐字节命中在 {@link #findEntry}。
     */
    private static void requireValidPath(String path) {
        if (path == null || path.isBlank() || path.length() > MAX_PATH_LENGTH) {
            throw pathInvalid();
        }
        // 解码后仍含 % 的值直接 400——"再解一次看看"是绕过者的入口（§7.6.1）。
        if (path.indexOf('%') >= 0
                || path.indexOf('\\') >= 0
                || path.indexOf('\0') >= 0
                || path.indexOf(':') >= 0
                || path.startsWith("/")) {
            throw pathInvalid();
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw pathInvalid();
            }
        }
    }

    private static LocalizedDomainException pathInvalid() {
        return new DomainBadRequestException("plugin.error.stagedFilePathInvalid", "PLUGIN_FILE_PATH_INVALID", Map.of());
    }

    // ------------------------------------------------------------------
    // 一致性校验与暂存包物化（§7.6.4）
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 内容源：优先读 plugin_file 行，历史版本回退整包
    // ------------------------------------------------------------------

    /**
     * 选一条读路径。
     *
     * <p>行内读取只在版本有 {@code plugin_file} 行时可用（新受理的版本都有）。
     * 历史版本（V10013 之前受理）只有整包，继续走 tarball，行为与升级前一致。
     */
    private VersionContentSource openSource(PluginVersion version, Operation operation) {
        Optional<StagedFileListing> stored = storedFileReader.listing(version, limitsFor(version));
        if (stored.isPresent()) {
            return new StoredContentSource(version, stored.get());
        }
        return new TarballContentSource(version, materializeVersion(version, operation));
    }

    /**
     * 这个版本该按哪套上限读。
     *
     * <p>构建过的版本，{@code plugin_file} 里是作者的<b>源码</b>：{@code test/} 与 fixture 都在，
     * 条目数天然超过发布包上限。按产物上限读会让审核员看不到自己正要审的那棵树。
     * 判定只看 {@code source_payload.build} 有没有写过——那是「本次受理判定了要构建」的唯一痕迹。
     */
    private ArchiveLimits limitsFor(PluginVersion version) {
        boolean sourceRows = !com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload
                .build(version.getSourcePayload()).isEmpty();
        return sourceRows ? buildProperties.sourceLimits(archiveLimits) : archiveLimits;
    }

    /**
     * 读单个文件；指纹不符时补一条审计再抛出 409（与整包路径同口径）。
     */
    private StagedEntryBytes readEntry(VersionContentSource source, StagedFileEntry entry,
                                       PluginVersion version, String userId,
                                       AuditRequestContext transport, Operation operation,
                                       long startedAt) {
        try {
            return withTimeout(pluginStagedFileProperties.readTimeout(),
                    () -> source.read(entry), "readTimeout");
        } catch (DomainConflictException mismatch) {
            if (!"PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH".equals(mismatch.errorCode())) {
                throw mismatch;
            }
            meter("mismatch");
            log.warn("Stored plugin file mismatch [versionId={}, path={}]", version.getId(),
                    entry.path());
            auditVersionQuietly(operation, userId, transport, version.getId(),
                    versionFileDetail(version.getId(), startedAt, entry)
                            .putAll(Map.of("result", "mismatch")));
            throw mismatch;
        }
    }

    /** 一次浏览请求的内容源；{@code close} 只对整包路径有实际动作（删临时目录）。 */
    private interface VersionContentSource extends AutoCloseable {

        StagedFileListing listing();

        String sha512();

        StagedEntryBytes read(StagedFileEntry entry);

        @Override
        void close();
    }

    private final class StoredContentSource implements VersionContentSource {

        private final PluginVersion version;
        private final StagedFileListing listing;

        private StoredContentSource(PluginVersion version, StagedFileListing listing) {
            this.version = version;
            this.listing = listing;
        }

        @Override
        public StagedFileListing listing() {
            return listing;
        }

        @Override
        public String sha512() {
            return version.getSha512();
        }

        @Override
        public StagedEntryBytes read(StagedFileEntry entry) {
            return storedFileReader.read(version, entry, archiveLimits);
        }

        @Override
        public void close() {
            // 行内读取不产生临时文件。
        }
    }

    private final class TarballContentSource implements VersionContentSource {

        private final PluginVersion version;
        private final VerifiedTarball tarball;
        private StagedFileListing listing;

        private TarballContentSource(PluginVersion version, VerifiedTarball tarball) {
            this.version = version;
            this.tarball = tarball;
        }

        @Override
        public StagedFileListing listing() {
            if (listing == null) {
                listing = loadVersionListing(version, tarball.sha512(), tarball.path());
            }
            return listing;
        }

        @Override
        public String sha512() {
            return tarball.sha512();
        }

        @Override
        public StagedEntryBytes read(StagedFileEntry entry) {
            return pluginArchiveReaderPort.readEntry(tarball.path(), entry, archiveLimits);
        }

        @Override
        public void close() {
            tarball.close();
        }
    }

    private StagedFileListing loadVersionListing(PluginVersion version, String sha512,
                                                 Path tarball) {
        StagedFileListing cached = pluginStagedFileIndexCache.get(version.getId(), sha512,
                () -> withTimeout(pluginStagedFileProperties.indexTimeout(),
                        () -> pluginArchiveReaderPort.readIndex(tarball, archiveLimits), "indexTimeout"));
        return new StagedFileListing(version.getId(), sha512, cached.indexedAt(),
                cached.entryCount(), cached.totalBytes(),
                cached.limits() == null ? archiveLimits : cached.limits(), cached.entries());
    }

    private StagedFileEntry findEntry(StagedFileListing listing, String path) {
        return listing.entries().stream()
                .filter(entry -> entry.path().equals(path))
                .findFirst()
                .orElseThrow(() -> new DomainNotFoundException("plugin.error.stagedFileNotFound", "PLUGIN_FILE_NOT_FOUND", Map.of()));
    }

    /**
     * 从对象存储整包取回暂存 tarball，落临时文件并流式重算 sha512。
     * 与记录值不一致 → 409、不返回任何字节、P1 告警（S9）。
     */
    private VerifiedTarball materializeVersion(PluginVersion version, Operation operation) {
        Path workDir;
        Path target;
        try {
            workDir = Files.createTempDirectory("dshhub-plugin-browse-");
            target = workDir.resolve("package.tgz");
        } catch (IOException failure) {
            throw new IllegalStateException("failed to prepare the staged file browsing workspace", failure);
        }
        String actualSha;
        try (InputStream stream = objectStorageService.getObject(version.getTarballKey());
             DigestInputStream digesting = new DigestInputStream(stream, sha512Digest())) {
            Files.copy(digesting, target, StandardCopyOption.REPLACE_EXISTING);
            actualSha = HexFormat.of().formatHex(digesting.getMessageDigest().digest());
        } catch (IOException failure) {
            deleteQuietly(workDir);
            throw new IllegalStateException("failed to fetch the staged package", failure);
        }
        String expectedSha = version.getSha512();
        if (expectedSha == null || expectedSha.isBlank() || !expectedSha.equalsIgnoreCase(actualSha)) {
            deleteQuietly(workDir);
            meter("mismatch");
            log.warn("Staged package tampering detected [versionId={}, expectedSha512Prefix={}, "
                            + "actualSha512Prefix={}, result=mismatch]",
                    version.getId(), shaPrefix(expectedSha), shaPrefix(actualSha));
            // 字节与登记 sha512 不符是系统级异常：此处没有请求者上下文，审计按 anonymous 记录。
            auditVersionQuietly(operation, null, null, version.getId(),
                    versionDetail(version.getId(), clock.millis()).putAll(Map.of("result", "mismatch")));
            throw new DomainConflictException("plugin.error.stagedPackageMismatch", "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of("versionId", version.getId(), "expectedSha512Prefix", shaPrefix(expectedSha),
                    "actualSha512Prefix", shaPrefix(actualSha)));
        }
        return new VerifiedTarball(workDir, target, actualSha);
    }

    /**
     * AutoCloseable 的已验证暂存包：关闭即删除临时目录，无论成功失败。
     */
    private static final class VerifiedTarball implements AutoCloseable {

        private final Path workDir;
        private final Path tarball;
        private final String sha512;

        private VerifiedTarball(Path workDir, Path tarball, String sha512) {
            this.workDir = workDir;
            this.tarball = tarball;
            this.sha512 = sha512;
        }

        private String sha512() {
            return sha512;
        }

        private Path path() {
            return tarball;
        }

        @Override
        public void close() {
            deleteQuietly(workDir);
        }
    }

    // ------------------------------------------------------------------
    // 预算控制（§7.6.2：清单 5s / 单文件 10s）
    // ------------------------------------------------------------------

    private <T> T withTimeout(Duration budget, Supplier<T> task, String limitName) {
        CompletableFuture<T> future = CompletableFuture.supplyAsync(task::get, readExecutor);
        try {
            return future.get(budget.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException failure) {
            future.cancel(true);
            meter("limit");
            throw new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded", "PLUGIN_ARCHIVE_LIMIT_EXCEEDED", Map.of("limit", limitName, "limitValue", budget.toMillis()));
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof LocalizedDomainException pluginFailure) {
                throw pluginFailure;
            }
            if (cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw new IllegalStateException("staged file reading failed", cause);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("staged file reading interrupted", failure);
        }
    }

    // ------------------------------------------------------------------
    // 审计（§7.6.5：fail-closed，不记录内容）与度量
    // ------------------------------------------------------------------

    private DetailBuilder versionDetail(Long versionId, long startedAt) {
        return new DetailBuilder("versionId", versionId, startedAt);
    }

    private DetailBuilder versionFileDetail(Long versionId, long startedAt, StagedFileEntry entry) {
        DetailBuilder builder = versionDetail(versionId, startedAt);
        builder.fields.put("path", entry.path());
        builder.fields.put("size", entry.size());
        builder.fields.put("binary", entry.binary());
        return builder;
    }

    private final class DetailBuilder {
        private final Map<String, Object> fields = new LinkedHashMap<>();

        private DetailBuilder(String key, Long id, long startedAt) {
            fields.put(key, id);
            fields.put("durationMs", clock.millis() - startedAt);
        }

        private DetailBuilder putAll(Map<String, Object> extra) {
            fields.putAll(extra);
            return this;
        }
    }

    private void auditVersion(Operation operation, String userId, AuditRequestContext transport,
                              Long versionId, DetailBuilder detail) {
        try {
            auditLogService.record(userIdOf(userId), operation.versionAction, "PLUGIN_VERSION", versionId,
                    requestIdAccessor.current(), transportField(transport, AuditRequestContext::clientIp),
                    transportField(transport, AuditRequestContext::userAgent),
                    objectMapper.writeValueAsString(detail.fields));
        } catch (Exception failure) {
            log.warn("Staged file audit could not be written, failing closed [versionId={}, action={}]",
                    versionId, operation.versionAction, failure);
            throw new DomainUnavailableException("plugin.error.fileBrowseDisabled", "PLUGIN_FILE_BROWSE_DISABLED", Map.of());
        }
    }

    private void auditVersionQuietly(Operation operation, String userId,
                                     AuditRequestContext transport,
                                     Long versionId, DetailBuilder detail) {
        try {
            auditLogService.record(userIdOf(userId), operation.versionAction, "PLUGIN_VERSION", versionId,
                    requestIdAccessor.current(), transportField(transport, AuditRequestContext::clientIp),
                    transportField(transport, AuditRequestContext::userAgent),
                    objectMapper.writeValueAsString(detail.fields));
        } catch (Exception failure) {
            log.warn("Staged file denial audit could not be written [versionId={}, action={}]",
                    versionId, operation.versionAction, failure);
        }
    }

    private static String userIdOf(String userId) {
        return userId == null || userId.isBlank() ? "anonymous" : userId;
    }

    private static String transportField(AuditRequestContext transport,
                                         Function<AuditRequestContext, String> field) {
        return transport == null ? null : field.apply(transport);
    }

    private void meter(String result) {
        meterRegistry.counter(METRIC_NAME, "result", result).increment();
    }

    private static String shaPrefix(String sha512) {
        if (sha512 == null || sha512.isBlank()) {
            return "";
        }
        return sha512.substring(0, Math.min(sha512.length(), SHA512_PREFIX_LENGTH))
                .toLowerCase(Locale.ROOT);
    }

    private static MessageDigest sha512Digest() {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-512 is required for plugin artifacts", failure);
        }
    }

    private static void deleteQuietly(Path directory) {
        if (directory == null) {
            return;
        }
        try {
            if (Files.exists(directory)) {
                try (var paths = Files.walk(directory)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException failure) {
                            log.debug("Failed to delete {}: {}", path, failure.getMessage());
                        }
                    });
                }
            }
        } catch (IOException failure) {
            log.warn("Failed to clean the staged file browsing workspace: {}", failure.getMessage());
        }
    }
}
