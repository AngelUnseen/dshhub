package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.plugin.validation.PluginArchiveReaderPort;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.review.ReviewKind;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.dto.ReviewSkillDetailResponse;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

/**
 * 审核详情与暂存包浏览：只认版本，不再有提交单分支。
 *
 * <p>文件读取的三层防护（可读性 → 路径语法 → 白名单命中）都在读归档之前，
 * 字节一致性校验在返回任何内容之前；任一失败都不落字节、只落脱敏审计。
 */
class ReviewPluginDetailAppServiceTest {
    private static final Long VERSION_ID = 12L;
    private static final Long PLUGIN_ID = 14L;
    private static final Long NAMESPACE_ID = 13L;
    private static final Long REVIEW_ID = 91L;
    private static final String VERSION_KEY = "plugin/staging/12/package.tgz";
    private static final String PATH = "README.md";
    private static final byte[] ARCHIVE = "staged archive".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TEXT = "review text".getBytes(StandardCharsets.UTF_8);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private static final ArchiveLimits LIMITS = new ArchiveLimits(500, 10_000, 1000, 512, 100, 4096);
    private static final String ADMIN_ID = "admin";
    private static final Map<Long, NamespaceRole> ADMIN_ROLES = Map.of(NAMESPACE_ID, NamespaceRole.ADMIN);

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final SecurityAuditRepository audits = mock(SecurityAuditRepository.class);
    private final ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final ReviewPermissionChecker reviewPermissions = mock(ReviewPermissionChecker.class);
    private final RbacService rbac = mock(RbacService.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final com.scb.dshhub.domain.plugin.PluginFileRepository files =
            mock(com.scb.dshhub.domain.plugin.PluginFileRepository.class);
    private final PluginVersion version = mock(PluginVersion.class);
    private final Plugin plugin = mock(Plugin.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginArchiveReaderPort archive = mock(PluginArchiveReaderPort.class);
    private final PluginStoredFileReader storedFiles = mock(PluginStoredFileReader.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private ReviewPluginDetailAppService service;

    @BeforeEach
    void setUp() {
        var properties = new PluginStagedFileProperties(true, Duration.ofSeconds(5),
                Duration.ofSeconds(5), Duration.ofMinutes(5), 16);
        service = new ReviewPluginDetailAppService(versions, files, reviewTasks, plugins,
                namespaces, reviewPermissions, rbac, storage, archive, storedFiles,
                new PluginStagedFileIndexCache(properties, CLOCK), properties, LIMITS,
                audit, mapper,
                requestIds, meters, CLOCK, mock(SecurityAuditRepository.class),
                mock(com.scb.dshhub.domain.plugin.index.PluginIconStorePort.class),
                new com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder("https://hub.example", "/"));
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getVersion()).thenReturn("1.0.0");
        when(version.getCreatedBy()).thenReturn("author");
        when(version.getTarballKey()).thenReturn(VERSION_KEY);
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(plugin.getPackageName()).thenReturn("@example/plugin");
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(new Namespace("team", "Team", "owner")));
        when(storage.exists(VERSION_KEY)).thenReturn(true);
        stage(ARCHIVE);
        var entry = new StagedFileEntry(PATH, TEXT.length, false, false);
        when(archive.readIndex(any(), eq(LIMITS))).thenReturn(new StagedFileListing(
                VERSION_ID, sha512(ARCHIVE), CLOCK.instant(), 1, TEXT.length, LIMITS, List.of(entry)));
        when(archive.readEntry(any(), eq(entry), eq(LIMITS)))
                .thenReturn(new StagedEntryBytes(PATH, TEXT, "text/plain", false));
        when(archive.detectBinary(any(), eq(PATH))).thenReturn(new BinaryVerdict(false, false, "text/plain"));
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    void assemblesPluginDetailsWithoutInliningScanEvidence() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        when(version.getSha512()).thenReturn(sha512(ARCHIVE));

        var namespace = new Namespace("team", "Team", "owner");
        var platformRoles = Set.of("SKILL_ADMIN");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("reviewer")).thenReturn(platformRoles);
        when(reviewPermissions.canViewReview(task, "reviewer", namespace.getType(), Map.of(), platformRoles))
                .thenReturn(true);

        var detail = service.getReviewPluginDetail(REVIEW_ID, "reviewer", null);

        assertThat(detail.plugin().packageName()).isEqualTo("@example/plugin");
        assertThat(detail.version()).isEqualTo("1.0.0");
        assertThat(detail.versionId()).isEqualTo(VERSION_ID);
        // 扫描证据只有审计接口一个出口；普通版本审核不带任何扫描字段。
        assertThat(detail.visibilityChange()).isNull();
        // 内容段与技能侧同一组字段：展示三段带来源，版本信息里没有产物指纹这一格。
        assertThat(detail.presentation()).isNotNull();
        assertThat(detail.comparison()).isNull();
        verifyNoInteractions(storage, archive);
    }

