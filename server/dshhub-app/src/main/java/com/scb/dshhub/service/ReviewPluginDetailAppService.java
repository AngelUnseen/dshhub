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
import com.scb.dshhub.config.PluginStagedFileProperties;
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
import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginFileResponse;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.dto.ReviewSkillDetailResponse;
import com.scb.dshhub.storage.ObjectStorageService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    private static final int MAX_PATH_LENGTH = 1024;
    /** 与技能侧审核预览同一口径：单文件超过 256 KiB 服务端直接拒绝预览。 */
    private static final int MAX_REVIEW_PREVIEW_BYTES = 256 * 1024;

    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final PluginRepository pluginRepository;
    private final NamespaceRepository namespaceRepository;
    private final ReviewPermissionChecker reviewPermissionChecker;
    private final RbacService rbacService;
    private final ObjectStorageService objectStorageService;
    private final PluginStoredFileReader storedFileReader;
    private final PluginStagedFileProperties pluginStagedFileProperties;
    private final PluginPublishProperties publishProperties;
    private final ObjectMapper objectMapper;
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
                                        PluginStoredFileReader storedFileReader,
                                        PluginStagedFileProperties pluginStagedFileProperties,
                                        PluginPublishProperties publishProperties,
                                        ObjectMapper objectMapper,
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
        this.storedFileReader = storedFileReader;
        this.pluginStagedFileProperties = pluginStagedFileProperties;
        this.publishProperties = publishProperties;
        this.objectMapper = objectMapper;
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
        ReviewAccessContext context = loadAuthorizedContext(reviewId, userId, roles);
        ReviewTask task = context.task();
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainBadRequestException("review.metadata.no_package");
        }

        PluginVersion version = version(task);
        Plugin plugin = plugin(task);
        PluginMetadata metadata = metadata(version);
        List<PluginFileResponse> files = listAuthorizedVersionFiles(version, userId);
        Map<String, Object> build = com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload
                .build(version.getSourcePayload());
        String readme = metadata == null ? null : stringOrNull(metadata.body());
        // 与技能侧逐段对位：身份 → 版本 → 状态 → 展示三段 → 包内文件清单 → 说明文档 → 下载 → 可见性扫描 → 构建证据 → 变更对照。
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
                files,
                readme == null ? null : README_PATH, readme,
                "/api/v1/reviews/" + reviewId + "/download",
                visibilityChange(task, version),
                new ReviewPluginDetailResponse.Build(stringOrNull(build.get("sourceFingerprint")),
                        stringOrNull(build.get("builderImageDigest")),
                        stringOrNull(build.get("packageManager"))),
                comparison(plugin, version, metadata));
    }

    /** 清单投影：与技能侧 {@code SkillFileResponse} 同形，只多一个二进制标记。 */
    private static List<PluginFileResponse> toFileResponses(StagedFileListing listing) {
        return listing.entries().stream()
                .map(entry -> new PluginFileResponse(
                        entry.id(), entry.path(), entry.size(),
                        entry.contentType() == null || entry.contentType().isBlank()
                                ? (entry.binary() ? "application/octet-stream" : "text/plain; charset=utf-8")
                                : entry.contentType(),
                        entry.sha256(), entry.binary()))
                .toList();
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
     * 审核版本的整包下载。
     *
     * <p>与技能侧 {@code GET /reviews/{id}/download} 同一个出口：审核员下载的就是本次
     * 受理的暂存包，不是已上架产物。授权沿用审核可见性判定，字节仍在对象存储里；
     * 缺失与状态错误沿用技能侧口径：未绑定包 → 400 {@code review.metadata.no_package}，
     * 包对象缺失 → 400 {@code error.skill.bundle.notFound}。
     */
    public com.scb.dshhub.domain.skill.service.SkillDownloadService.DownloadResult downloadReviewPackage(
            ReviewTask task, String userId, Map<Long, NamespaceRole> roles) {
        return downloadReviewPackage(loadAuthorizedContext(task, userId, roles));
    }

    public com.scb.dshhub.domain.skill.service.SkillDownloadService.DownloadResult downloadReviewPackage(
            Long reviewId, String userId, Map<Long, NamespaceRole> roles) {
        return downloadReviewPackage(loadAuthorizedContext(reviewId, userId, roles));
    }

    private com.scb.dshhub.domain.skill.service.SkillDownloadService.DownloadResult downloadReviewPackage(
            ReviewAccessContext context) {
        ReviewTask task = context.task();
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainBadRequestException("review.metadata.no_package");
        }
        PluginVersion version = version(task);
        Plugin plugin = plugin(task);
        String key = version.getTarballKey();
        if (key == null || key.isBlank()) {
            throw new DomainBadRequestException("review.metadata.no_package");
        }
        if (!objectStorageService.exists(key)) {
            throw new DomainBadRequestException("error.skill.bundle.notFound");
        }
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

    /**
     * Version-owned staged file browsing; no submission lookup is needed.
     *
     * @param userId      登录用户 id（{@code String} 全链路身份），由调用方保证已登录
     * @param userNsRoles 该用户在各命名空间的 {@link NamespaceRole}，可为 {@code null}
     */
    public StagedFileListing listVersion(Long versionId, String userId,
                                         Map<Long, NamespaceRole> userNsRoles) {
        requireEnabled();
        PluginVersion version = resolveReadableVersion(versionId, userId, userNsRoles);
        return listAuthorizedVersion(version, userId);
    }

    /** 版本 id 寻址的文件清单（待审文件浏览器）。 */
    public List<PluginFileResponse> listVersionFiles(Long versionId, String userId,
                                                     Map<Long, NamespaceRole> userNsRoles) {
        return toFileResponses(listVersion(versionId, userId, userNsRoles));
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public List<PluginFileResponse> listAuthorizedVersionFiles(PluginVersion version, String userId) {
        return toFileResponses(listAuthorizedVersion(version, userId));
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public StagedFileListing listAuthorizedVersion(PluginVersion version, String userId) {
        requireEnabled();
        StagedFileListing listing = listingOf(version);
        meter("ok");
        return listing;
    }

    public StagedFilePayload readVersionText(Long versionId, String path, String userId,
                                             Map<Long, NamespaceRole> userNsRoles) {
        requireEnabled();
        PluginVersion version = resolveReadableVersion(versionId, userId, userNsRoles);
        return readAuthorizedVersionText(version, path, userId);
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public StagedFilePayload readAuthorizedVersionText(PluginVersion version, String path,
                                                       String userId) {
        return readAuthorizedVersion(version, path, userId, null);
    }

    /**
     * 审核页预览读取：与技能侧 {@code getFilePreviewContentByVersionId} 同一口径，单文件超过
     * 256 KiB 时在读取对象前拒绝，不返回部分内容。
     */
    private StagedFilePayload readAuthorizedVersionPreview(PluginVersion version, String path,
                                                           String userId) {
        return readAuthorizedVersion(version, path, userId, MAX_REVIEW_PREVIEW_BYTES);
    }

    private StagedFilePayload readAuthorizedVersion(PluginVersion version, String path, String userId,
                                                    Integer previewLimitBytes) {
        requireEnabled();
        requireValidPath(path);
        StagedFileListing listing = listingOf(version);
        StagedFileEntry entry = findEntry(listing, path);
        if (previewLimitBytes != null && entry.size() > previewLimitBytes) {
            meter("limit");
            throw new DomainBadRequestException("error.plugin.file.previewTooLarge", path);
        }
        StagedEntryBytes content = readEntry(version, entry);
        // 行内清单按路径判定，读取时再按内容复核：二进制文件同样返回字节，
        // 由调用方决定是直接下发（详情 /file、审核下载）还是回二进制标记（审核预览）。
        boolean binary = entry.binary() || "application/octet-stream".equals(content.contentType());
        meter(binary ? "binary" : "text");
        return new StagedFilePayload(entry, content.bytes(), binary, content.contentType());
    }

    /**
     * 审核页单文件读取：与技能侧 {@code GET /reviews/{id}/file} 同一个出口。
     *
     * <p>{@code preview=true} 返回预览载荷（文本或二进制标记），缺省返回完整字节供下载；
     * 授权沿用审核可见性判定，与技能侧一致。
     */
    public StagedFilePayload readReviewFile(Long reviewId, String path, String userId,
                                            Map<Long, NamespaceRole> roles, boolean preview) {
        return readReviewFile(loadAuthorizedContext(reviewId, userId, roles), path, preview);
    }

    public StagedFilePayload readReviewFile(ReviewTask task, String path, String userId,
                                            Map<Long, NamespaceRole> roles, boolean preview) {
        return readReviewFile(loadAuthorizedContext(task, userId, roles), path, preview);
    }

    private StagedFilePayload readReviewFile(ReviewAccessContext context, String path, boolean preview) {
        requireEnabled();
        ReviewTask task = context.task();
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainBadRequestException("review.metadata.no_package");
        }
        PluginVersion version = version(task);
        return preview
                ? readAuthorizedVersionPreview(version, path, context.userId())
                : downloadAuthorizedVersionFile(version, path, context.userId());
    }

    public StagedFilePayload openVersionDownload(Long versionId, String path, String userId,
                                                 Map<Long, NamespaceRole> userNsRoles) {
        requireEnabled();
        PluginVersion version = resolveReadableVersion(versionId, userId, userNsRoles);
        return downloadAuthorizedVersionFile(version, path, userId);
    }

    /** Detail-page access is checked by PluginQueryService before calling this method. */
    public StagedFilePayload downloadAuthorizedVersionFile(PluginVersion version, String path,
                                                           String userId) {
        requireEnabled();
        requireValidPath(path);
        StagedFileEntry entry = findEntry(listingOf(version), path);
        if (entry.size() > publishProperties.getMaxSingleFileSize()) {
            meter("limit");
            throw new DomainPayloadTooLargeException("plugin.error.stagedFileTooLarge", "PLUGIN_FILE_TOO_LARGE", Map.of("path", path, "actualBytes", entry.size(), "limitBytes", publishProperties.getMaxSingleFileSize()));
        }
        StagedEntryBytes content = readEntry(version, entry);
        meter("ok");
        return new StagedFilePayload(entry, content.bytes(), true, "application/octet-stream");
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
                                                 Map<Long, NamespaceRole> userNsRoles) {
        Map<Long, NamespaceRole> roles = userNsRoles == null ? Map.of() : userNsRoles;
        boolean authenticated = userId != null && !userId.isBlank();
        PluginVersion version = pluginVersionRepository.findById(versionId).orElseThrow(() -> {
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
            meter("denied");
            throw !authenticated
                    ? new DomainUnauthenticatedException("plugin.error.unauthenticated", "PLUGIN_AUTH_UNAUTHENTICATED", Map.of())
                    : new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        String key = version.getTarballKey();
        if (key == null || key.isBlank() || !objectStorageService.exists(key)) {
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

    private ReviewAccessContext loadAuthorizedContext(Long reviewId, String userId,
                                                      Map<Long, NamespaceRole> roles) {
        return ReviewAccessContext.load(reviewId, userId, roles, reviewTaskRepository,
                namespaceRepository, rbacService,
                reviewPermissionChecker::canViewReview, pluginReviewChecker());
    }

    private ReviewAccessContext loadAuthorizedContext(ReviewTask task, String userId,
                                                      Map<Long, NamespaceRole> roles) {
        return ReviewAccessContext.load(task, userId, roles, namespaceRepository, rbacService,
                reviewPermissionChecker::canViewReview, pluginReviewChecker());
    }

    private ReviewAccessContext.Checker pluginReviewChecker() {
        return (task, userId, namespaceType, roles, platformRoles) ->
                reviewPermissionChecker.canReviewNamespace(task.getNamespaceId(), namespaceType, roles, platformRoles);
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
    // 内容源：与技能侧一致，只读 plugin_file 行 + storage_key 指向的对象
    // ------------------------------------------------------------------

    /**
     * 版本文件清单：直接从 {@code plugin_file} 行投影，不读对象、不解整包。
     *
     * <p>与技能侧 {@code SkillQueryService#availableFiles} 一样，行数为零时返回空清单；
     * 单文件读取找不到行时按「文件不存在」返回。受理时已经逐文件落对象并登记行，
     * 因此不再保留整包回退读路径。
     */
    private StagedFileListing listingOf(PluginVersion version) {
        return storedFileReader.listing(version, publishProperties)
                .orElseGet(() -> new StagedFileListing(version.getId(), version.getSha512(),
                        clock.instant(), 0, 0, publishProperties, List.of()));
    }

    /**
     * 读单个文件；指纹不符时记录指标与日志后再抛出 409。
     */
    private StagedEntryBytes readEntry(PluginVersion version, StagedFileEntry entry) {
        try {
            return withTimeout(pluginStagedFileProperties.readTimeout(),
                    () -> storedFileReader.read(version, entry, publishProperties), "readTimeout");
        } catch (DomainConflictException mismatch) {
            if (!"PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH".equals(mismatch.errorCode())) {
                throw mismatch;
            }
            meter("mismatch");
            log.warn("Stored plugin file mismatch [versionId={}, path={}]", version.getId(),
                    entry.path());
            throw mismatch;
        }
    }

    private StagedFileEntry findEntry(StagedFileListing listing, String path) {
        return listing.entries().stream()
                .filter(entry -> entry.path().equals(path))
                .findFirst()
                .orElseThrow(() -> new DomainNotFoundException("plugin.error.stagedFileNotFound", "PLUGIN_FILE_NOT_FOUND", Map.of()));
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
    // 度量
    // ------------------------------------------------------------------

    private void meter(String result) {
        meterRegistry.counter(METRIC_NAME, "result", result).increment();
    }

}
