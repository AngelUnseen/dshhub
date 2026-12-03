package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.cache.PluginStagedFileIndexCache;
import com.scb.dshhub.config.PluginStagedFileProperties;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.validation.PluginArchiveReaderPort;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.storage.ObjectStorageService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

class ReviewPluginDetailAppServiceTest {
    private static final Long SUBMISSION_ID = 11L;
    private static final Long VERSION_ID = 12L;
    private static final Long NAMESPACE_ID = 13L;
    private static final String KEY = "plugin/staging/11/package.tgz";
    private static final String PATH = "README.md";
    private static final byte[] ARCHIVE = "staged archive".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TEXT = "review text".getBytes(StandardCharsets.UTF_8);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private static final ArchiveLimits LIMITS = new ArchiveLimits(500, 10_000, 1000, 512, 100, 4096);
    private static final ReviewPluginDetailAppService.Actor ADMIN =
            new ReviewPluginDetailAppService.Actor("admin", Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), null);

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
    private final PluginSubmitRepository submissions = mock(PluginSubmitRepository.class);
    private final ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final ReviewPermissionChecker reviewPermissions = mock(ReviewPermissionChecker.class);
    private final RbacService rbac = mock(RbacService.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginSubmit submission = mock(PluginSubmit.class);
    private final PluginVersion version = mock(PluginVersion.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginArchiveReaderPort archive = mock(PluginArchiveReaderPort.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private ReviewPluginDetailAppService service;

    @BeforeEach
    void setUp() {
        var properties = new PluginStagedFileProperties(true, Duration.ofSeconds(5),
                Duration.ofSeconds(5), Duration.ofMinutes(5), 16);
        service = new ReviewPluginDetailAppService(submissions, versions, reviewTasks,
                plugins, reports,
                namespaces, reviewPermissions, rbac, storage, archive,
                new PluginStagedFileIndexCache(properties, CLOCK), properties, LIMITS, audit, mapper,
                requestIds, meters, CLOCK);
        when(submissions.findById(SUBMISSION_ID)).thenReturn(Optional.of(submission));
        when(submission.getId()).thenReturn(SUBMISSION_ID);
        when(submission.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(submission.getSubmittedBy()).thenReturn("author");
        when(submission.getPluginVersionId()).thenReturn(VERSION_ID);
        when(submission.getStagedTarballKey()).thenReturn(KEY);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(storage.exists(KEY)).thenReturn(true);
        stage(ARCHIVE);
        var entry = new StagedFileEntry(PATH, TEXT.length, false, false);
        when(archive.readIndex(any(), eq(LIMITS))).thenReturn(new StagedFileListing(
                SUBMISSION_ID, sha512(ARCHIVE), CLOCK.instant(), 1, TEXT.length, LIMITS, List.of(entry)));
        when(archive.readEntry(any(), eq(entry), eq(LIMITS)))
                .thenReturn(new StagedEntryBytes(PATH, TEXT, "text/plain", false));
        when(archive.detectBinary(any(), eq(PATH))).thenReturn(new BinaryVerdict(false, false, "text/plain"));
    }

    @Test
    void assemblesPluginDetailsFromTheReviewedVersionAndItsScanReport() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, 14L, NAMESPACE_ID, "1.0.0", "author");
        var plugin = mock(Plugin.class);
        var report = mock(PluginScanReport.class);
        when(plugins.findById(14L)).thenReturn(Optional.of(plugin));
        when(plugin.getPackageName()).thenReturn("@example/plugin");
        when(version.getVersion()).thenReturn("1.0.0");
        when(version.getSha512()).thenReturn(sha512(ARCHIVE));
        when(version.getScanReportId()).thenReturn(15L);
        when(reports.findById(15L)).thenReturn(Optional.of(report));
        when(report.getPluginSubmissionId()).thenReturn(SUBMISSION_ID);
        when(report.getVerdict()).thenReturn(PluginScanVerdict.REVIEW);
        when(report.getCapabilities()).thenReturn("[{\"name\":\"filesystem\"}]");
        when(report.getRedLineCodes()).thenReturn("[{\"code\":\"example-rule\"}]");
        when(report.getReport()).thenReturn("{}");
        when(report.isReportTruncated()).thenReturn(true);

        var namespace = new Namespace("team", "Team", "owner");
        var platformRoles = Set.of("SKILL_ADMIN");
        when(reviewTasks.findById(91L)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("reviewer")).thenReturn(platformRoles);
        when(reviewPermissions.canViewReview(task, "reviewer", namespace.getType(), Map.of(), platformRoles))
                .thenReturn(true);

        var detail = service.getReviewPluginDetail(91L, "reviewer", null);

        assertThat(detail.packageName()).isEqualTo("@example/plugin");
        assertThat(detail.version()).isEqualTo("1.0.0");
        assertThat(detail.tarballSha512()).isEqualTo(sha512(ARCHIVE));
        assertThat(detail.submissionId()).isEqualTo(SUBMISSION_ID);
        assertThat(detail.verdict()).isEqualTo("review");
        assertThat(detail.capabilities()).containsExactly("filesystem");
        assertThat(detail.redLines()).containsExactly("example-rule");
        assertThat(detail.report()).isEqualTo("{}");
        assertThat(detail.reportTruncated()).isTrue();
        verifyNoInteractions(storage, archive);
    }

    @Test
    void pluginDetailChecksViewAccessBeforeReadingEvidence() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, 14L, NAMESPACE_ID, "1.0.0", "author");
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(91L)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("outsider")).thenReturn(Set.of());

        assertThrows(DomainForbiddenException.class, () -> service.getReviewPluginDetail(91L, "outsider", Map.of()));
        verifyNoInteractions(plugins, reports);
    }

    @Test
    void pluginDetailReturnsNotFoundForOtherReviewSubjects() {
        var task = ReviewTask.forSuiteVersion(VERSION_ID, 14L, NAMESPACE_ID, "1.0.0", "author");
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(91L)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("author")).thenReturn(Set.of());
        when(reviewPermissions.canViewReview(task, "author", namespace.getType(), Map.of(), Set.of())).thenReturn(true);

        assertThrows(DomainNotFoundException.class, () -> service.getReviewPluginDetail(91L, "author", Map.of()));
        verifyNoInteractions(plugins, reports);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void deniesUnauthorizedAndUnavailableRequestsBeforeReadingTheArchive(Operation operation) {
        assertStatus(401, () -> call(operation, new ReviewPluginDetailAppService.Actor(null, Map.of(), null)));
        assertStatus(403, () -> call(operation, new ReviewPluginDetailAppService.Actor(
                "member", Map.of(NAMESPACE_ID, NamespaceRole.MEMBER), null)));
        assertStatus(403, () -> call(operation, new ReviewPluginDetailAppService.Actor("outsider", Map.of(), null)));
        when(submissions.findById(SUBMISSION_ID)).thenReturn(Optional.empty());
        assertStatus(404, () -> call(operation, ADMIN));
        when(submissions.findById(SUBMISSION_ID)).thenReturn(Optional.of(submission));
        when(submission.getStagedTarballKey()).thenReturn(null);
        assertStatus(410, () -> call(operation, ADMIN));
        verifyNoInteractions(archive, storage);
        when(submission.getStagedTarballKey()).thenReturn(KEY);
        when(storage.exists(KEY)).thenReturn(false);
        assertStatus(410, () -> call(operation, ADMIN));
        verifyNoInteractions(archive);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void stagedFilesFollowReviewDetailAccessForEveryOperation(Operation operation) {
        var reviewer = new ReviewPluginDetailAppService.Actor("platform-admin", Map.of(), null);
        var task = ReviewTask.forPluginVersion(VERSION_ID, 14L, NAMESPACE_ID, "1.0.0", "author");
        when(submission.getPluginId()).thenReturn(14L);
        when(submission.getVersion()).thenReturn("1.0.0");
        when(submission.getScanReportId()).thenReturn(15L);
        when(version.getScanReportId()).thenReturn(16L);

        assertStatus(403, () -> call(operation, reviewer));
        verifyNoInteractions(namespaces, reviewPermissions, rbac, archive, storage);

        when(version.getScanReportId()).thenReturn(15L);
        when(reviewTasks.findBySubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
                ReviewSubjectType.PLUGIN_VERSION, 14L, "1.0.0")).thenReturn(List.of(task));

        var namespace = new com.scb.dshhub.domain.namespace.Namespace("team", "Team", "owner");
        var platformRoles = java.util.Set.of("SKILL_ADMIN");
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes(reviewer.userId())).thenReturn(platformRoles);
        assertStatus(403, () -> call(operation, reviewer));
        verifyNoInteractions(archive, storage);

        when(reviewPermissions.canViewReview(task, reviewer.userId(), namespace.getType(),
                reviewer.namespaceRoles(), platformRoles)).thenReturn(true);
        call(operation, reviewer);
        verify(storage).exists(KEY);
    }

    @Test
    void changedStoredBytesAreRejectedBeforeReadingAnyText() {
        when(storage.getObject(KEY)).thenAnswer(invocation -> new ByteArrayInputStream(new byte[] {1, 2, 3}));

        var failure = assertThrows(PluginApiException.class, () -> call(Operation.TEXT, ADMIN));

        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH");
        assertThat(failure.statusCode()).isEqualTo(409);
        verifyNoInteractions(archive);
        assertThat(meters.find("dshhub.plugin.staged_file").tag("result", "mismatch").counter().count()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void recordsSuccessfulReadsOrFailsClosedWhenAuditCannotBeWritten(Operation operation) throws Exception {
        call(operation, ADMIN);
        var detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(eq("admin"), eq(operation.action), any(), nullable(Long.class),
                nullable(String.class), nullable(String.class), nullable(String.class), detail.capture());
        var payload = mapper.readTree(detail.getValue());
        assertThat(payload.path("submissionId").asLong()).isEqualTo(SUBMISSION_ID);
        if (operation != Operation.LIST) {
            assertThat(payload.path("path").asText()).isEqualTo(PATH);
        }
        assertThat(payload.path("result").asText()).isNotBlank();

        when(audit.record(eq("admin"), eq(operation.action), any(), nullable(Long.class),
                nullable(String.class), nullable(String.class), nullable(String.class), any()))
                .thenThrow(new IllegalStateException("audit store unavailable"));
        assertStatus(503, () -> call(operation, ADMIN));
    }

    @Test
    void concurrentRequestsShareIndexAndChangedShaRequiresAnotherRead() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<StagedFileListing> request = () -> service.list(SUBMISSION_ID, ADMIN);
            for (var result : executor.invokeAll(Collections.nCopies(10, request))) {
                assertThat(result.get().entries()).extracting(StagedFileEntry::path).containsExactly(PATH);
            }
        }
        service.list(SUBMISSION_ID, ADMIN);
        verify(archive, times(1)).readIndex(any(), eq(LIMITS));

        stage("new staged archive".getBytes(StandardCharsets.UTF_8));
        service.list(SUBMISSION_ID, ADMIN);
        verify(archive, times(2)).readIndex(any(), eq(LIMITS));
    }

    private void stage(byte[] bytes) {
        when(submission.getTarballSha512()).thenReturn(sha512(bytes));
        when(version.getSha512()).thenReturn(sha512(bytes));
        when(storage.getObject(KEY)).thenAnswer(invocation -> new ByteArrayInputStream(bytes));
    }

    private static String sha512(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void assertStatus(int status, Runnable operation) {
        assertThat(assertThrows(PluginApiException.class, operation::run).statusCode()).isEqualTo(status);
    }

    private void call(Operation operation, ReviewPluginDetailAppService.Actor actor) {
        switch (operation) {
            case LIST -> service.list(SUBMISSION_ID, actor);
            case TEXT -> service.readText(SUBMISSION_ID, PATH, actor);
            case DOWNLOAD -> service.openDownload(SUBMISSION_ID, PATH, actor);
        }
    }

    enum Operation {
        LIST("PLUGIN_SUBMISSION_FILES_VIEWED"),
        TEXT("PLUGIN_SUBMISSION_FILE_VIEWED"),
        DOWNLOAD("PLUGIN_SUBMISSION_FILE_DOWNLOADED");

        private final String action;

        Operation(String action) {
            this.action = action;
        }
    }
}
