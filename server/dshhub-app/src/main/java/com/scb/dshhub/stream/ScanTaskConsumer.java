package com.scb.dshhub.stream;

import com.scb.dshhub.domain.security.ScanTask;
import com.scb.dshhub.domain.security.ScanTaskProducer;
import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityScanRequest;
import com.scb.dshhub.domain.security.SecurityScanResponse;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.security.SecurityScanner;
import com.scb.dshhub.domain.security.SecurityScannerRegistry;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.observability.MessageObservationSupport;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.infra.scanner.SecurityScanException;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ScanTaskConsumer extends AbstractStreamConsumer<ScanTaskConsumer.ScanTaskPayload> {
    private static final Path SCAN_TEMP_DIR = Paths.get("/tmp/dshhub-scans").toAbsolutePath().normalize();
    private static final Duration DEFAULT_MAX_UNAVAILABLE_AGE = Duration.ofHours(1);
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    private final RedissonClient redissonClient;
    private final SecurityScannerRegistry scanners;

    /**
     * Optional: only the plugin branch needs it, to prove the staged tarball is the one that was
     * accepted. Missing dependency degrades to "no digest check" instead of failing startup.
     */
    private com.scb.dshhub.domain.plugin.PluginVersionRepository pluginVersions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPluginVersions(com.scb.dshhub.domain.plugin.PluginVersionRepository repository) {
        this.pluginVersions = repository;
    }
    private final SecurityScanService securityScanService;
    private final SkillVersionRepository skillVersionRepository;
    private final ScanTaskProducer scanTaskProducer;
    private final ObjectStorageService objectStorageService;
    private final int maxRetryAttempts;
    private final Duration maxUnavailableAge;
    private final Clock clock;

    public ScanTaskConsumer(RedissonClient redissonClient,
                            String streamKey,
                            String groupName,
                            SecurityScannerRegistry scanners,
                            SecurityScanService securityScanService,
                            SkillVersionRepository skillVersionRepository,
                            ScanTaskProducer scanTaskProducer,
                            ObjectStorageService objectStorageService,
                            MessageObservationSupport messageObservationSupport) {
        super(redissonClient, streamKey, groupName, messageObservationSupport);
        this.redissonClient = redissonClient;
        this.scanners = scanners;
        this.securityScanService = securityScanService;
        this.skillVersionRepository = skillVersionRepository;
        this.scanTaskProducer = scanTaskProducer;
        this.objectStorageService = objectStorageService;
        this.maxRetryAttempts = 3;
        this.maxUnavailableAge = DEFAULT_MAX_UNAVAILABLE_AGE;
        this.clock = Clock.systemUTC();
    }

    public ScanTaskConsumer(RedissonClient redissonClient,
                            String streamKey,
                            String groupName,
                            SecurityScannerRegistry scanners,
                            SecurityScanService securityScanService,
                            SkillVersionRepository skillVersionRepository,
                            ScanTaskProducer scanTaskProducer,
                            ObjectStorageService objectStorageService,
                            boolean reclaimEnabled,
                            Duration reclaimMinIdle,
                            int reclaimBatchSize,
                            Duration reclaimInterval,
                            int maxRetryAttempts,
                            Duration maxUnavailableAge,
                            Clock clock,
                            MessageObservationSupport messageObservationSupport) {
        super(
                redissonClient,
                streamKey,
                groupName,
                reclaimEnabled,
                reclaimMinIdle,
                reclaimBatchSize,
                reclaimInterval,
                messageObservationSupport
        );
        this.redissonClient = redissonClient;
        this.scanners = scanners;
        this.securityScanService = securityScanService;
        this.skillVersionRepository = skillVersionRepository;
        this.scanTaskProducer = scanTaskProducer;
        this.objectStorageService = objectStorageService;
        this.maxRetryAttempts = maxRetryAttempts;
        if (maxUnavailableAge == null || maxUnavailableAge.isZero() || maxUnavailableAge.isNegative()) {
            throw new IllegalArgumentException("maxUnavailableAge must be positive");
        }
        this.maxUnavailableAge = maxUnavailableAge;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Convenience constructor for a deployment with a single scanner. */
    public ScanTaskConsumer(RedissonClient redissonClient,
                            String streamKey,
                            String groupName,
                            SecurityScanner securityScanner,
                            SecurityScanService securityScanService,
                            SkillVersionRepository skillVersionRepository,
                            ScanTaskProducer scanTaskProducer,
                            ObjectStorageService objectStorageService,
                            MessageObservationSupport messageObservationSupport) {
        this(redissonClient, streamKey, groupName, new SecurityScannerRegistry(List.of(securityScanner)),
                securityScanService, skillVersionRepository, scanTaskProducer, objectStorageService,
                messageObservationSupport);
    }

    /** Convenience constructor for a deployment with a single scanner. */
    public ScanTaskConsumer(RedissonClient redissonClient,
                            String streamKey,
                            String groupName,
                            SecurityScanner securityScanner,
                            SecurityScanService securityScanService,
                            SkillVersionRepository skillVersionRepository,
                            ScanTaskProducer scanTaskProducer,
                            ObjectStorageService objectStorageService,
                            boolean reclaimEnabled,
                            Duration reclaimMinIdle,
                            int reclaimBatchSize,
                            Duration reclaimInterval,
                            int maxRetryAttempts,
                            Duration maxUnavailableAge,
                            Clock clock,
                            MessageObservationSupport messageObservationSupport) {
        this(redissonClient, streamKey, groupName, new SecurityScannerRegistry(List.of(securityScanner)),
                securityScanService, skillVersionRepository, scanTaskProducer, objectStorageService,
                reclaimEnabled, reclaimMinIdle, reclaimBatchSize, reclaimInterval, maxRetryAttempts,
                maxUnavailableAge, clock, messageObservationSupport);
    }

    @Override
    protected int readBatchSize() {
        return 1;
    }

    @Override
    protected int maxRetryCount() {
        return maxRetryAttempts;
    }

    @Override
    protected Exception observationError(Exception error) {
        return new IllegalStateException("Security scan failed: " + error.getClass().getSimpleName());
    }

    @Override
    protected boolean shouldDeferFailure(ScanTaskPayload payload, Exception error) {
        return error instanceof ConcurrentScanInProgressException
                || (isScannerUnavailable(error) && !hasUnavailableRecoveryExpired(payload));
    }

    @Override
    protected boolean shouldRetry(ScanTaskPayload payload, Exception error, int retryCount) {
        // Deterministic rejections (broken package, unpack limits) do not get better by rescanning
        // the same frozen bytes: retrying only delays the real reason by three more scanner calls.
        if (error instanceof SecurityScanException scanError && !scanError.isRetryable()) {
            return false;
        }
        if (isScannerUnavailable(error) && hasUnavailableRecoveryExpired(payload)) {
            return false;
        }
        return super.shouldRetry(payload, error, retryCount);
    }

    @Override
    protected String finalFailureReason(ScanTaskPayload payload, Exception error, int retryCount) {
        // The adapter already produced a sanitised, author-facing reason; keep it instead of
        // overwriting it with "the scanner did not recover".
        if (error instanceof SecurityScanException scanError && !scanError.isRetryable()) {
            log.error("Security scan rejected the package: taskId={}, versionId={}, scanner={}, retryCount={}",
                    payload.taskId(), payload.versionId(), payload.scannerType(), retryCount);
            return scanError.getMessage();
        }
        log.error("Security scan failed after retries: taskId={}, versionId={}, scanner={}, retryCount={}, errorType={}",
                payload.taskId(), payload.versionId(), payload.scannerType(), retryCount,
                error.getClass().getSimpleName());
        if (isScannerUnavailable(error) && hasUnavailableRecoveryExpired(payload)) {
            return "Security scanner did not recover before the configured timeout. "
                    + "Retry after scanner availability is restored.";
        }
        return "Security scan failed after automatic retries. Retry the scan or contact an administrator.";
    }

    @Override
    protected void markDeferred(ScanTaskPayload payload, Exception error) {
        cleanupRetryTempPath(payload);
        log.warn("Scanner unavailable; keeping task pending for later recovery: taskId={}, versionId={}, "
                        + "taskAge={}, maxUnavailableAge={}, errorType={}",
                payload.taskId(), payload.versionId(), taskAge(payload), maxUnavailableAge,
                error.getClass().getSimpleName());
    }

    @Override
    protected String taskDisplayName() {
        return "Security Scan";
    }

    @Override
    protected String consumerPrefix() {
        return "scanner";
    }

    /**
     * 消息里的保留键：它们是任务信封本身，其余键（如 {@code packageName} / {@code version} /
     * {@code spec}）是扫描器选项，必须原样交给适配器。插件扫描的裁决与指纹都依赖它们，
     * 早期版本把它们丢在这里，导致插件扫描请求连正文都组不出来。
     */
    private static final java.util.Set<String> RESERVED_MESSAGE_KEYS = java.util.Set.of(
            "taskId", "versionId", "packagePath", "skillPath", "bundleKey", "publisherId",
            "createdAtMillis", "subjectType", "scannerType", "retryCount");

    @Override
    protected ScanTaskPayload parsePayload(String messageId, Map<String, String> data) {
        String versionId = data.get("versionId");
        if (versionId == null || versionId.isEmpty()) {
            return null;
        }
        try {
            String scannerTypeValue = data.getOrDefault("scannerType", ScannerType.SKILL_SCANNER.getValue());
            ScannerType scannerType = ScannerType.fromValue(scannerTypeValue);
            SecuritySubjectType subjectType = SecuritySubjectType.fromValue(
                    data.getOrDefault("subjectType", SecuritySubjectType.SKILL_VERSION.name()));
            // Messages published before the rename still carry the legacy key.
            String packagePath = data.containsKey("packagePath")
                    ? data.get("packagePath") : data.get("skillPath");
            return new ScanTaskPayload(
                    data.get("taskId"),
                    Long.valueOf(versionId),
                    blankToNull(packagePath),
                    blankToNull(data.get("bundleKey")),
                    scannerType,
                    subjectType,
                    parseRetryCount(data),
                    parseCreatedAtMillis(messageId, data.get("createdAtMillis")),
                    scanOptionsOf(data)
            );
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Map<String, String> scanOptionsOf(Map<String, String> data) {
        if (data == null || data.isEmpty()) {
            return Map.of();
        }
        Map<String, String> options = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : data.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || RESERVED_MESSAGE_KEYS.contains(key) || value == null || value.isBlank()) {
                continue;
            }
            options.put(key, value);
        }
        return Map.copyOf(options);
    }

    @Override
    protected String payloadIdentifier(ScanTaskPayload payload) {
        return "taskId=" + payload.taskId() + ", versionId=" + payload.versionId() + ", scanner=" + payload.scannerType();
    }

    @Override
    protected void markProcessing(ScanTaskPayload payload) {
        log.info("Processing security scan task: taskId={}, versionId={}, scanner={}, retryCount={}, source={}",
                payload.taskId(),
                payload.versionId(),
                payload.scannerType(),
                payload.retryCount(),
                payload.sourceDescription());
    }

    @Override
    protected void processBusiness(ScanTaskPayload payload) {
        if (securityScanService.isTaskAlreadyProcessed(payload.taskId())) {
            log.info("Skipping already processed security scan task: taskId={}, versionId={}", payload.taskId(), payload.versionId());
            return;
        }
        RLock processingLock = redissonClient.getLock("dshhub:scan:processing:" + payload.taskId());
        boolean acquired = false;
        try {
            acquired = processingLock.tryLock();
            if (!acquired) {
                log.info("Skipping concurrently processed security scan task: taskId={}, versionId={}",
                        payload.taskId(), payload.versionId());
                payload.skipCleanup();
                // A normal return is treated as success by AbstractStreamConsumer and ACKs
                // the Redis entry. Requeue through the common failure path instead, so a
                // reclaimed duplicate cannot erase the only durable delivery while the active
                // scanner still owns the task lock.
                throw new ConcurrentScanInProgressException(payload.taskId());
            }
            if (securityScanService.isTaskAlreadyProcessed(payload.taskId())) {
                return;
            }
            executeScan(payload);
        } finally {
            if (acquired && processingLock.isHeldByCurrentThread()) {
                processingLock.unlock();
            }
        }
    }

    private void executeScan(ScanTaskPayload payload) {
        String packagePath = resolveWorkingPackagePath(payload);
        // 扫描器选项（插件侧的 packageName/version/spec）必须在受理时冻结、在消费时原样带上：
        // 它们既进扫描请求正文，也是扫描报告与放行记录的对账坐标。
        SecurityScanRequest request = new SecurityScanRequest(
                payload.taskId(), payload.versionId(), packagePath, payload.scanOptions());
        SecurityScanner scanner = scanners.find(payload.scannerType())
                .orElseThrow(() -> new SecurityScanException(
                        "No security scanner configured for " + payload.scannerType().getValue()));
        SecurityScanResponse response = scanner.scan(request);
        securityScanService.processScanResult(
                payload.taskId(), payload.versionId(), payload.scannerType(), response);
    }

    private static final class ConcurrentScanInProgressException extends RuntimeException {
        private ConcurrentScanInProgressException(String taskId) {
            super("Security scan is already in progress: taskId=" + taskId);
        }
    }

    @Override
    protected void markCompleted(ScanTaskPayload payload) {
        cleanupTempPath(payload.cleanupPath());
    }

    @Override
    protected void markFailed(ScanTaskPayload payload, String error) {
        log.error("Security scan task failed permanently: taskId={}, versionId={}, scanner={}, source={}, "
                        + "taskAge={}, maxUnavailableAge={}, error={}",
                payload.taskId(),
                payload.versionId(),
                payload.scannerType(),
                payload.sourceDescription(),
                taskAge(payload),
                maxUnavailableAge,
                error);
        try {
            securityScanService.processScanFailure(
                    payload.taskId(), payload.versionId(), payload.scannerType(), error);
        } finally {
            cleanupTempPath(payload.cleanupPath());
        }
    }


    @Override
    protected void retryMessage(ScanTaskPayload payload, int retryCount) {
        log.warn("Retrying security scan task: taskId={}, versionId={}, scanner={}, nextRetryCount={}, source={}",
                payload.taskId(),
                payload.versionId(),
                payload.scannerType(),
                retryCount,
                payload.sourceDescription());
        cleanupRetryTempPath(payload);
        try {
            // 重试要原样带回扫描器选项：丢了 packageName/version/spec，插件扫描即便重试成功
            // 也会拿不到坐标（早期实现只带 retryCount/scannerType 两个键）。
            Map<String, String> metadata = new java.util.LinkedHashMap<>(payload.scanOptions());
            metadata.put("retryCount", String.valueOf(retryCount));
            metadata.put("scannerType", payload.scannerType().getValue());
            scanTaskProducer.publishScanTask(new ScanTask(
                    payload.taskId(),
                    payload.versionId(),
                    payload.packagePath(),
                    payload.bundleKey(),
                    null,
                    System.currentTimeMillis(),
                    Map.copyOf(metadata),
                    payload.subjectType()
            ));
        } catch (RuntimeException exception) {
            // The original stream entry remains pending for reclaim. Do not expose a
            // Redis exception that may include serialized task fields to logs or traces.
            throw new IllegalStateException("Security scan retry publication failed");
        }
    }

    private String resolveWorkingPackagePath(ScanTaskPayload payload) {
        if (payload.bundleKey() == null) {
            if (payload.packagePath() == null || payload.packagePath().isBlank()) {
                throw new IllegalStateException("Security scan task missing packagePath and bundleKey");
            }
            payload.markWorkingSkillPath(payload.packagePath());
            return payload.packagePath();
        }

        try {
            Files.createDirectories(SCAN_TEMP_DIR);
            // Plugin artifacts are tarballs, skill bundles are zips; the scanner reads the bytes,
            // but the suffix keeps the multipart filename honest.
            String suffix = payload.subjectType() == SecuritySubjectType.PLUGIN_VERSION ? ".tgz" : ".zip";
            Path tempFile = Files.createTempFile(SCAN_TEMP_DIR, payload.versionId() + "-", suffix);
            payload.markWorkingSkillPath(tempFile.toString());
            try (InputStream inputStream = objectStorageService.getObject(payload.bundleKey())) {
                Files.copy(inputStream, tempFile, StandardCopyOption.REPLACE_EXISTING);
            }
            verifyArtifactDigest(payload, tempFile);
            log.debug("Staged security scan bundle: taskId={}, versionId={}, bundleKey={}, tempPath={}",
                    payload.taskId(), payload.versionId(), payload.bundleKey(), tempFile);
            return tempFile.toString();
        } catch (Exception e) {
            log.error("Failed to stage security scan bundle: taskId={}, versionId={}, bundleKey={}, errorType={}",
                    payload.taskId(), payload.versionId(), payload.bundleKey(), e.getClass().getSimpleName());
            cleanupTempPath(payload.workingSkillPath());
            throw new IllegalStateException("Failed to stage scan bundle");
        }
    }

    /**
     * "The scan covered the artifact that was published": the accepted tarball digest is frozen on
     * the version row, so a mismatch means the object under the key changed underneath us. Failing
     * closed here is the only safe answer — retrying will not repair a corrupted object.
     */
    private void verifyArtifactDigest(ScanTaskPayload payload, Path tempFile) throws Exception {
        if (payload.subjectType() != SecuritySubjectType.PLUGIN_VERSION || pluginVersions == null) {
            return;
        }
        String expected = pluginVersions.findById(payload.versionId())
                .map(com.scb.dshhub.domain.plugin.PluginVersion::getSha512)
                .orElse(null);
        if (expected == null || expected.isBlank()) {
            // npm/git sources are scanned from the registry/checkout, not from a stored tarball.
            return;
        }
        String actual = java.util.HexFormat.of().formatHex(digest(tempFile));
        if (!expected.equalsIgnoreCase(actual)) {
            throw new IllegalStateException(
                    "Security scan artifact digest mismatch: versionId=" + payload.versionId());
        }
    }

    private static byte[] digest(Path file) throws Exception {
        var md = java.security.MessageDigest.getInstance("SHA-512");
        try (var in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                md.update(buffer, 0, read);
            }
        }
        return md.digest();
    }

    private void cleanupRetryTempPath(ScanTaskPayload payload) {
        if (payload.bundleKey() != null) {
            cleanupTempPath(payload.workingSkillPath());
        }
    }

    private void cleanupTempPath(String packagePath) {
        if (packagePath == null || packagePath.isBlank()) {
            return;
        }
        try {
            Path path = Paths.get(packagePath).toAbsolutePath().normalize();
            if (!path.startsWith(SCAN_TEMP_DIR)) {
                log.warn("Skipping cleanup for path outside scan temp directory: {}", packagePath);
                return;
            }
            if (Files.isDirectory(path)) {
                try (var walk = Files.walk(path)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.delete(p);
                        } catch (IOException ignored) {
                        }
                    });
                }
            } else if (Files.exists(path)) {
                Files.delete(path);
            }
        } catch (Exception e) {
            log.warn("Failed to cleanup temp path: {}, errorType={}",
                    packagePath, e.getClass().getSimpleName());
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private boolean isScannerUnavailable(Exception error) {
        return error instanceof SecurityScanException scanError && scanError.isScannerUnavailable();
    }

    private boolean hasUnavailableRecoveryExpired(ScanTaskPayload payload) {
        Instant now = clock.instant();
        long createdAtMillis = payload.createdAtMillis();
        if (createdAtMillis <= 0 || createdAtMillis > now.plus(MAX_CLOCK_SKEW).toEpochMilli()) {
            return true;
        }
        try {
            return !Instant.ofEpochMilli(createdAtMillis).plus(maxUnavailableAge).isAfter(now);
        } catch (DateTimeException | ArithmeticException ignored) {
            return true;
        }
    }

    private Duration taskAge(ScanTaskPayload payload) {
        try {
            Duration age = Duration.between(Instant.ofEpochMilli(payload.createdAtMillis()), clock.instant());
            return age.isNegative() ? Duration.ZERO : age;
        } catch (DateTimeException | ArithmeticException ignored) {
            return maxUnavailableAge;
        }
    }

    private long parseCreatedAtMillis(String messageId, String value) {
        Long createdAt = parsePositiveLong(value);
        if (createdAt != null) {
            return createdAt;
        }
        int separator = messageId.indexOf('-');
        String redisTimestamp = separator >= 0 ? messageId.substring(0, separator) : messageId;
        Long fallback = parsePositiveLong(redisTimestamp);
        return fallback != null ? fallback : 0L;
    }

    private Long parsePositiveLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    protected static final class ScanTaskPayload {
        private final String taskId;
        private final Long versionId;
        private final String packagePath;
        private final String bundleKey;
        private final ScannerType scannerType;
        private final SecuritySubjectType subjectType;
        private final int retryCount;
        private final long createdAtMillis;
        private final Map<String, String> scanOptions;
        private String workingSkillPath;
        private boolean cleanupEnabled = true;

        protected ScanTaskPayload(String taskId, Long versionId, String packagePath, String bundleKey, ScannerType scannerType) {
            this(taskId, versionId, packagePath, bundleKey, scannerType, SecuritySubjectType.SKILL_VERSION, 0,
                    System.currentTimeMillis());
        }

        protected ScanTaskPayload(String taskId,
                                  Long versionId,
                                  String packagePath,
                                  String bundleKey,
                                  ScannerType scannerType,
                                  int retryCount) {
            this(taskId, versionId, packagePath, bundleKey, scannerType, SecuritySubjectType.SKILL_VERSION,
                    retryCount, System.currentTimeMillis());
        }

        protected ScanTaskPayload(String taskId,
                                  Long versionId,
                                  String packagePath,
                                  String bundleKey,
                                  ScannerType scannerType,
                                  int retryCount,
                                  long createdAtMillis) {
            this(taskId, versionId, packagePath, bundleKey, scannerType, SecuritySubjectType.SKILL_VERSION,
                    retryCount, createdAtMillis);
        }

        protected ScanTaskPayload(String taskId,
                                  Long versionId,
                                  String packagePath,
                                  String bundleKey,
                                  ScannerType scannerType,
                                  SecuritySubjectType subjectType,
                                  int retryCount,
                                  long createdAtMillis) {
            this(taskId, versionId, packagePath, bundleKey, scannerType, subjectType, retryCount,
                    createdAtMillis, Map.of());
        }

        protected ScanTaskPayload(String taskId,
                                  Long versionId,
                                  String packagePath,
                                  String bundleKey,
                                  ScannerType scannerType,
                                  SecuritySubjectType subjectType,
                                  int retryCount,
                                  long createdAtMillis,
                                  Map<String, String> scanOptions) {
            this.taskId = taskId;
            this.versionId = versionId;
            this.packagePath = packagePath;
            this.bundleKey = bundleKey;
            this.scannerType = scannerType;
            this.subjectType = subjectType == null ? SecuritySubjectType.SKILL_VERSION : subjectType;
            this.retryCount = retryCount;
            this.createdAtMillis = createdAtMillis;
            this.scanOptions = scanOptions == null ? Map.of() : Map.copyOf(scanOptions);
        }

        protected String taskId() {
            return taskId;
        }

        protected Long versionId() {
            return versionId;
        }

        protected String packagePath() {
            return packagePath;
        }

        protected String bundleKey() {
            return bundleKey;
        }

        protected ScannerType scannerType() {
            return scannerType;
        }

        protected SecuritySubjectType subjectType() {
            return subjectType;
        }

        protected int retryCount() {
            return retryCount;
        }

        protected long createdAtMillis() {
            return createdAtMillis;
        }

        protected Map<String, String> scanOptions() {
            return scanOptions;
        }

        protected void markWorkingSkillPath(String workingSkillPath) {
            this.workingSkillPath = workingSkillPath;
        }

        protected String cleanupPath() {
            if (!cleanupEnabled) {
                return null;
            }
            return workingSkillPath != null ? workingSkillPath : packagePath;
        }

        protected void skipCleanup() {
            cleanupEnabled = false;
        }

        protected String workingSkillPath() {
            return workingSkillPath;
        }

        protected String sourceDescription() {
            if (bundleKey != null) {
                return "bundleKey:" + bundleKey;
            }
            return "packagePath:" + packagePath;
        }
    }
}
