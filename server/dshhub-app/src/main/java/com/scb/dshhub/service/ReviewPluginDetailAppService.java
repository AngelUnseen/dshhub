package com.scb.dshhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.cache.PluginStagedFileIndexCache;
import com.scb.dshhub.config.PluginStagedFileProperties;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginErrorGuidance;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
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
import com.scb.dshhub.dto.PluginVersionReview;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import io.micrometer.core.instrument.MeterRegistry;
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

/**
 * 插件审核的版本详情、扫描证据与暂存包文件读取。
 */
public class ReviewPluginDetailAppService {

    private static final Logger log = LoggerFactory.getLogger(ReviewPluginDetailAppService.class);

    private static final String METRIC_NAME = "dshhub.plugin.staged_file";
    private static final String TARGET_TYPE = "PLUGIN_SUBMISSION";
    private static final int SHA512_PREFIX_LENGTH = 16;
    private static final int MAX_PATH_LENGTH = 1024;

    private final PluginSubmitRepository submissions;
    private final PluginVersionRepository versions;
    private final ReviewTaskRepository reviewTasks;
    private final PluginRepository plugins;
    private final PluginScanReportRepository reports;
    private final NamespaceRepository namespaces;
    private final ReviewPermissionChecker reviewPermissions;
    private final RbacService rbac;
    private final ObjectStorageService storage;
    private final PluginArchiveReaderPort archive;
    private final PluginStagedFileIndexCache cache;
    private final PluginStagedFileProperties properties;
    private final ArchiveLimits limits;
    private final AuditLogService audit;
    private final ObjectMapper mapper;
    private final RequestIdAccessor requestIds;
    private final MeterRegistry meters;
    private final Clock clock;
    private final ExecutorService readExecutor;

