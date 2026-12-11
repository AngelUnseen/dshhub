package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.archive.AssembledTarball;
import com.scb.dshhub.domain.plugin.archive.PluginPackageRebuildService;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 重新发布必须走版本运行时：建版本 → 按版本 ID 暂存 → 由版本扫描 worker 认领。
 *
 * <p>旧实现建一条提交单、按提交单 ID 暂存，而新的扫描 worker 只认 {@code plugin_version}
 * 的到期行，于是重新发布出来的包<b>永远不会被扫描</b>。这里把修复后的链路钉死：
 * <ol>
 *   <li>落库的是 {@code DRAFT} 版本，整包键是 {@code plugin-packages/{versionId}/package.tgz}；</li>
 *   <li>该版本能被版本扫描 worker 直接认领并走完扫描，最终登记代发任务——全程不出现提交单；</li>
 *   <li>模板字节不可用、来源不可代发、目标版本已存在等失败都在写库之前给出稳定错误码。</li>
 * </ol>
 */
class PluginRereleaseAppServiceTest {

    private static final long NAMESPACE_ID = 1L;
    private static final long PLUGIN_ID = 31L;
    private static final long SOURCE_VERSION_ID = 41L;
    private static final long NEW_VERSION_ID = 77L;
    private static final long REPORT_ID = 88L;
    private static final String SOURCE_KEY = "plugin-packages/41/package.tgz";
    private static final String REPACKED_SHA512 =
            "b1946ac92492d2347c6235b4d2611184a5f5a7c3e0f6a2f1c8d0d9a1b2c3d4e5"
                    + "f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5";
    private static final byte[] TEMPLATE_BYTES = "template-package-bytes".getBytes();
    private static final byte[] REPACKED_BYTES = "repacked-package-bytes".getBytes();

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T09:00:00Z"), ZoneOffset.UTC);
    private final AuditRequestContext auditContext = new AuditRequestContext("10.0.0.7", "JUnit");

    private PluginGovernanceService governance;
    private PluginVersionRepository versions;
    private ObjectStorageService storage;
    private PluginPackageRebuildService rebuildService;
    private AuditLogService auditLogService;
    private PluginFileRepository files;
    private PluginVersionArtifactWriter artifactWriter;
    private TarGzPackageReader tarGzPackageReader;
    private PluginVersion sourceVersion;
    private Plugin plugin;
    private PluginRereleaseAppService service;