    @Test
    void derivesOverviewSourceFromPortalThenPackageThenReadme() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(reviewPermissions.canViewReview(eq(task), eq("reviewer"), eq(namespace.getType()), any(), any()))
                .thenReturn(true);

        // 门户覆盖 → WEB：审核员据此判断这条概述是发布页填的，不是包里带的。
        when(version.getParsedMetadataJson()).thenReturn(PluginMetadataJson.toJson(
                new PluginMetadata("@example/plugin", "summary", "1.0.0", "# Readme", Map.of())
                        .withPresentation("portal summary", "# Portal overview", null)));
        var portal = service.getReviewPluginDetail(REVIEW_ID, "reviewer", null);
        assertThat(portal.presentation().overviewSource()).isEqualTo("WEB");
        assertThat(portal.presentation().overview()).isEqualTo("# Portal overview");
        assertThat(portal.presentation().summary()).isEqualTo("portal summary");

        // 包内 dsh.overview → PACKAGE。
        when(version.getParsedMetadataJson()).thenReturn(PluginMetadataJson.toJson(
                new PluginMetadata("@example/plugin", "summary", "1.0.0", "# Readme",
                        Map.of("dsh", Map.of("overview", "# Package overview")))));
        var packaged = service.getReviewPluginDetail(REVIEW_ID, "reviewer", null);
        assertThat(packaged.presentation().overviewSource()).isEqualTo("PACKAGE");
        assertThat(packaged.presentation().overview()).isEqualTo("# Package overview");

