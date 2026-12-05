package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.dto.PluginVersionAction;
import com.scb.dshhub.dto.PluginVersionYankRequest;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PluginLifecycleAppServiceTest {
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final com.scb.dshhub.domain.plugin.PluginSubmitRepository submissions =
            mock(com.scb.dshhub.domain.plugin.PluginSubmitRepository.class);
    private final com.scb.dshhub.domain.review.ReviewTaskRepository reviewTasks =
            mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class);
    private final com.scb.dshhub.storage.ObjectStorageService objectStorage =
            mock(com.scb.dshhub.storage.ObjectStorageService.class);
    private final org.springframework.context.ApplicationEventPublisher events =
            mock(org.springframework.context.ApplicationEventPublisher.class);
    private final PluginLifecycleAppService service = new PluginLifecycleAppService(namespaces, plugins, versions,
            submissions, reports, mock(PluginScanWaiverRepository.class), reviewTasks,
            mock(NpmRegistryPort.class), index, audit, mock(RequestIdAccessor.class), objectStorage,
            new com.scb.dshhub.infra.plugin.archive.TarGzPackageReader(),
            new com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer(),
            new com.scb.dshhub.domain.plugin.validation.ArchiveLimits(2048, 200L * 1024L * 1024L,
                    50L * 1024L * 1024L, 4L * 1024L * 1024L, 200, 64L * 1024L * 1024L),
            events, new com.fasterxml.jackson.databind.ObjectMapper());
    /** 所有者：作者本人，空间普通成员但不是管理员（技能侧 owner 可归档，插件侧同口径）。 */
    private final String author = "author";
    private final Map<Long, NamespaceRole> authorRoles = Map.of(1L, NamespaceRole.MEMBER);
    /** 空间管理员：治理权限，但不是平台管理员（不能隐藏/恢复）。 */
    private final String admin = "admin";
    private final Map<Long, NamespaceRole> adminRoles = Map.of(1L, NamespaceRole.ADMIN);
    /** 平台管理员。 */
    private final String root = "root";
    private final Set<String> platformAdmin = Set.of("SUPER_ADMIN");
    /** 与插件无关的第三方。 */
    private final String outsider = "outsider";
    private final Map<Long, NamespaceRole> outsiderRoles = Map.of(9L, NamespaceRole.MEMBER);
    private final AuditRequestContext request = new AuditRequestContext("127.0.0.1", "test");
    private final Plugin plugin = new Plugin(1L, "demo", "dsh-plugin-demo", "author", PluginVisibility.PUBLIC);

    @BeforeEach
    void setUp() {
        Namespace namespace = new Namespace("team", "Team", "owner");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(plugin));
    }

    @Test
    void yankingTheLastVersionClearsThePointerWithoutTouchingContainerStatus() {
        PluginVersion previous = listed("1.0.0", 3L);
        PluginVersion latest = listed("2.0.0", 4L);
        plugin.pointToLatestVersion(latest.getId());
        when(versions.findPublishedByPluginIdIn(List.of(2L))).thenAnswer(invocation ->
                Stream.of(latest, previous).filter(PluginVersion::isIndexable).toList());

        assertThat(service.yankVersion("team", "demo", "2.0.0", yank("quality"), author, authorRoles, request)
                .noInstallableVersions()).isFalse();
        assertThat(plugin.getLatestVersionId()).isEqualTo(previous.getId());
        assertThat(plugin.isPublished()).isTrue();

        var result = service.yankVersion("team", "demo", "1.0.0", yank("quality"), author, authorRoles, request);
        // 撤空版本不再“改成 HIDDEN”，只是指针清空 + 不再对外上架。
        assertThat(result.status()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(result.noInstallableVersions()).isTrue();
        assertThat(plugin.getLatestVersionId()).isNull();
        assertThat(plugin.isPublished()).isFalse();

        // 单向：已撤下的版本再撤一次是冲突，只有显式 UNYANK 才走恢复分支。
        assertThatThrownBy(() ->
                service.yankVersion("team", "demo", "1.0.0", yank("again"), author, authorRoles, request))
                .isInstanceOf(PluginApiException.class);
        verify(index, times(2)).markDirty();
        verify(audit).record(eq("author"), eq("PLUGIN_VERSION_YANKED"), eq("PLUGIN_VERSION"), eq(3L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"reason\":\"quality\",\"noInstallableVersions\":true}"));
    }

    @Test
    void unyankRequiresAnAllowedScanReportAndKeepsThePointerOnTheRestoredVersion() {
        PluginVersion version = listed("1.0.0", 3L);
        version.yank("author");
        when(versions.findPublishedByPluginIdIn(List.of(2L))).thenAnswer(invocation ->
                Stream.of(version).filter(PluginVersion::isIndexable).toList());

        assertThatThrownBy(() ->
                service.yankVersion("team", "demo", "1.0.0", unyank("mistake"), author, authorRoles, request))
                .isInstanceOf(DomainConflictException.class);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.YANKED);
    }

    @Test
    void archiveAllowsOwnerAndSpaceAdminAndIsIdempotent() {
        plugin.pointToLatestVersion(3L);

        assertThatThrownBy(() ->
                service.archivePlugin("team", "demo", reason("retired package"), outsider, outsiderRoles, request))
                .isInstanceOf(PluginApiException.class);
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);

        // 所有者可归档：与技能侧 §6「归档 / 取消归档：owner 或 namespace ADMIN/OWNER」一致。
        var result = service.archivePlugin("team", "demo", reason("retired package"), author, authorRoles, request);
        assertThat(result.status()).isEqualTo(PluginStatus.ARCHIVED);
        assertThat(plugin.getUpdatedBy()).isEqualTo("author");
        // 归档不删指针，取消归档时无需重建。
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        assertThat(plugin.isPublished()).isFalse();

        service.archivePlugin("team", "demo", reason("retired package"), admin, adminRoles, request);
        verify(index, times(1)).markDirty();
        verify(audit).record(eq("author"), eq("PLUGIN_ARCHIVED"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), anyString());
    }

    @Test
    void unarchiveReturnsToActiveWithoutUnhiding() {
        service.archivePlugin("team", "demo", reason("retired package"), admin, adminRoles, request);
        plugin.hide("admin");

        var result = service.unarchivePlugin("team", "demo", reason("restored"), admin, adminRoles, request);

        assertThat(result.status()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.getUpdatedBy()).isEqualTo("admin");
        // 刻意不自动解除隐藏：误点取消归档不能直接把内容推回市场。
        assertThat(plugin.isHidden()).isTrue();
        assertThat(plugin.isPublished()).isFalse();
        verify(audit).record(eq("admin"), eq("PLUGIN_UNARCHIVED"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"reason\":\"restored\",\"hidden\":true}"));
    }

    @Test
    void hideIsPlatformGovernanceAndDoesNotTouchContainerStatusOrPointer() {
        plugin.pointToLatestVersion(3L);

        assertThatThrownBy(() -> service.hidePlugin("team", "demo", "policy", author, Set.of(), request))
                .isInstanceOf(PluginApiException.class);
        assertThatThrownBy(() -> service.hidePlugin("team", "demo", "policy", admin, Set.of(), request))
                .isInstanceOf(PluginApiException.class);
        assertThat(plugin.isHidden()).isFalse();

        service.hidePlugin("team", "demo", "policy", root, platformAdmin, request);
        assertThat(plugin.isHidden()).isTrue();
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.getHiddenBy()).isEqualTo("root");
        assertThat(plugin.getHiddenAt()).isNotNull();
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        assertThat(plugin.isPublished()).isFalse();
        verify(audit).record(eq("root"), eq("PLUGIN_HIDDEN"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), eq("{\"reason\":\"policy\"}"));
    }

    @Test
    void unhideOnlyClearsTheHiddenFlagWithoutRepointingOrRevalidatingScan() {
        plugin.hide("root");
        plugin.pointToLatestVersion(3L);

        var result = service.unhidePlugin("team", "demo", root, platformAdmin, request);

        assertThat(result.status()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.isHidden()).isFalse();
        assertThat(plugin.getHiddenAt()).isNull();
        assertThat(plugin.getHiddenBy()).isNull();
        // 恢复不是重新发布：不重算 latest 指针、不重校验扫描报告。
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        verifyNoInteractions(reports);
        verify(audit).record(eq("root"), eq("PLUGIN_RESTORED"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), nullable(String.class));
    }

    @Test
    void onlySuperAdminCanTransferOwnerAndCreatedByStaysIntact() {
        assertThatThrownBy(() ->
                service.transferOwner("team", "demo", "new-owner", admin, Set.of(), request))
                .isInstanceOf(PluginApiException.class);
        assertThatThrownBy(() ->
                service.transferOwner("team", "demo", "   ", root, platformAdmin, request))
                .isInstanceOf(DomainBadRequestException.class);

        service.transferOwner("team", "demo", "  new-owner  ", root, platformAdmin, request);
        assertThat(plugin.getOwnerId()).isEqualTo("new-owner");
        assertThat(plugin.getCreatedBy()).isEqualTo("author");
        verify(audit).record(eq("root"), eq("PLUGIN_OWNER_TRANSFERRED"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"previousOwnerId\":\"author\",\"ownerId\":\"new-owner\"}"));
    }

    @Test
    void governableVersionsRequireManagePermissionAndOnlyListPublishedOrYanked() {
        PluginVersion published = version("1.0.0", 3L);
        published.markPublished(3L);
        PluginVersion rejected = version("2.0.0", 4L);
        when(versions.findByPluginId(2L)).thenReturn(List.of(published, rejected));

        assertThatThrownBy(() -> service.governableVersions("team", "demo", outsider, outsiderRoles))
                .isInstanceOf(PluginApiException.class);
        assertThat(service.governableVersions("team", "demo", author, authorRoles))
                .extracting(PluginLifecycleAppService.PluginGovernableVersion::version)
                .containsExactly("1.0.0");
        verify(index, never()).markDirty();
    }

    @Test
    void namespaceWithAtPrefixResolvesLikeSkillSideAndMissingNamespaceIsBadRequest() {
        assertThat(service.archivePlugin("@team", "demo", null, author, authorRoles, request).status())
                .isEqualTo(PluginStatus.ARCHIVED);
        assertThatThrownBy(() -> service.archivePlugin("missing", "demo", null, author, authorRoles, request))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void deleteVersionOnlyAllowsUnpublishedVersionsAndDetachesReferences() {
        PluginVersion published = listed("1.0.0", 3L);
        PluginVersion rejected = version("2.0.0", 4L);
        rejected.markAwaitingReview();
        rejected.reject("PLUGIN_REVIEW_REJECTED");
        when(versions.findByPluginId(2L)).thenReturn(List.of(published, rejected));

        assertThatThrownBy(() -> service.deleteVersion("team", "demo", "1.0.0", author, authorRoles, request))
                .isInstanceOf(DomainBadRequestException.class);

        when(versions.findByPluginIdAndVersion(2L, "2.0.0")).thenReturn(Optional.of(rejected));
        var result = service.deleteVersion("team", "demo", "2.0.0", author, authorRoles, request);

        assertThat(result.action()).isEqualTo("DELETE_VERSION");
        assertThat(result.versionId()).isEqualTo(4L);
        verify(submissions).detachVersion(4L);
        verify(reports).detachVersion(4L);
        verify(versions).delete(rejected);
    }

    @Test
    void deletingTheLastRemainingVersionIsRejected() {
        PluginVersion rejected = version("2.0.0", 4L);
        rejected.markAwaitingReview();
        rejected.reject("PLUGIN_REVIEW_REJECTED");
        when(versions.findByPluginIdAndVersion(2L, "2.0.0")).thenReturn(Optional.of(rejected));
        when(versions.findByPluginId(2L)).thenReturn(List.of(rejected));

        assertThatThrownBy(() -> service.deleteVersion("team", "demo", "2.0.0", author, authorRoles, request))
                .isInstanceOf(DomainBadRequestException.class);
        verify(versions, never()).delete(rejected);
    }

    @Test
    void withdrawReviewReturnsTheVersionToScannedAndCancelsTheSubmission() {
        PluginVersion version = version("1.0.0", 3L);
        ReflectionTestUtils.setField(version, "status", PluginVersionStatus.PENDING_REVIEW);
        com.scb.dshhub.domain.plugin.PluginSubmit submission = submission("1.0.0", "PENDING_REVIEW");
        com.scb.dshhub.domain.review.ReviewTask task = com.scb.dshhub.domain.review.ReviewTask
                .forPluginVersion(3L, 2L, 1L, "1.0.0", "author");
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));
        when(reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                com.scb.dshhub.domain.review.ReviewSubjectType.PLUGIN_VERSION, 3L,
                com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING)).thenReturn(Optional.of(task));
        when(submissions.findByPluginVersionId(3L)).thenReturn(Optional.of(submission));

        var result = service.withdrawReview("team", "demo", "1.0.0", author, request);

        assertThat(result.action()).isEqualTo("WITHDRAW_REVIEW");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.SCAN_PASSED);
        assertThat(submission.getStatus()).isEqualTo(com.scb.dshhub.domain.plugin.PluginSubmitStatus.CANCELED);
        verify(reviewTasks).delete(task);
    }

    @Test
    void withdrawReviewOnlyAllowsTheSubmitter() {
        PluginVersion version = version("1.0.0", 3L);
        ReflectionTestUtils.setField(version, "status", PluginVersionStatus.PENDING_REVIEW);
        com.scb.dshhub.domain.review.ReviewTask task = com.scb.dshhub.domain.review.ReviewTask
                .forPluginVersion(3L, 2L, 1L, "1.0.0", "someone-else");
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));
        when(reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                com.scb.dshhub.domain.review.ReviewSubjectType.PLUGIN_VERSION, 3L,
                com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> service.withdrawReview("team", "demo", "1.0.0", author, request))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);
        verify(reviewTasks, never()).delete(task);
    }

    @Test
    void submitForReviewReopensTheCanceledSubmissionAndCreatesATask() {
        PluginVersion version = version("1.0.0", 3L);
        com.scb.dshhub.domain.plugin.PluginSubmit submission = submission("1.0.0", "CANCELED");
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));
        when(submissions.findByPluginVersionId(3L)).thenReturn(Optional.of(submission));
        when(reviewTasks.save(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> invocation.getArgument(0));

        var result = service.submitForReview("team", "demo", "1.0.0", author, authorRoles, request);

        assertThat(result.action()).isEqualTo("SUBMIT_REVIEW");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        assertThat(submission.getStatus())
                .isEqualTo(com.scb.dshhub.domain.plugin.PluginSubmitStatus.PENDING_REVIEW);
        verify(events).publishEvent(org.mockito.ArgumentMatchers.any(PluginReviewSubmittedEvent.class));
    }

    @Test
    void confirmPublishRequiresAPrivatePluginAndQueuesTheUploadVersion() {
        plugin.setVisibility(PluginVisibility.PRIVATE);
        PluginVersion version = uploadVersion("1.0.0", 3L);
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));

        var result = service.confirmPublish("team", "demo", "1.0.0", author, authorRoles, request);

        assertThat(result.action()).isEqualTo("CONFIRM_PUBLISH");
        assertThat(version.getNextAttemptAt()).isNotNull();
        assertThat(version.getPublishAttempt()).isZero();

        plugin.setVisibility(PluginVisibility.PUBLIC);
        assertThatThrownBy(() -> service.confirmPublish("team", "demo", "1.0.0", author, authorRoles, request))
                .isInstanceOf(DomainBadRequestException.class);
    }

    private static PluginVersionYankRequest yank(String reason) {
        return new PluginVersionYankRequest(reason, PluginVersionAction.YANK);
    }

    private static PluginVersionYankRequest unyank(String reason) {
        return new PluginVersionYankRequest(reason, PluginVersionAction.UNYANK);
    }

    private static AdminPluginActionRequest reason(String reason) {
        return new AdminPluginActionRequest(reason);
    }

    private com.scb.dshhub.domain.plugin.PluginSubmit submission(String number, String status) {
        com.scb.dshhub.domain.plugin.PluginSubmit submission = new com.scb.dshhub.domain.plugin.PluginSubmit(
                1L, "author", PluginSubmitSource.NPM, "dsh-plugin-demo", number);
        ReflectionTestUtils.setField(submission, "status", status);
        return submission;
    }

    private PluginVersion uploadVersion(String number, long id) {
        PluginVersion version = new PluginVersion(2L, number, PluginSourceType.NPM, PluginSubmitSource.ZIP, "author");
        ReflectionTestUtils.setField(version, "id", id);
        return version;
    }

    private PluginVersion listed(String number, long id) {
        PluginVersion version = version(number, id);
        version.attachScanReport(id + 10, PluginScanVerdict.CLEAR);
        version.markPublished(id);
        when(versions.findByPluginIdAndVersion(2L, number)).thenReturn(Optional.of(version));
        return version;
    }

    private PluginVersion version(String number, long id) {
        PluginVersion version = new PluginVersion(2L, number, PluginSourceType.NPM, PluginSubmitSource.NPM, "author");
        ReflectionTestUtils.setField(version, "id", id);
        return version;
    }
}