    public ReviewPluginDetailAppService(PluginSubmitRepository submissions, PluginVersionRepository versions,
            ReviewTaskRepository reviewTasks, PluginRepository plugins, PluginScanReportRepository reports,
            NamespaceRepository namespaces, ReviewPermissionChecker reviewPermissions, RbacService rbac,
            ObjectStorageService storage, PluginArchiveReaderPort archive, PluginStagedFileIndexCache cache,
            PluginStagedFileProperties properties, ArchiveLimits limits, AuditLogService audit, ObjectMapper mapper,
            RequestIdAccessor requestIds, MeterRegistry meters, Clock clock) {
        this.submissions = submissions;
        this.versions = versions;
        this.reviewTasks = reviewTasks;
        this.plugins = plugins;
        this.reports = reports;
        this.namespaces = namespaces;
        this.reviewPermissions = reviewPermissions;
        this.rbac = rbac;
        this.storage = storage;
        this.archive = archive;
        this.cache = cache;
        this.properties = properties;
        this.limits = limits;
        this.audit = audit;
        this.mapper = mapper;
        this.requestIds = requestIds;
        this.meters = meters;
        this.clock = clock;
        this.readExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /** 释放读取执行器（应用关闭或测试结束时调用）。 */
    public void shutdown() {
        readExecutor.shutdownNow();
    }

    /**
     * 可信的操作者：用户 id、其命名空间角色表、以及传输层审计字段。
     *
     * @param userId         登录用户 id；未登录为 {@code null}（{@code String} 全链路身份）
     * @param namespaceRoles 该用户在各命名空间的 {@link NamespaceRole}
     * @param transport      HTTP 请求的 clientIp / userAgent（审计字段，可为 {@code null}）
     */
    public record Actor(String userId, Map<Long, NamespaceRole> namespaceRoles,
                        AuditRequestContext transport) {
        public Actor {
            namespaceRoles = namespaceRoles == null ? Map.of() : Map.copyOf(namespaceRoles);
        }
    }

    /**
     * 单文件读取结果。文本时 {@code bytes} 是逐字节原始内容；二进制时 {@code bytes} 为
     * {@code null}（不返回任何字节，由前端引导走下载端点）。
     */
    public record StagedFilePayload(StagedFileEntry entry, byte[] bytes, boolean binary,
                                    String detectedType) {
    }

    public PluginVersionReview getReviewPluginDetail(Long reviewId, String userId, Map<Long, NamespaceRole> roles) {
        ReviewTask task = reviewTasks.findById(reviewId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewId));
        if (!canViewReview(task, userId, roles == null ? Map.of() : roles)) {
            throw new DomainForbiddenException("review.no_permission");
        }
        if (task.getSubjectType() != ReviewSubjectType.PLUGIN_VERSION) {
            throw new DomainNotFoundException("review_task.not_found", reviewId);
        }

        PluginVersion version = version(task);
        PluginScanReport report = task.getPluginRequestedVisibility() == null ? report(version)
                : reports.findById(task.getPluginVisibilityScanReportId())
                    .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewId));
        return new PluginVersionReview(plugin(task).getPackageName(), version.getVersion(),
                version.getSha512(),
                report.getFingerprint(), report.getToolVersion(), report.getCreatedAt(),
                report.getVerdict().dbValue(), summary(report.getCapabilities()), summary(report.getRedLineCodes()),
                report.getPluginSubmissionId(), report.getReport(), report.isReportTruncated(),
                task.getPluginPreviousVisibility() == null ? null : task.getPluginPreviousVisibility().name(),
                task.getPluginRequestedVisibility() == null ? null : task.getPluginRequestedVisibility().name());
    }

    private PluginVersion version(ReviewTask task) {
        return versions.findById(task.getSubjectVersionId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    private Plugin plugin(ReviewTask task) {
        return plugins.findById(task.getSubjectId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", task.getId()));
    }

    private PluginScanReport report(PluginVersion version) {
        return reports.findById(version.getScanReportId())
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", version.getId()));
    }

    private List<String> summary(String json) {
        List<String> values = new ArrayList<>();
        try {
            for (var item : mapper.readTree(json)) {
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
        LIST("PLUGIN_SUBMISSION_FILES_VIEWED"),
        TEXT("PLUGIN_SUBMISSION_FILE_VIEWED"),
        DOWNLOAD("PLUGIN_SUBMISSION_FILE_DOWNLOADED");

        private final String action;

        Operation(String action) {
            this.action = action;
        }
    }

    /**
     * 一次返回完整扁平清单；不接受 {@code dir}/{@code path} 参数（design §7.2）。
     */
    public StagedFileListing list(Long submissionId, Actor actor) {
        long startedAt = clock.millis();
        requireEnabled();
        PluginSubmit submission = resolveReadableSubmission(submissionId, actor, Operation.LIST);
        try (VerifiedTarball tarball = materialize(submission, Operation.LIST)) {
            StagedFileListing listing = loadListing(submission, tarball.sha512(), tarball.path());
            meter("ok");
            audit(Operation.LIST, actor, submissionId, detail(submissionId, startedAt)
                    .putAll(Map.of("result", "ok", "entryCount", listing.entryCount(),
                            "sha512", shaPrefix(tarball.sha512()))));
            return listing;
        }
    }

    /**
     * 单文件文本内容；二进制条目返回元信息（不返回字节），文本超预览上限 413（不截断）。
     */
    public StagedFilePayload readText(Long submissionId, String path, Actor actor) {
        long startedAt = clock.millis();
        requireEnabled();
        PluginSubmit submission = resolveReadableSubmission(submissionId, actor, Operation.TEXT);
        requireValidPath(path);
        try (VerifiedTarball tarball = materialize(submission, Operation.TEXT)) {
            StagedFileListing listing = loadListing(submission, tarball.sha512(), tarball.path());
            StagedFileEntry entry = findEntry(listing, path);
            if (entry.binary()) {
                meter("binary");
                audit(Operation.TEXT, actor, submissionId, fileDetail(submissionId, startedAt, entry)
                        .putAll(Map.of("result", "binary")));
                return new StagedFilePayload(entry, null, true, "application/octet-stream");
            }
            if (entry.size() > limits.maxTextBytes()) {
                meter("limit");
                audit(Operation.TEXT, actor, submissionId, fileDetail(submissionId, startedAt, entry)
                        .putAll(Map.of("result", "limit")));
                // 文本内联预览超限 → 413 引导下载，绝不返回前 N 字节（§7.6.2：不截断）。
                throw new PluginApiException("PLUGIN_FILE_TOO_LARGE", "plugin.error.stagedFileTooLarge",
                        Map.of("path", path,
                                "actualBytes", entry.size(),
                                "limitBytes", limits.maxTextBytes(),
                                PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
            }
            StagedEntryBytes content = withTimeout(properties.readTimeout(),
                    () -> archive.readEntry(tarball.path(), entry, limits), "readTimeout");
            meter("text");
            audit(Operation.TEXT, actor, submissionId, fileDetail(submissionId, startedAt, entry)
                    .putAll(Map.of("result", "text")));
            return new StagedFilePayload(entry, content.bytes(), false, content.contentType());
        }
    }

    /**
     * 单文件字节下载；响应头三件套由控制器统一添加。
     */
    public StagedFilePayload openDownload(Long submissionId, String path, Actor actor) {
        long startedAt = clock.millis();
        requireEnabled();
        PluginSubmit submission = resolveReadableSubmission(submissionId, actor, Operation.DOWNLOAD);
        requireValidPath(path);
        try (VerifiedTarball tarball = materialize(submission, Operation.DOWNLOAD)) {
            StagedFileListing listing = loadListing(submission, tarball.sha512(), tarball.path());
            StagedFileEntry entry = findEntry(listing, path);
            if (entry.size() > limits.maxEntryBytes()) {
                meter("limit");
                audit(Operation.DOWNLOAD, actor, submissionId, fileDetail(submissionId, startedAt, entry)
                        .putAll(Map.of("result", "limit")));
                throw new PluginApiException("PLUGIN_FILE_TOO_LARGE", "plugin.error.stagedFileTooLarge",
                        Map.of("path", path,
                                "actualBytes", entry.size(),
                                "limitBytes", limits.maxEntryBytes(),
                                PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
            }
            StagedEntryBytes content = withTimeout(properties.readTimeout(),
                    () -> archive.readEntry(tarball.path(), entry, limits), "readTimeout");
            meter("ok");
            audit(Operation.DOWNLOAD, actor, submissionId, fileDetail(submissionId, startedAt, entry)
                    .putAll(Map.of("result", "ok")));
            return new StagedFilePayload(entry, content.bytes(), true, "application/octet-stream");
        }
    }

    // ------------------------------------------------------------------
    // 访问控制与可用性（§7.6.6 + §7.6.4），全部在读归档之前完成
    // ------------------------------------------------------------------

    private void requireEnabled() {
        if (!properties.browseEnabled()) {
            throw new PluginApiException("PLUGIN_FILE_BROWSE_DISABLED", "plugin.error.fileBrowseDisabled");
        }
    }

    private PluginSubmit resolveReadableSubmission(Long submissionId, Actor actor, Operation operation) {
        PluginSubmit submission = submissions.findById(submissionId)
                .orElseThrow(() -> {
                    auditQuietly(operation, actor, submissionId,
                            detail(submissionId, clock.millis()).putAll(Map.of("result", "notfound")));
                    meter("notfound");
                    return new PluginApiException("PLUGIN_FILE_SUBMISSION_NOT_FOUND",
                            "plugin.error.stagedSubmissionNotFound");
                });
        requireAuthorized(submission, actor, operation);
        String stagedKey = submission.getStagedTarballKey();
        if (stagedKey == null || stagedKey.isBlank()) {
            auditQuietly(operation, actor, submissionId,
                    detail(submissionId, clock.millis()).putAll(Map.of("result", "purged")));
            meter("purged");
            throw new PluginApiException("PLUGIN_FILE_PACKAGE_PURGED", "plugin.error.stagedPackagePurged");
        }
        if (!storage.exists(stagedKey)) {
            auditQuietly(operation, actor, submissionId,
                    detail(submissionId, clock.millis()).putAll(Map.of("result", "purged")));
            meter("purged");
            throw new PluginApiException("PLUGIN_FILE_PACKAGE_PURGED", "plugin.error.stagedPackagePurged");
        }
        return submission;
    }

    private void requireAuthorized(PluginSubmit submission, Actor actor, Operation operation) {
        if (actor == null || actor.userId() == null || actor.userId().isBlank()) {
            auditQuietly(operation, actor, submission.getId(),
                    detail(submission.getId(), clock.millis()).putAll(Map.of("result", "denied")));
            meter("denied");
            throw new PluginApiException("PLUGIN_AUTH_UNAUTHENTICATED", "plugin.error.unauthenticated");
        }
        if (!canViewSubmission(submission, actor)) {
            auditQuietly(operation, actor, submission.getId(),
                    detail(submission.getId(), clock.millis()).putAll(Map.of("result", "denied")));
            meter("denied");
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
        }
    }

    private boolean canViewSubmission(PluginSubmit submission, Actor actor) {
        // A converged submission can point to a version reviewed for another submission.
        if (submission.getPluginId() != null && submission.getPluginVersionId() != null
                && submission.getScanReportId() != null
                && versions.findById(submission.getPluginVersionId())
                        .map(PluginVersion::getScanReportId).filter(submission.getScanReportId()::equals).isPresent()) {
            var review = reviewTasks.findBySubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
                            ReviewSubjectType.PLUGIN_VERSION, submission.getPluginId(), submission.getVersion()).stream()
                    .filter(task -> submission.getPluginVersionId().equals(task.getSubjectVersionId()))
                    .filter(task -> submission.getNamespaceId().equals(task.getNamespaceId()))
                    .filter(task -> submission.getSubmittedBy().equals(task.getSubmittedBy()))
                    .findFirst();
            if (review.isPresent()) {
                return canViewReview(review.get(), actor.userId(), actor.namespaceRoles());
            }
        }
        NamespaceRole role = actor.namespaceRoles().get(submission.getNamespaceId());
        return role == NamespaceRole.ADMIN || role == NamespaceRole.OWNER
                || actor.userId().equals(submission.getSubmittedBy());
    }

    private boolean canViewReview(ReviewTask task, String userId, Map<Long, NamespaceRole> roles) {
        var namespace = namespaces.findById(task.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", task.getNamespaceId()));
        return reviewPermissions.canViewReview(task, userId, namespace.getType(), roles, rbac.getUserRoleCodes(userId));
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

    private static PluginApiException pathInvalid() {
        return new PluginApiException("PLUGIN_FILE_PATH_INVALID", "plugin.error.stagedFilePathInvalid");
    }

    // ------------------------------------------------------------------
    // 一致性校验与暂存包物化（§7.6.4）
    // ------------------------------------------------------------------

    private StagedFileListing loadListing(PluginSubmit submission, String sha512, Path tarball) {
        StagedFileListing cached = cache.get(submission.getId(), sha512,
                () -> withTimeout(properties.indexTimeout(),
                        () -> archive.readIndex(tarball, limits), "indexTimeout"));
        return new StagedFileListing(submission.getId(), sha512, cached.indexedAt(),
                cached.entryCount(), cached.totalBytes(),
                cached.limits() == null ? limits : cached.limits(), cached.entries());
    }

    private StagedFileEntry findEntry(StagedFileListing listing, String path) {
        return listing.entries().stream()
                .filter(entry -> entry.path().equals(path))
                .findFirst()
                .orElseThrow(() -> new PluginApiException("PLUGIN_FILE_NOT_FOUND",
                        "plugin.error.stagedFileNotFound"));
    }

    /**
     * 从对象存储整包取回暂存 tarball，落临时文件并流式重算 sha512。
     * 与记录值不一致 → 409、不返回任何字节、P1 告警（S9）。
     */
    private VerifiedTarball materialize(PluginSubmit submission, Operation operation) {
        String stagedKey = submission.getStagedTarballKey();
        Path workDir;
        Path target;
        try {
            workDir = Files.createTempDirectory("dshhub-plugin-browse-");
            target = workDir.resolve("package.tgz");
        } catch (IOException failure) {
            throw new IllegalStateException("failed to prepare the staged file browsing workspace", failure);
        }
        String actualSha;
        try (InputStream stream = storage.getObject(stagedKey);
             DigestInputStream digesting = new DigestInputStream(stream, sha512Digest())) {
            Files.copy(digesting, target, StandardCopyOption.REPLACE_EXISTING);
            actualSha = HexFormat.of().formatHex(digesting.getMessageDigest().digest());
        } catch (IOException failure) {
            deleteQuietly(workDir);
            throw new IllegalStateException("failed to fetch the staged package", failure);
        }
        String expectedSha = recordedSha512(submission);
        if (expectedSha == null || expectedSha.isBlank() || !expectedSha.equalsIgnoreCase(actualSha)) {
            deleteQuietly(workDir);
            meter("mismatch");
            log.warn("Staged package tampering detected [submissionId={}, expectedSha512Prefix={}, "
                            + "actualSha512Prefix={}, result=mismatch]",
                    submission.getId(), shaPrefix(expectedSha), shaPrefix(actualSha));
            auditQuietly(operation, null, submission.getId(),
                    detail(submission.getId(), clock.millis()).putAll(Map.of("result", "mismatch")));
            throw new PluginApiException("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH",
                    "plugin.error.stagedPackageMismatch",
                    Map.of("submissionId", submission.getId(),
                            "expectedSha512Prefix", shaPrefix(expectedSha),
                            "actualSha512Prefix", shaPrefix(actualSha),
                            PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.CONTACT_ADMIN.code()));
        }
        return new VerifiedTarball(workDir, target, actualSha);
    }

    /** 记录在案的期望 sha512：提交行优先，缺失时回落到版本行（§7.6.4 的 PUBLISHED 回落）。 */
    private String recordedSha512(PluginSubmit submission) {
        if (submission.getTarballSha512() != null && !submission.getTarballSha512().isBlank()) {
            return submission.getTarballSha512();
        }
        if (submission.getPluginVersionId() == null) {
            return null;
        }
        return versions.findById(submission.getPluginVersionId())
                .map(PluginVersion::getSha512)
                .orElse(null);
    }

    /** AutoCloseable 的已验证暂存包：关闭即删除临时目录，无论成功失败。 */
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
            throw new PluginApiException("PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                    "plugin.error.stagedArchiveLimitExceeded",
                    Map.of("limit", limitName, "limitValue", budget.toMillis()));
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof PluginApiException pluginFailure) {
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

    private DetailBuilder detail(Long submissionId, long startedAt) {
        return new DetailBuilder(submissionId, startedAt);
    }

    private final class DetailBuilder {
        private final Map<String, Object> fields = new LinkedHashMap<>();

        private DetailBuilder(Long submissionId, long startedAt) {
            fields.put("submissionId", submissionId);
            fields.put("durationMs", clock.millis() - startedAt);
        }

        private DetailBuilder putAll(Map<String, Object> extra) {
            fields.putAll(extra);
            return this;
        }
    }

    private DetailBuilder fileDetail(Long submissionId, long startedAt, StagedFileEntry entry) {
        DetailBuilder builder = detail(submissionId, startedAt);
        builder.fields.put("path", entry.path());
        builder.fields.put("size", entry.size());
        builder.fields.put("binary", entry.binary());
        return builder;
    }

    private void audit(Operation operation, Actor actor, Long submissionId, DetailBuilder detail) {
        try {
            audit.record(userIdOf(actor), operation.action, TARGET_TYPE, submissionId,
                    requestIds.current(), transportField(actor, AuditRequestContext::clientIp),
                    transportField(actor, AuditRequestContext::userAgent),
                    mapper.writeValueAsString(detail.fields));
        } catch (Exception failure) {
            // 审计写失败即不返回内容（§7.6.5 硬规则 3，fail closed）。
            log.warn("Staged file audit could not be written, failing closed [submissionId={}, action={}]",
                    submissionId, operation.action, failure);
            throw new PluginApiException("PLUGIN_FILE_BROWSE_DISABLED", "plugin.error.fileBrowseDisabled");
        }
    }

    /** 拒绝路径不返回内容，审计失败只告警不改变响应（fail-closed 只约束内容返回）。 */
    private void auditQuietly(Operation operation, Actor actor, Long submissionId, DetailBuilder detail) {
        try {
            audit.record(userIdOf(actor), operation.action, TARGET_TYPE, submissionId,
                    requestIds.current(), transportField(actor, AuditRequestContext::clientIp),
                    transportField(actor, AuditRequestContext::userAgent),
                    mapper.writeValueAsString(detail.fields));
        } catch (Exception failure) {
            log.warn("Staged file denial audit could not be written [submissionId={}, action={}]",
                    submissionId, operation.action, failure);
        }
    }

    private static String userIdOf(Actor actor) {
        return actor == null || actor.userId() == null || actor.userId().isBlank()
                ? "anonymous" : actor.userId();
    }

    private static String transportField(Actor actor, Function<AuditRequestContext, String> field) {
        return actor == null || actor.transport() == null ? null : field.apply(actor.transport());
    }

    private void meter(String result) {
        meters.counter(METRIC_NAME, "result", result).increment();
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