        // 只有 README 正文 → README，概述就是正文。
        when(version.getParsedMetadataJson()).thenReturn(PluginMetadataJson.toJson(
                new PluginMetadata("@example/plugin", "summary", "1.0.0", "# Readme", Map.of())));
        var readme = service.getReviewPluginDetail(REVIEW_ID, "reviewer", null);
        assertThat(readme.presentation().overviewSource()).isEqualTo("README");
        assertThat(readme.presentation().overview()).isEqualTo("# Readme");
    }

    @Test
    void comparesPresentationAndFilesAgainstTheLatestPublishedVersion() {
        long baselineId = 43L;
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.VERSION_UPDATE);
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(reviewPermissions.canViewReview(eq(task), eq("reviewer"), eq(namespace.getType()), any(), any()))
                .thenReturn(true);
        when(version.getParsedMetadataJson()).thenReturn(PluginMetadataJson.toJson(
                new PluginMetadata("@example/plugin", "new summary", "1.0.0", "# New readme", Map.of())));
        var baseline = mock(PluginVersion.class);
        when(baseline.getVersion()).thenReturn("0.9.0");
        when(baseline.getFileCount()).thenReturn(2);
        when(baseline.getTotalSize()).thenReturn(15L);
        when(baseline.getChangelog()).thenReturn("previous release");
        when(version.getFileCount()).thenReturn(7);
        when(version.getTotalSize()).thenReturn(2048L);
        when(version.getChangelog()).thenReturn("adds added.txt");
        when(baseline.getParsedMetadataJson()).thenReturn(PluginMetadataJson.toJson(
                new PluginMetadata("@example/plugin", "old summary", "0.9.0", "# Old readme", Map.of())));
        when(plugin.getLatestVersionId()).thenReturn(baselineId);
        when(versions.findById(baselineId)).thenReturn(Optional.of(baseline));
        when(files.findByVersionId(baselineId)).thenReturn(List.of(
                new PluginFile(baselineId, "package.json", 10L, "application/json", "sha-old", "k1"),
                new PluginFile(baselineId, "gone.txt", 5L, "text/plain", "sha-gone", "k2")));
        when(files.findByVersionId(VERSION_ID)).thenReturn(List.of(
                new PluginFile(VERSION_ID, "package.json", 12L, "application/json", "sha-new", "k3"),
                new PluginFile(VERSION_ID, "added.txt", 8L, "text/plain", "sha-added", "k4")));

        var detail = service.getReviewPluginDetail(REVIEW_ID, "reviewer", null);

        assertThat(detail.comparison()).isNotNull();
        assertThat(detail.comparison().baseVersion()).isEqualTo("0.9.0");
        assertThat(detail.comparison().baseline().summary()).isEqualTo("old summary");
        assertThat(detail.comparison().current().summary()).isEqualTo("new summary");
        // 文件级增删改按路径对齐，内容用 sha256 判定。
        assertThat(detail.comparison().files())
                .extracting(ReviewSkillDetailResponse.FileChange::path, ReviewSkillDetailResponse.FileChange::changeType)
                .containsExactly(
                        tuple("added.txt", "ADDED"),
                        tuple("gone.txt", "REMOVED"),
                        tuple("package.json", "MODIFIED"));
        // 版本事实随对照一起给出：两侧条目数 / 体积，外加本次提交填的变更说明。
        assertThat(detail.comparison().baselineStats())
                .isEqualTo(new ReviewSkillDetailResponse.VersionStats(2, 15L, "previous release"));
        assertThat(detail.comparison().currentStats())
                .isEqualTo(new ReviewSkillDetailResponse.VersionStats(7, 2048L, "adds added.txt"));
    }

    @Test
    void pluginDetailChecksViewAccessBeforeReadingEvidence() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("outsider")).thenReturn(Set.of());

        assertThrows(DomainForbiddenException.class,
                () -> service.getReviewPluginDetail(REVIEW_ID, "outsider", Map.of()));
        verifyNoInteractions(plugins, audits);
    }

    @Test
    void pluginDetailReturnsNotFoundForOtherReviewSubjects() {
        var task = ReviewTask.forSuiteVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author");
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("author")).thenReturn(Set.of());
        when(reviewPermissions.canViewReview(task, "author", namespace.getType(), Map.of(), Set.of()))
                .thenReturn(true);

        assertThrows(DomainNotFoundException.class,
                () -> service.getReviewPluginDetail(REVIEW_ID, "author", Map.of()));
        verifyNoInteractions(plugins, audits);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void deniesUnauthorizedAndUnavailableRequestsBeforeReadingTheArchive(Operation operation) {
        assertStatus(401, () -> call(operation, null, Map.of()));
        assertStatus(403, () -> call(operation, "member", Map.of(NAMESPACE_ID, NamespaceRole.MEMBER)));
        assertStatus(403, () -> call(operation, "outsider", Map.of()));
        // 无审核任务、非作者、非空间管理员：读不到别人的版本。
        verifyNoInteractions(archive);

        when(version.getTarballKey()).thenReturn(null);
        assertStatus(410, () -> call(operation, ADMIN_ID, ADMIN_ROLES));
        when(version.getTarballKey()).thenReturn(VERSION_KEY);
        when(storage.exists(VERSION_KEY)).thenReturn(false);
        assertStatus(410, () -> call(operation, ADMIN_ID, ADMIN_ROLES));
        verifyNoInteractions(archive);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void aMissingVersionIsFourOhFourWithoutTouchingStorage(Operation operation) {
        when(versions.findById(VERSION_ID)).thenReturn(Optional.empty());

        assertStatus(404, () -> call(operation, ADMIN_ID, ADMIN_ROLES));
        verifyNoInteractions(storage, archive);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void theAuthorCanBrowseTheirOwnStagedPackage(Operation operation) {
        call(operation, "author", Map.of());

        verify(storage).exists(VERSION_KEY);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void aReviewerReachesThePackageOnlyThroughTheReviewTask(Operation operation) {
        String reviewerId = "platform-admin";
        Map<Long, NamespaceRole> reviewerRoles = Map.of();
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        when(reviewTasks.findBySubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
                ReviewSubjectType.PLUGIN_VERSION, PLUGIN_ID, "1.0.0")).thenReturn(List.of(task));

        assertStatus(403, () -> call(operation, reviewerId, reviewerRoles));
        verifyNoInteractions(archive, storage);

        var namespace = new Namespace("team", "Team", "owner");
        var platformRoles = Set.of("SKILL_ADMIN");
        when(rbac.getUserRoleCodes(reviewerId)).thenReturn(platformRoles);
        when(reviewPermissions.canViewReview(task, reviewerId, namespace.getType(),
                reviewerRoles, platformRoles)).thenReturn(true);

        call(operation, reviewerId, reviewerRoles);
        verify(storage).exists(VERSION_KEY);
    }

    @Test
    void changedStoredBytesAreRejectedBeforeReadingAnyText() {
        when(storage.getObject(VERSION_KEY)).thenAnswer(invocation -> new ByteArrayInputStream(new byte[] {1, 2, 3}));

        var failure = assertThrows(LocalizedDomainException.class, () -> call(Operation.TEXT, ADMIN_ID, ADMIN_ROLES));

        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH");
        assertThat(failure.statusCode()).isEqualTo(409);
        verifyNoInteractions(archive);
        assertThat(meters.find("dshhub.plugin.staged_file").tag("result", "mismatch").counter().count()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void recordsSuccessfulReadsOrFailsClosedWhenAuditCannotBeWritten(Operation operation) throws Exception {
        call(operation, ADMIN_ID, ADMIN_ROLES);
        var detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(eq("admin"), eq(operation.versionAction), eq("PLUGIN_VERSION"),
                eq(VERSION_ID), nullable(String.class), nullable(String.class), nullable(String.class),
                detail.capture());
        var payload = mapper.readTree(detail.getValue());
        assertThat(payload.path("versionId").asLong()).isEqualTo(VERSION_ID);
        if (operation != Operation.LIST) {
            assertThat(payload.path("path").asText()).isEqualTo(PATH);
        }
        assertThat(payload.path("result").asText()).isNotBlank();

        when(audit.record(eq("admin"), eq(operation.versionAction), eq("PLUGIN_VERSION"),
                eq(VERSION_ID), nullable(String.class), nullable(String.class), nullable(String.class), any()))
                .thenThrow(new IllegalStateException("audit store unavailable"));
        assertStatus(503, () -> call(operation, ADMIN_ID, ADMIN_ROLES));
    }

    @Test
    void versionFileReadsUseVersionSnapshotAndAuditTheVersionTarget() throws Exception {
        StagedFileListing listing = service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES, null);
        assertThat(listing.entries()).extracting(StagedFileEntry::path).containsExactly(PATH);
        assertThat(service.readVersionText(VERSION_ID, PATH, ADMIN_ID, ADMIN_ROLES, null).bytes()).isEqualTo(TEXT);
        assertThat(service.openVersionDownload(VERSION_ID, PATH, ADMIN_ID, ADMIN_ROLES, null).bytes()).isEqualTo(TEXT);

        var auditDetail = ArgumentCaptor.forClass(String.class);
        verify(audit, times(3)).record(eq("admin"), any(), eq("PLUGIN_VERSION"), eq(VERSION_ID),
                nullable(String.class), nullable(String.class), nullable(String.class), auditDetail.capture());
        for (String serialized : auditDetail.getAllValues()) {
            assertThat(mapper.readTree(serialized).path("versionId").asLong()).isEqualTo(VERSION_ID);
        }
    }
    @Test
    void browsingPrefersStoredFileRowsOverTheTarball() {
        StagedFileListing stored = new StagedFileListing(VERSION_ID, null, CLOCK.instant(), 1,
                (long) TEXT.length, LIMITS, List.of(new StagedFileEntry(PATH, TEXT.length, false, false)));
        when(storedFiles.listing(version, LIMITS)).thenReturn(Optional.of(stored));
        when(storedFiles.read(eq(version), any(), eq(LIMITS)))
                .thenReturn(new StagedEntryBytes(PATH, TEXT, "text/plain; charset=utf-8", false));

        assertThat(service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES, null).entryCount()).isEqualTo(1);
        assertThat(service.readVersionText(VERSION_ID, PATH, ADMIN_ID, ADMIN_ROLES, null).bytes())
                .isEqualTo(TEXT);

        // 有逐文件行时不再取整包：没有临时文件，也不解 tarball。
        verify(storage, never()).getObject(anyString());
        verifyNoInteractions(archive);
    }

    @Test
    void versionFileAccessRejectsAPlainNamespaceMemberBeforeStorage() {
        Map<Long, NamespaceRole> memberRoles = Map.of(NAMESPACE_ID, NamespaceRole.MEMBER);

        assertStatus(403, () -> service.listVersion(VERSION_ID, "member", memberRoles, null));

        verifyNoInteractions(storage, archive);
        verify(audit).record(eq("member"), eq(AuditAction.PLUGIN_VERSION_FILES_VIEWED),
                eq("PLUGIN_VERSION"), eq(VERSION_ID), nullable(String.class),
                nullable(String.class), nullable(String.class), any());
    }

    @Test
    void concurrentRequestsShareIndexAndChangedShaRequiresAnotherRead() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<StagedFileListing> request = () -> service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES, null);
            for (var result : executor.invokeAll(Collections.nCopies(10, request))) {
                assertThat(result.get().entries()).extracting(StagedFileEntry::path).containsExactly(PATH);
            }
        }
        service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES, null);
        verify(archive, times(1)).readIndex(any(), eq(LIMITS));

        stage("new staged archive".getBytes(StandardCharsets.UTF_8));
        service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES, null);
        verify(archive, times(2)).readIndex(any(), eq(LIMITS));
    }

    private void stage(byte[] bytes) {
        when(version.getSha512()).thenReturn(sha512(bytes));
        when(storage.getObject(VERSION_KEY)).thenAnswer(invocation -> new ByteArrayInputStream(bytes));
    }

    private static String sha512(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void assertStatus(int status, Runnable operation) {
        assertThat(assertThrows(LocalizedDomainException.class, operation::run).statusCode()).isEqualTo(status);
    }

    private void call(Operation operation, String userId, Map<Long, NamespaceRole> roles) {
        switch (operation) {
            case LIST -> service.listVersion(VERSION_ID, userId, roles, null);
            case TEXT -> service.readVersionText(VERSION_ID, PATH, userId, roles, null);
            case DOWNLOAD -> service.openVersionDownload(VERSION_ID, PATH, userId, roles, null);
        }
    }

    enum Operation {
        LIST(AuditAction.PLUGIN_VERSION_FILES_VIEWED),
        TEXT(AuditAction.PLUGIN_VERSION_FILE_VIEWED),
        DOWNLOAD(AuditAction.PLUGIN_VERSION_FILE_DOWNLOADED);

        private final AuditAction versionAction;

        Operation(AuditAction versionAction) {
            this.versionAction = versionAction;
        }
    }
}
