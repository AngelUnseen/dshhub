package com.scb.dshhub.service;

import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.domain.shared.exception.DomainUnauthenticatedException;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.RbacService;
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
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.PluginFileResponse;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.dto.ReviewSkillDetailResponse;
import com.scb.dshhub.infra.plugin.archive.PluginFileClassification;
import com.scb.dshhub.storage.ObjectStorageService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 插件审核的版本详情、扫描证据与暂存包文件读取。
 */
@Service
public class ReviewPluginDetailAppService {

    private static final Logger log = LoggerFactory.getLogger(ReviewPluginDetailAppService.class);

    private final PluginVersionRepository pluginVersionRepository;
    private final PluginFileRepository pluginFileRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final PluginRepository pluginRepository;
    private final NamespaceRepository namespaceRepository;
    private final ReviewPermissionChecker reviewPermissionChecker;
    private final RbacService rbacService;
    private final ObjectStorageService objectStorageService;
    private final PluginQueryService pluginQueryService;
    private final ObjectMapper objectMapper;
    private final com.scb.dshhub.domain.security.SecurityAuditRepository audits;
    private final PluginIconStorePort pluginIconStorePort;
    private final PluginPublicUrlBuilder pluginPublicUrlBuilder;

    public ReviewPluginDetailAppService(PluginVersionRepository pluginVersionRepository,
                                        PluginFileRepository pluginFileRepository,
                                        ReviewTaskRepository reviewTaskRepository,
                                        PluginRepository pluginRepository,
                                        NamespaceRepository namespaceRepository,
                                        ReviewPermissionChecker reviewPermissionChecker,
                                        RbacService rbacService,
                                        ObjectStorageService objectStorageService,
                                        PluginQueryService pluginQueryService,
                                        ObjectMapper objectMapper,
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
        this.pluginQueryService = pluginQueryService;
        this.objectMapper = objectMapper;
        this.audits = audits;
        this.pluginIconStorePort = pluginIconStorePort;
        this.pluginPublicUrlBuilder = pluginPublicUrlBuilder;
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
        List<PluginFileResponse> files = pluginQueryService.listFiles(version).stream()
                .map(ReviewPluginDetailAppService::toFileResponse)
                .toList();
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
     * 审核页单文件读取：与技能侧 {@code ReviewSkillDetailAppService#getReviewFileContent} 同名同口径。
     *
     * <p>{@code preview=true} 读预览（256 KiB 上限），缺省读完整字节；
     * 授权沿用审核可见性判定。
     */
    public byte[] getReviewFileContent(Long reviewId, String path, String userId,
                                       Map<Long, NamespaceRole> roles, boolean preview) {
        return getReviewFileContent(loadAuthorizedContext(reviewId, userId, roles), path, preview);
    }

    public byte[] getReviewFileContent(ReviewTask task, String path, String userId,
                                       Map<Long, NamespaceRole> roles, boolean preview) {
        return getReviewFileContent(loadAuthorizedContext(task, userId, roles), path, preview);
    }

    private byte[] getReviewFileContent(ReviewAccessContext context, String path, boolean preview) {
        ReviewTask task = context.task();
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainBadRequestException("review.metadata.no_package");
        }
        PluginVersion version = version(task);
        return preview
                ? pluginQueryService.getFilePreviewContentByVersionId(version.getId(), path)
                : pluginQueryService.getFileContentByVersionId(version.getId(), path);
    }

    private static PluginFileResponse toFileResponse(PluginFile file) {
        BinaryVerdict verdict = PluginFileClassification.detect(null, file.getFilePath());
        String contentType = file.getContentType() == null || file.getContentType().isBlank()
                ? verdict.detectedType() : file.getContentType();
        long size = file.getFileSize() == null ? 0L : file.getFileSize();
        return new PluginFileResponse(file.getId(), file.getFilePath(), size, contentType,
                file.getSha256(), verdict.binary());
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

}
