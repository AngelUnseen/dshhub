package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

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
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.AdminPluginActionRequest;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PluginLifecycleAppServiceTest {
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
    private final PluginScanWaiverRepository waivers = mock(PluginScanWaiverRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final com.scb.dshhub.domain.review.ReviewTaskRepository reviewTasks =
            mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class);
    private final com.scb.dshhub.storage.ObjectStorageService objectStorage =
            mock(com.scb.dshhub.storage.ObjectStorageService.class);
    private final com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository publicationTasks =
            mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class);
    private final org.springframework.context.ApplicationEventPublisher events =
            mock(org.springframework.context.ApplicationEventPublisher.class);
    private final RequestIdAccessor requestId = mock(RequestIdAccessor.class);
    private final com.scb.dshhub.domain.plugin.service.PluginGovernanceService governance =
            new com.scb.dshhub.domain.plugin.service.PluginGovernanceService(plugins, versions,
                    mock(com.scb.dshhub.domain.plugin.PluginFileRepository.class), publicationTasks,
                    reports, waivers, reviewTasks, audit, events, objectStorage);
    private final PluginRereleaseAppService rerelease = new PluginRereleaseAppService(governance, versions,
            objectStorage,
            new com.scb.dshhub.domain.plugin.archive.PluginPackageRebuildService(
                    new com.scb.dshhub.infra.plugin.archive.CommonsCompressTarballAssembler(
                            new com.scb.dshhub.infra.plugin.archive.TarGzPackageReader(),
                            new com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer())),
            new com.scb.dshhub.domain.plugin.validation.ArchiveLimits(2048, 200L * 1024L * 1024L,
                    50L * 1024L * 1024L, 4L * 1024L * 1024L, 200, 64L * 1024L * 1024L),
            mock(PluginVersionArtifactWriter.class),
            new com.scb.dshhub.infra.plugin.archive.TarGzPackageReader(),
            audit, requestId);
    private final PluginLifecycleAppService service = new PluginLifecycleAppService(namespaces, plugins, versions,
            governance, rerelease, index, requestId);
    /** 所有者：作者本人，空间普通成员但不是管理员（技能侧 owner 可归档，插件侧同口径）。 */
    private final String author = "author";
    private final Map<Long, NamespaceRole> authorRoles = Map.of(1L, NamespaceRole.MEMBER);
    /** 空间管理员：治理权限，但不是平台管理员（不能隐藏/恢复）。 */
    private final String admin = "admin";
    private final Map<Long, NamespaceRole> adminRoles = Map.of(1L, NamespaceRole.ADMIN);
    /** 平台管理员。 */
    private final String root = "root";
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
        when(plugins.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(Optional.of(plugin));
        when(plugins.findById(2L)).thenReturn(Optional.of(plugin));
    }

    @Test
    void yankingTheLastVersionClearsThePointerWithoutTouchingContainerStatus() {
        PluginVersion previous = listed("1.0.0", 3L);
        PluginVersion latest = listed("2.0.0", 4L);
        plugin.pointToLatestVersion(latest.getId());
        when(versions.findPublishedByPluginIdIn(List.of(2L))).thenAnswer(invocation ->
                Stream.of(latest, previous).filter(PluginVersion::isIndexable).toList());

        var first = service.yankVersion("team", "demo", "2.0.0", reason("quality"), author, authorRoles, request);
        assertThat(first.action()).isEqualTo("YANK");
        assertThat(first.status()).isEqualTo(PluginVersionStatus.YANKED.name());
        assertThat(plugin.getLatestVersionId()).isEqualTo(previous.getId());
        assertThat(plugin.isPublished()).isTrue();

        var result = service.yankVersion("team", "demo", "1.0.0", reason("quality"), author, authorRoles, request);
        // 撤空版本不再“改成 HIDDEN”，只是指针清空 + 不再对外上架。
        assertThat(result.status()).isEqualTo(PluginVersionStatus.YANKED.name());
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.getLatestVersionId()).isNull();
        assertThat(plugin.isPublished()).isFalse();

        // 单向：已撤下的版本再撤一次是冲突，没有恢复分发的反向动作。
        assertThatThrownBy(() ->
                service.yankVersion("team", "demo", "1.0.0", reason("again"), author, authorRoles, request))
                .isInstanceOf(LocalizedDomainException.class);
        verify(index, times(2)).rebuild();
        verify(audit).record(eq("author"), eq("YANK_PLUGIN_VERSION"), eq("PLUGIN_VERSION"), eq(3L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"reason\":\"quality\",\"noInstallableVersions\":true}"));
    }

    @Test
    void adminYankByIdLocksTheVersionRebuildsTheIndexAndBypassesOwnerPolicy() {
        PluginVersion previous = listed("1.0.0", 3L);
        PluginVersion latest = listed("2.0.0", 4L);
        plugin.pointToLatestVersion(latest.getId());
        when(versions.findByIdForUpdate(4L)).thenReturn(Optional.of(latest));
        when(versions.findPublishedByPluginIdIn(List.of(2L))).thenReturn(List.of(previous));
        when(requestId.current()).thenReturn("req-1");

        // 平台治理入口不看空间角色：outsider 在 domain 也不会被拦（闸门只在 @PreAuthorize）。
        PluginVersion result = service.yankVersionById(4L, "quality", outsider, request);

        assertThat(result.getStatus()).isEqualTo(PluginVersionStatus.YANKED);
        assertThat(plugin.getLatestVersionId()).isEqualTo(previous.getId());
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);
        verify(versions).findByIdForUpdate(4L);
        verify(index).rebuild();
        verify(audit).record(eq("outsider"), eq("YANK_PLUGIN_VERSION"), eq("PLUGIN_VERSION"), eq(4L),
                eq("req-1"), eq("127.0.0.1"), eq("test"),
                eq("{\"reason\":\"quality\",\"noInstallableVersions\":false}"));
    }

    @Test
    void archiveAllowsOwnerAndSpaceAdminAndIsIdempotent() {
        plugin.pointToLatestVersion(3L);

        assertThatThrownBy(() ->
                service.archivePlugin("team", "demo", reason("retired package"), outsider, outsiderRoles, request))
                .isInstanceOf(LocalizedDomainException.class);
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);

        // 所有者可归档：与技能侧 §6「归档 / 取消归档：owner 或 namespace ADMIN/OWNER」一致。
        var result = service.archivePlugin("team", "demo", reason("retired package"), author, authorRoles, request);
        assertThat(result.action()).isEqualTo("ARCHIVE");
        assertThat(result.status()).isEqualTo(PluginStatus.ARCHIVED.name());
        assertThat(plugin.getUpdatedBy()).isEqualTo("author");
        // 归档不删指针，取消归档时无需重建。
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        assertThat(plugin.isPublished()).isFalse();

        service.archivePlugin("team", "demo", reason("retired package"), admin, adminRoles, request);
        verify(index, times(1)).rebuild();
        verify(audit).record(eq("author"), eq("ARCHIVE_PLUGIN"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), anyString());
    }

    @Test
    void unarchiveReturnsToActiveWithoutUnhidingAndTakesNoReason() {
        service.archivePlugin("team", "demo", reason("retired package"), admin, adminRoles, request);
        plugin.hide("admin");

        var result = service.unarchivePlugin("team", "demo", admin, adminRoles, request);

        assertThat(result.action()).isEqualTo("UNARCHIVE");
        assertThat(result.status()).isEqualTo(PluginStatus.ACTIVE.name());
        assertThat(plugin.getUpdatedBy()).isEqualTo("admin");
        // 刻意不自动解除隐藏：误点取消归档不能直接把内容推回市场。
        assertThat(plugin.isHidden()).isTrue();
        assertThat(plugin.isPublished()).isFalse();
        verify(audit).record(eq("admin"), eq("UNARCHIVE_PLUGIN"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), eq("{\"hidden\":true}"));
    }

    @Test
    void hideIsPlatformGovernanceAndDoesNotTouchContainerStatusOrPointer() {
        plugin.pointToLatestVersion(3L);

        // 角色闸门只在 AdminPluginController 的 @PreAuthorize 上（与技能侧同口径），本层不再断言。
        var result = service.hidePlugin(2L, "policy", root, request);
        assertThat(result.getId()).isEqualTo(2L);
        assertThat(plugin.isHidden()).isTrue();
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.getHiddenBy()).isEqualTo("root");
        assertThat(plugin.getHiddenAt()).isNotNull();
        // 与技能侧一致：隐藏记录最后操作人。
        assertThat(plugin.getUpdatedBy()).isEqualTo("root");
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        assertThat(plugin.isPublished()).isFalse();
        verify(index).rebuild();
        verify(audit).record(eq("root"), eq("HIDE_PLUGIN"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), eq("{\"reason\":\"policy\"}"));

        assertThatThrownBy(() -> service.hidePlugin(99L, "policy", root, request))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainNotFoundException.class);
    }

    @Test
    void unhideOnlyClearsTheHiddenFlagWithoutRepointingOrRevalidatingScan() {
        plugin.hide("previous-admin");
        plugin.pointToLatestVersion(3L);

        var result = service.unhidePlugin(2L, root, request);

        assertThat(result.getId()).isEqualTo(2L);
        assertThat(result.getStatus()).isEqualTo(PluginStatus.ACTIVE);
        assertThat(plugin.isHidden()).isFalse();
        assertThat(plugin.getHiddenAt()).isNull();
        assertThat(plugin.getHiddenBy()).isNull();
        assertThat(plugin.getUpdatedBy()).isEqualTo("root");
        // 恢复不是重新发布：不重算 latest 指针、不重校验扫描报告。
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        verifyNoInteractions(reports);
        verify(audit).record(eq("root"), eq("UNHIDE_PLUGIN"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), nullable(String.class));
    }

    @Test
    void namespaceWithAtPrefixResolvesLikeSkillSideAndMissingNamespaceIsBadRequest() {
        assertThat(service.archivePlugin("@team", "demo", null, author, authorRoles, request).status())
                .isEqualTo(PluginStatus.ARCHIVED.name());
        when(namespaces.findBySlug("missing")).thenReturn(Optional.empty());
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
    void withdrawReviewReturnsTheVersionToUploaded() {
        PluginVersion version = version("1.0.0", 3L);
        ReflectionTestUtils.setField(version, "status", PluginVersionStatus.PENDING_REVIEW);
        com.scb.dshhub.domain.review.ReviewTask task = com.scb.dshhub.domain.review.ReviewTask
                .forPluginVersion(3L, 2L, 1L, "1.0.0", "author");
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));
        when(reviewTasks.findBySubjectTypeAndSubjectVersionIdAndStatus(
                com.scb.dshhub.domain.review.ReviewSubjectType.PLUGIN_VERSION, 3L,
                com.scb.dshhub.domain.review.ReviewTaskStatus.PENDING)).thenReturn(Optional.of(task));

        var result = service.withdrawReview("team", "demo", "1.0.0", author, request);

        assertThat(result.action()).isEqualTo("WITHDRAW_REVIEW");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.UPLOADED);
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
                .isInstanceOf(DomainForbiddenException.class);
        verify(reviewTasks, never()).delete(task);
    }

    @Test
    void submitForReviewUsesTheUploadedVersionAndCreatesATask() {
        PluginVersion version = version("1.0.0", 3L);
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));
        when(reviewTasks.save(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> invocation.getArgument(0));

        var result = service.submitForReview("team", "demo", "1.0.0", "PUBLIC", author, authorRoles,
                java.util.Set.of(), request);

        assertThat(result.action()).isEqualTo("SUBMIT_REVIEW");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        verify(events).publishEvent(org.mockito.ArgumentMatchers.any(com.scb.dshhub.domain.event.PluginReviewSubmittedEvent.class));
    }

    @Test
    void confirmPublishRequiresAPrivatePluginAndQueuesTheUploadVersion() {
        plugin.setVisibility(PluginVisibility.PRIVATE);
        PluginVersion version = uploadVersion("1.0.0", 3L);
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));

        var result = service.confirmPublish("team", "demo", "1.0.0", author, authorRoles,
                java.util.Set.of(), null, request);

        assertThat(result.action()).isEqualTo("CONFIRM_PUBLISH");
        assertThat(version.getNextAttemptAt()).isNotNull();
        assertThat(version.getPublishAttempt()).isZero();

        plugin.setVisibility(PluginVisibility.PUBLIC);
        assertThatThrownBy(() -> service.confirmPublish("team", "demo", "1.0.0", author, authorRoles,
                java.util.Set.of(), null, request))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void confirmPublishOnPrivateNpmListsImmediatelyWithoutPublicationTask() {
        plugin.setVisibility(PluginVisibility.PRIVATE);
        PluginVersion version = version("1.0.0", 3L);
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));

        var result = service.confirmPublish("team", "demo", "1.0.0", author, authorRoles,
                java.util.Set.of(), null, request);

        assertThat(result.status()).isEqualTo(PluginVersionStatus.PUBLISHED.name());
        assertThat(version.getPublishedAt()).isNotNull();
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        verify(publicationTasks, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void submitForReviewPersistsTheRequestedVisibilityOnTheVersion() {
        PluginVersion version = version("1.0.0", 3L);
        when(versions.findByPluginIdAndVersion(2L, "1.0.0")).thenReturn(Optional.of(version));
        when(reviewTasks.save(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.submitForReview("team", "demo", "1.0.0", "NAMESPACE_ONLY", author, authorRoles,
                java.util.Set.of(), request);

        assertThat(version.getRequestedVisibility()).isEqualTo(PluginVisibility.NAMESPACE_ONLY);
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
    }

    private static AdminPluginActionRequest reason(String reason) {
        return new AdminPluginActionRequest(reason);
    }

    private PluginVersion uploadVersion(String number, long id) {
        PluginVersion version = PluginVersion.newSubmission(2L, number, PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "author");
        ReflectionTestUtils.setField(version, "id", id);
        int attempt = version.beginScan();
        version.attachScanReport(id + 10, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
        return version;
    }

    private PluginVersion listed(String number, long id) {
        PluginVersion version = version(number, id);
        version.attachScanReport(id + 10, PluginScanVerdict.CLEAR);
        version.markPublished(Instant.ofEpochMilli(id));
        when(versions.findByPluginIdAndVersion(2L, number)).thenReturn(Optional.of(version));
        return version;
    }

    private PluginVersion version(String number, long id) {
        PluginVersion version = PluginVersion.newSubmission(2L, number, PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author");
        ReflectionTestUtils.setField(version, "id", id);
        int attempt = version.beginScan();
        version.attachScanReport(id + 10, PluginScanVerdict.CLEAR);
        version.finishScan(attempt, false);
        return version;
    }
}
