package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.build.PackageManager;
import com.scb.dshhub.domain.plugin.build.PluginBuildDecision;
import com.scb.dshhub.domain.plugin.build.PluginBuildTask;
import com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.review.TeamAutoPublicationPolicy;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.PluginVisibilityQueryRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 受理分叉：{@code BUILD} 只写源码并排队构建，{@code NO_BUILD} 与改造前逐字节一致。
 *
 * <p>这两条分支的差别不只是「多一张任务行」，而是<b>受理之后谁来决定待审 / 直发 / 扫描</b>：
 * 构建路径把它们整体后移到 worker 的尾段，因此这里必须同时钉住「不该在这一刻发生的事」——
 * 不写产物整包、不触发扫描、不建审核任务、不直发。
 */
class PluginVersionAcceptServiceTest {

    private static final Long VERSION_ID = 11L;
    private static final Long PLUGIN_ID = 42L;
    private static final Long NAMESPACE_ID = 7L;
    private static final String ACTOR = "author";

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginGovernanceService governance = mock(PluginGovernanceService.class);
    private final PluginVisibilityQueryRepository visibilityRequests = mock(PluginVisibilityQueryRepository.class);
    private final ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
    private final PluginAvatarUploadService avatarUploads = mock(PluginAvatarUploadService.class);
    private final PluginVersionArtifactWriter artifactWriter = mock(PluginVersionArtifactWriter.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final RequestIdAccessor requestIdAccessor = mock(RequestIdAccessor.class);
    private final SecurityScanService securityScanService = mock(SecurityScanService.class);
    private final PluginVersionStateService versionState = mock(PluginVersionStateService.class);
    private final TeamAutoPublicationPolicy teamAutoPublicationPolicy = mock(TeamAutoPublicationPolicy.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PluginBuildTaskRepository buildTasks = mock(PluginBuildTaskRepository.class);

    private final PluginVersionAcceptService service = new PluginVersionAcceptService(plugins, versions,
            governance, visibilityRequests, reviewTasks, avatarUploads, artifactWriter, auditLogService,
            requestIdAccessor, new ObjectMapper(), securityScanService, versionState,
            teamAutoPublicationPolicy, events, buildTasks);

    private final Namespace namespace = mock(Namespace.class);

    @BeforeEach
    void setUp() {
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespace.getSlug()).thenReturn("team");

        Plugin existing = mock(Plugin.class);
        when(existing.getId()).thenReturn(PLUGIN_ID);
        when(existing.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(existing.getStatus()).thenReturn(PluginStatus.ACTIVE);
        when(plugins.findLockedActiveByPackageName("dsh-plugin-demo")).thenReturn(Optional.of(existing));
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(existing));

        when(visibilityRequests.pending(PLUGIN_ID)).thenReturn(Optional.empty());
        when(versions.findByPluginIdAndVersion(eq(PLUGIN_ID), any())).thenReturn(Optional.empty());
        when(versions.findByPluginIdAndStatus(eq(PLUGIN_ID), any())).thenReturn(List.of());
        // 实体 id 由 JPA 在 flush 时生成，单测里没有容器，只能自己补上；
        // 不补的话 versionId 一路是 null，对象键与任务行都核实不了。
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion version = invocation.getArgument(0);
            if (version.getId() == null) {
                ReflectionTestUtils.setField(version, "id", VERSION_ID);
            }
            return version;
        });
        // 快照冻结与状态推进都在同一层的其它服务里，这里只保证「拿回来的是同一个版本」。
        when(versionState.freezeMetadataSnapshot(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        // 两个重载（技能侧 / 插件侧）在裸 any() 下无法消歧，这里按插件侧的参数类型打桩。
        when(teamAutoPublicationPolicy.grantForSubmission(any(Namespace.class), any(Plugin.class),
                anyBoolean(), any(PluginVisibility.class), anyString(), anyBoolean()))
                .thenReturn(Optional.empty());
        when(artifactWriter.writeSource(any(), any())).thenReturn(
                new PluginVersionArtifactWriter.WrittenSource(312, 1024L, "sha256:source", "bun.lock", "deadbeef"));
        when(artifactWriter.write(any(), any(), any())).thenReturn(
                new PluginVersionArtifactWriter.Written("plugin-packages/11/package.tgz", "sha512-artifact",
                        2048L, 2, 9L));
    }

    @Test
    @DisplayName("源码树：版本停在 BUILDING，只写源码并把任务连同资格一起冻结")
    void buildableSubmissionWritesSourceAndQueuesABuild() {
        PluginSubmitAccepted accepted = service.accept(prepared(false), command(),
                namespace, PluginVisibility.PUBLIC, ACTOR, false, null, null, lockfileDecision());

        assertThat(accepted.status()).isEqualTo(PluginVersionStatus.BUILDING.name());
        assertThat(accepted.versionId()).isEqualTo(VERSION_ID);
        assertThat(accepted.pollAfterMs()).isEqualTo(PluginSubmitAccepted.BUILD_POLL_AFTER_MS);

        // 产物要等构建完成才存在：这一刻只有源码行与源码快照，且没有产物整包。
        verify(artifactWriter).writeSource(eq(VERSION_ID), any());
        verify(artifactWriter).writeSourceTarball(eq(VERSION_ID), any());
        verify(artifactWriter, never()).write(any(), any(), any());

        // 待审 / 直发 / 扫描整体后移到 worker 尾段：这里发生任何一件都是错的。
        verify(versionState, never()).openReviewIfNeeded(any(), any(), any(), any(Boolean.class));
        verify(versionState, never()).releaseDirectlyAtAcceptance(any());
        verify(securityScanService, never()).triggerScan(any(Long.class), anyString(), anyString(), anyMap());

        ArgumentCaptor<PluginBuildTask> task = ArgumentCaptor.forClass(PluginBuildTask.class);
        verify(buildTasks).save(task.capture());
        assertThat(task.getValue().getPluginVersionId()).isEqualTo(VERSION_ID);
        assertThat(task.getValue().getStatus()).isEqualTo(PluginBuildTask.PENDING);
        // 提交那一刻的提审权限被冻结：构建跑几分钟，之后再去查组织策略可能已经变了。
        assertThat(task.getValue().isMaySubmit()).isTrue();
        assertThat(task.getValue().getAutoPublicationGrant()).isNull();
        assertThat(task.getValue().getAttemptCount()).isZero();

        PluginVersion accepted11 = capturedVersion();
        assertThat(accepted11.getStatus()).isEqualTo(PluginVersionStatus.BUILDING);
        assertThat(accepted11.getTarballKey()).isNull();
        Map<String, Object> build = PluginSubmitPayload.build(accepted11.getSourcePayload());
        assertThat(build).containsEntry("mode", "server")
                .containsEntry(PluginSubmitPayload.PACKAGE_NAME, "dsh-plugin-demo")
                .containsEntry("reason", PluginBuildDecision.Reason.LOCKFILE_PRESENT.name())
                .containsEntry("packageManager", PackageManager.BUN.label())
                .containsEntry("lockfile", "bun.lock")
                .containsEntry("sourceFingerprint", "sha256:source")
                .containsEntry("sourceFileCount", 312)
                .containsEntry("lockfileSha256", "deadbeef")
                .containsEntry("attempt", 1);
        // 取证键位先占住：缺值表达的是「本次没取证」，不是「这个字段不存在」。
        assertThat(build).containsKey("builderImageDigest");

        verify(auditLogService).record(eq(ACTOR), eq("PLUGIN_BUILD_SCHEDULED"), eq("PLUGIN_VERSION"),
                eq(VERSION_ID), any(), any(), any(), any());
    }

    @Test
    @DisplayName("已构建产物：写整包与逐文件，照旧开审并触发扫描，不建构建任务")
    void packageSubmissionKeepsTheExistingPath() {
        PluginSubmitAccepted accepted = service.accept(prepared(true), command(),
                namespace, PluginVisibility.PUBLIC, ACTOR, false, null, null, entryPresentDecision());

        assertThat(accepted.status()).isEqualTo(PluginVersionStatus.DRAFT.name());
        assertThat(accepted.pollAfterMs()).isEqualTo(PluginSubmitAccepted.DEFAULT_POLL_AFTER_MS);

        verify(artifactWriter).write(eq(VERSION_ID), any(), any());
        verify(artifactWriter, never()).writeSource(any(), any());
        verify(artifactWriter, never()).writeSourceTarball(any(), any());
        verify(buildTasks, never()).save(any());

        verify(versionState).openReviewIfNeeded(eq(VERSION_ID), eq(NAMESPACE_ID), eq(null), eq(true));
        verify(versionState, never()).releaseDirectlyAtAcceptance(any());
        verify(securityScanService).triggerScan(eq(VERSION_ID), eq("plugin-packages/11/package.tgz"),
                eq(ACTOR), anyMap());

        PluginVersion accepted11 = capturedVersion();
        assertThat(accepted11.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        assertThat(accepted11.getTarballKey()).isEqualTo("plugin-packages/11/package.tgz");
        assertThat(accepted11.getSha512()).isEqualTo("sha512-artifact");
        // 非构建路径根本不写 build 记录：没有构建这回事，写一条空记录会让人以为构建跑过。
        assertThat(PluginSubmitPayload.build(accepted11.getSourcePayload())).isEmpty();
    }

    @Test
    @DisplayName("直发源码树：受理时不上架，也不在受理里触发扫描")
    void directPublishWaitsForTheBuild() {
        PluginSubmitAccepted accepted = service.accept(prepared(false), command(),
                namespace, PluginVisibility.PUBLIC, ACTOR, true, null, null, lockfileDecision());

        assertThat(accepted.status()).isEqualTo(PluginVersionStatus.BUILDING.name());
        verify(versionState, never()).releaseDirectlyAtAcceptance(any());
        verify(securityScanService, never()).triggerScan(any(Long.class), anyString(), anyString(), anyMap());
        // 直发不参与资格捕获，任务里不该凭空多出一个 grant。
        assertThat(capturedTask().getAutoPublicationGrant()).isNull();
    }

    /** 受理链路的最后一次落库视图：对象键与状态都以它为准。 */
    private PluginVersion capturedVersion() {
        ArgumentCaptor<PluginVersion> captor = ArgumentCaptor.forClass(PluginVersion.class);
        verify(versions, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    private PluginBuildTask capturedTask() {
        ArgumentCaptor<PluginBuildTask> captor = ArgumentCaptor.forClass(PluginBuildTask.class);
        verify(buildTasks).save(captor.capture());
        return captor.getValue();
    }

    private static PluginBuildDecision lockfileDecision() {
        return new PluginBuildDecision(PluginBuildDecision.Mode.BUILD,
                PluginBuildDecision.Reason.LOCKFILE_PRESENT, null, null, PackageManager.BUN, "bun.lock");
    }

    private static PluginBuildDecision entryPresentDecision() {
        return new PluginBuildDecision(PluginBuildDecision.Mode.NO_BUILD,
                PluginBuildDecision.Reason.ENTRY_PRESENT, null, null, null, null);
    }

    private PluginPublishCommand command() {
        return new PluginPublishCommand("team", "zip", "demo.zip", new byte[]{1, 2, 3}, null,
                "PUBLIC", List.of(), null, null, null, PluginPublishCommand.AvatarAction.KEEP, null);
    }

    /**
     * @param built 包内是否已含主入口（决定这份字节是产物还是源码树）
     */
    private PluginPackageIntakeService.Prepared prepared(boolean built) {
        // dsh.bundle 是清单合法性的一部分（解析器在解析阶段就要求），缺了拿不到 Prepared。
        String manifest = "{\"name\":\"dsh-plugin-demo\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"main\":\"lib/index.js\",\"bundle\":{\"patch\":\"./cordis.patch.yml\"}},"
                + "\"scripts\":{\"build\":\"bun build\"}}";
        byte[] manifestBytes = manifest.getBytes(StandardCharsets.UTF_8);
        List<PackageEntry> entries = built
                ? List.of(entry("package.json", manifestBytes), entry("lib/index.js", new byte[]{2}))
                : List.of(entry("package.json", manifestBytes), entry("bun.lock", new byte[]{3}),
                        entry("src/index.ts", new byte[]{4}));
        return new PluginPackageIntakeService.Prepared(PluginSubmitSource.ZIP, PluginSubmitSource.ZIP,
                "dsh-plugin-demo", "1.0.0", new byte[]{1, 2, 3}, "sha-submitted", entries,
                List.of(), null, null, null, null, null,
                new PluginPackageIntakeService.Presentation(null, null, null),
                new PluginMetadataParser().parse(manifestBytes));
    }

    private static PackageEntry entry(String path, byte[] bytes) {
        return new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path));
    }
}