    @BeforeEach
    void setUp() {
        governance = mock(PluginGovernanceService.class);
        versions = mock(PluginVersionRepository.class);
        storage = mock(ObjectStorageService.class);
        rebuildService = mock(PluginPackageRebuildService.class);
        auditLogService = mock(AuditLogService.class);
        files = mock(PluginFileRepository.class);
        artifactWriter = new PluginVersionArtifactWriter(storage, files);
        tarGzPackageReader = mock(TarGzPackageReader.class);
        when(tarGzPackageReader.read(any(java.nio.file.Path.class), any())).thenReturn(new PackageArchive(List.of(
                new PackageArchive.File("package.json", "{}".getBytes()))));

        // 受理事务里同一实体保存两次：第一次拿自增 ID，第二次带暂存键。
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion version = invocation.getArgument(0);
            if (version.getId() == null) {
                ReflectionTestUtils.setField(version, "id", NEW_VERSION_ID);
            }
            return version;
        });
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.1")).thenReturn(Optional.empty());
        when(storage.getObject(SOURCE_KEY)).thenAnswer(invocation -> new ByteArrayInputStream(TEMPLATE_BYTES));
        when(rebuildService.rebuildWithVersion(any(InputStream.class), eq("1.0.1"), any(ArchiveLimits.class),
                eq(PluginSourceType.NPM)))
                .thenReturn(new AssembledTarball(REPACKED_BYTES, REPACKED_SHA512, 3, 2048L));

        plugin = plugin();
        sourceVersion = publishedUploadVersion(SOURCE_VERSION_ID, "1.0.0");

        service = new PluginRereleaseAppService(governance, versions, storage, rebuildService,
                new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                        8L * 1024L * 1024L),
                artifactWriter, tarGzPackageReader,
                auditLogService, mock(RequestIdAccessor.class));
    }

    @Test
    @DisplayName("a rerelease creates a DRAFT version and stages it under the version id")
    void rereleaseCreatesADraftVersionStagedByVersionId() {
        PluginVersion rereleased = service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext);

        assertThat(rereleased.getId()).isEqualTo(NEW_VERSION_ID);
        assertThat(rereleased.getStatus()).isEqualTo(PluginVersionStatus.DRAFT);
        assertThat(rereleased.getVersion()).isEqualTo("1.0.1");
        assertThat(rereleased.getPluginId()).isEqualTo(PLUGIN_ID);
        assertThat(rereleased.getCreatedBy()).isEqualTo("user-1");
        // 来源下拉取的是模板的提交来源：npm/git 不代发，上传型才代发。
        assertThat(rereleased.getSubmissionSource()).isEqualTo(PluginSubmitSource.ZIP);
        assertThat(rereleased.getSourceType()).isEqualTo(PluginSourceType.NPM);
        // 指纹由写出的字节重新算出，与装配结果同源但不由它转抄。
        assertThat(rereleased.getSha512())
                .isEqualTo(NpmTarballNormalizer.sha512Hex(REPACKED_BYTES));
        assertThat(rereleased.getTarballSizeBytes()).isEqualTo((long) REPACKED_BYTES.length);
        // 关键断言：键只来自新版本 ID，不能来自任何“提交单”标识。
        assertThat(rereleased.getTarballKey())
                .isEqualTo(PluginMarketContract.tarballObjectKey(NEW_VERSION_ID))
                .isEqualTo("plugin-packages/77/package.tgz");
        assertThat(rereleased.getFileCount()).isEqualTo(1);

        verify(storage).putObject(eq("plugin-packages/77/package.tgz"), any(InputStream.class),
                eq((long) REPACKED_BYTES.length), eq("application/gzip"));
        // 一次受理写 1 个整包 + N 个成员文件，与技能侧同形。
        verify(storage, org.mockito.Mockito.times(2)).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    @DisplayName("a rerelease inherits the source changelog, like the skill-side promotion")
    void rereleaseInheritsTheSourceChangelog() {
        sourceVersion.setChangelog("修复安装脚本\n- 兼容 dsh 1.2");

        PluginVersion rereleased = service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext);

        assertThat(rereleased.getChangelog()).isEqualTo("修复安装脚本\n- 兼容 dsh 1.2");
    }

    @Test
    @DisplayName("the rereleased version is claimed by the version scan worker and queues the publication")
    void theRereleasedVersionWalksTheVersionRuntime() {
        PluginVersion rereleased = service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext);

        PluginPublicationTaskRepository publicationTasks = mock(PluginPublicationTaskRepository.class);
        PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
        PluginIndexStateRepository indexStates = mock(PluginIndexStateRepository.class);
        PluginRepository plugins = mock(PluginRepository.class);
        when(reports.save(any(PluginScanReport.class))).thenAnswer(invocation -> {
            PluginScanReport saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", REPORT_ID);
            return saved;
        });
        when(indexStates.findById((short) 1)).thenReturn(Optional.of(PluginIndexState.seeded()));
        when(versions.findDispatchableScans(any(Instant.class), eq(5))).thenReturn(List.of(rereleased));
        when(versions.findByIdForUpdate(NEW_VERSION_ID)).thenReturn(Optional.of(rereleased));
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));

        ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
        when(reviewTasks.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        PluginVersionStateService stateService = new PluginVersionStateService(plugins, versions,
                publicationTasks, reports, mock(PluginScanWaiverRepository.class), indexStates,
                mock(PluginIconStorePort.class), mock(PluginAvatarUploadService.class),
                auditLogService, mock(RequestIdAccessor.class),
                new PluginSubmitRetryPolicy(5), clock, reviewTasks,
                mock(org.springframework.context.ApplicationEventPublisher.class));

        // 与技能侧同构：公开版本本来要审核；这里用 SUPER_ADMIN 直发覆盖，
        // 以便验证「扫描 → 代发」这一段本身不被审核队列改变。
        rereleased.setAutoPublish(true);
        assertThat(stateService.claimVersionScanBatch("worker-1", 5)).containsExactly(rereleased);
        assertThat(rereleased.getStatus()).isEqualTo(PluginVersionStatus.SCANNING);
        assertThat(rereleased.getScanAttempt()).isEqualTo(1);

        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint-1", "skillguard", 2, 12L);
        stateService.completeVersionScan(NEW_VERSION_ID, 1,
                staged(rereleased), report, new PluginScanDecision().judge(report));

        // 直发入口：上传型来源进入 PUBLISHING 并登记持久化代发任务，全链路没有任何提交单参与。
        assertThat(rereleased.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(rereleased.getScanVerdict()).isEqualTo(PluginScanVerdict.CLEAR);
        verify(publicationTasks).save(org.mockito.ArgumentMatchers.argThat(
                task -> task.getPluginVersionId().equals(NEW_VERSION_ID)));
    }

    @Test
    @DisplayName("the audit trail targets the new version id, not the template version")
    void theAuditTargetsTheNewVersion() {
        service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext);

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(eq("user-1"), eq("RERELEASE_PLUGIN_VERSION"), eq("PLUGIN_VERSION"),
                eq(NEW_VERSION_ID), any(), eq("10.0.0.7"), eq("JUnit"), detail.capture());
        assertThat(detail.getValue())
                .contains("\"sourceVersion\":\"1.0.0\"")
                .contains("\"targetVersion\":\"1.0.1\"")
                .contains("\"sourceVersionId\":41");
    }

    @Test
    @DisplayName("a rolled-back rerelease deletes the staged object instead of leaking it")
    void aRolledBackRereleaseCleansTheStagedObject() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                    Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext);

            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);
            synchronizations.forEach(sync ->
                    sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(storage).deleteObject("plugin-packages/77/package.tgz");
    }

    @Test
    @DisplayName("a committed rerelease keeps the staged object")
    void aCommittedRereleaseKeepsTheStagedObject() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                    Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext);
            TransactionSynchronizationManager.getSynchronizations().forEach(sync ->
                    sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(storage, never()).deleteObject(anyString());
    }

    // ---- 拒绝路径：都在写库之前 ----

    @Test
    @DisplayName("a template version that is not PUBLISHED cannot be rereleased")
    void aDraftTemplateIsRejected() {
        PluginVersion draft = PluginVersion.newSubmission(PLUGIN_ID, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "user-1");
        ReflectionTestUtils.setField(draft, "id", SOURCE_VERSION_ID);

        assertThatThrownBy(() -> service.rerelease(plugin, draft, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.versionNotPublished");

        verify(versions, never()).save(any());
        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    @DisplayName("a source that is never published by us (npm/git) cannot be rereleased")
    void aSourceWithoutPublicationIsRejected() {
        PluginVersion npmSource = publishedVersion(SOURCE_VERSION_ID, "1.0.0", PluginSubmitSource.NPM);

        assertThatThrownBy(() -> service.rerelease(plugin, npmSource, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.rereleaseUnsupportedSource");

        verify(versions, never()).save(any());
    }

    @Test
    @DisplayName("an archived plugin has no new versions")
    void anArchivedPluginIsRejected() {
        plugin.archive("user-1");

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("PLUGIN_STATUS_CONFLICT");

        verify(versions, never()).save(any());
    }

    @Test
    @DisplayName("the target version must be new for this plugin")
    void anExistingTargetVersionIsRejected() {
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.1"))
                .thenReturn(Optional.of(publishedVersion(90L, "1.0.1", PluginSubmitSource.ZIP)));

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.versionExists");

        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    @DisplayName("reusing the template version number is rejected before the rebuild")
    void theSameVersionNumberIsRejected() {
        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.0", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.versionExists");

        verify(rebuildService, never()).rebuildWithVersion(any(InputStream.class), anyString(),
                any(ArchiveLimits.class), any(PluginSourceType.class));
    }

    @Test
    @DisplayName("a blank target version is a plain bad request")
    void aBlankTargetVersionIsRejected() {
        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "  ", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.badRequest");
    }

    @Test
    @DisplayName("a purged template package stops the rerelease with a conflict")
    void aPurgedTemplateIsAConflict() {
        sourceVersion.setTarballKey(null);
        sourceVersion.setTarballKey(null);

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), auditContext))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("plugin.error.stagedPackagePurged");

        verify(versions, never()).save(any());
    }

    @Test
    @DisplayName("an actor without lifecycle rights never reaches the storage")
    void aForbiddenActorIsRejectedByGovernance() {
        org.mockito.Mockito.doThrow(new com.scb.dshhub.domain.shared.exception.DomainForbiddenException(
                        "plugin.error.noPermission"))
                .when(governance).assertCanManageLifecycle(eq(plugin), eq("intruder"), any());

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "intruder",
                Map.of(NAMESPACE_ID, NamespaceRole.MEMBER), auditContext))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);

        verify(versions, never()).save(any());
        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    // ---- 夹具 ----

    private Plugin plugin() {
        Plugin row = new Plugin(NAMESPACE_ID, "dsh-plugin-demo", "dsh-plugin-demo", "author-1",
                PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(row, "id", PLUGIN_ID);
        return row;
    }

    /** 模板版本必须是上传型来源（需要内部代发），且已上架。 */
    private PluginVersion publishedUploadVersion(long id, String version) {
        PluginVersion row = publishedVersion(id, version, PluginSubmitSource.ZIP);
        row.setTarballKey("plugin-packages/" + id + "/package.tgz");
        return row;
    }

    private PluginVersion publishedVersion(long id, String version, PluginSubmitSource source) {
        PluginVersion row = PluginVersion.newSubmission(PLUGIN_ID, version, PluginSourceType.NPM,
                source, "author-1");
        ReflectionTestUtils.setField(row, "id", id);
        int attempt = row.beginScan();
        row.attachScanReport(REPORT_ID, PluginScanVerdict.CLEAR);
        row.finishScan(attempt, false);
        if (source.requiresPublication()) {
            row.queueInternalPublication();
        }
        row.markPublished(Instant.ofEpochSecond(1_700_000_000L));
        return row;
    }

    private StagedPackage staged(PluginVersion version) {
        return new StagedPackage(version.getId(), plugin.getPackageName(), version.getVersion(),
                PluginSourceType.NPM, version.getSubmissionSource(), null,
                version.getTarballKey(), version.getTarballSizeBytes(), version.getSha512(),
                null, null, "{\"name\":\"" + plugin.getPackageName() + "\"}", null, null, null);
    }

    private Namespace globalNamespace() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getType()).thenReturn(NamespaceType.GLOBAL);
        when(namespace.getStatus()).thenReturn(com.scb.dshhub.domain.namespace.NamespaceStatus.ACTIVE);
        when(namespace.getSlug()).thenReturn("me");
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        return namespace;
    }
}
