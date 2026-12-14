package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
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
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.review.TeamAutoPublicationPolicy;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.PluginVisibilityQueryRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 受理：把一次解析结果变成一个版本，并同步写入制品。
 *
 * <p>平台已停用服务端构建，受理只剩一条路径：上传的字节就是最终分发的东西。
 * 因此这里钉住的是「一次写入 + 待审 / 直发 / 扫描的正常次序」，以及
 * <b>不该再出现</b>的构建痕迹（构建任务行、{@code source_payload.build}）。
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

    private final PluginVersionAcceptService service = new PluginVersionAcceptService(plugins, versions,
            governance, visibilityRequests, reviewTasks, avatarUploads, artifactWriter, auditLogService,
            requestIdAccessor, new ObjectMapper(), securityScanService, versionState,
            teamAutoPublicationPolicy, events);

    private final Namespace namespace = mock(Namespace.class);

    /**
     * {@code versions.save} 的最后一次入参。
     *
     * <p>单测没有 JPA，受理与状态推进本来靠「同一个托管实例」串联；把实体记下来，
     * 才能让代发 / 扫描的桩像真实代码那样改到同一个对象上。
     */
    private PluginVersion lastSaved;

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
        // 实体 id 由 JPA 在 flush 时生成，单测里没有容器，只能自己补上。
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion version = invocation.getArgument(0);
            if (version.getId() == null) {
                ReflectionTestUtils.setField(version, "id", VERSION_ID);
            }
            lastSaved = version;
            return version;
        });
        when(versionState.freezeMetadataSnapshot(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        // 两个重载（技能侧 / 插件侧）在裸 any() 下无法消歧，这里按插件侧的参数类型打桩。
        when(teamAutoPublicationPolicy.grantForSubmission(any(Namespace.class), any(Plugin.class),
                anyBoolean(), any(PluginVisibility.class), anyString(), anyBoolean()))
                .thenReturn(Optional.empty());
        when(artifactWriter.write(any(), any(), any())).thenReturn(
                new PluginVersionArtifactWriter.Written("plugin-packages/11/package.tgz", "sha512-artifact",
                        2048L, 2, 9L));
    }

    @Test
    @DisplayName("已构建产物：写整包与逐文件，照旧开审并触发扫描，不留构建痕迹")
    void packageSubmissionWritesTheArtifactAndOpensReview() {
        PluginSubmitAccepted accepted = service.accept(prepared(), command(),
                namespace, PluginVisibility.PUBLIC, ACTOR, false, null, null);

        // 回执回传版本行的状态，不是常量：这里扫描被桩住，行停在 PENDING_REVIEW；
        // 真实运行时 triggerScan 会 beginScan 把它推进到 SCANNING，回执跟着走。
        assertThat(accepted.status()).isEqualTo(PluginVersionStatus.PENDING_REVIEW.name());
        assertThat(accepted.versionId()).isEqualTo(VERSION_ID);
        assertThat(accepted.pollAfterMs()).isEqualTo(PluginSubmitAccepted.DEFAULT_POLL_AFTER_MS);

        // 一次写入：整包 + 逐文件都来自这一份字节。
        verify(artifactWriter).write(eq(VERSION_ID), any(), any());
        verify(artifactWriter, never()).writeSource(any(), any());
        verify(artifactWriter, never()).writeSourceTarball(any(), any());

        verify(versionState).openReviewIfNeeded(eq(VERSION_ID), eq(NAMESPACE_ID), eq(null), eq(true));
        verify(versionState, never()).releaseDirectlyAtAcceptance(any());
        verify(securityScanService).triggerScan(eq(VERSION_ID), eq("plugin-packages/11/package.tgz"),
                eq(ACTOR), anyMap());

        PluginVersion accepted11 = capturedVersion();
        assertThat(accepted11.getStatus()).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        assertThat(accepted11.getTarballKey()).isEqualTo("plugin-packages/11/package.tgz");
        assertThat(accepted11.getSha512()).isEqualTo("sha512-artifact");
        // 服务端构建已停用：source_payload 里不该再出现 build 记录。
        assertThat(PluginSubmitPayload.build(accepted11.getSourcePayload())).isEmpty();
    }

    @Test
    @DisplayName("直发：受理时即上架，扫描作为上架后的审计")
    void directPublishReleasesAtAcceptance() {
        // 直发走代发时版本行被推到 PUBLISHING：回执必须回这个真实状态，
        // 曾经写死 DRAFT，导致直发成功也显示「本次版本为草稿」。
        doAnswer(invocation -> {
            lastSaved.queueInternalPublication();
            return null;
        }).when(versionState).releaseDirectlyAtAcceptance(VERSION_ID);

        PluginSubmitAccepted accepted = service.accept(prepared(), command(),
                namespace, PluginVisibility.PUBLIC, ACTOR, true, null, null);

        assertThat(accepted.versionId()).isEqualTo(VERSION_ID);
        assertThat(accepted.status()).isEqualTo(PluginVersionStatus.PUBLISHING.name());
        verify(versionState).releaseDirectlyAtAcceptance(VERSION_ID);
        verify(versionState, never()).openReviewIfNeeded(any(), any(), any(), any(Boolean.class));
    }

    @Test
    @DisplayName("冻结的元数据快照保留包内简介与清单：上架写回的 summary 才有来源")
    void frozenMetadataSnapshotKeepsPackagePresentation() {
        // 回归点：快照曾以「空壳元数据」打底，description / frontmatter 全部丢失，
        // 上架时 applyListedPresentation 只能把 plugin.summary 写成 null，
        // 于是「我的插件」列表的简介恒为空（技能侧读整份解析结果，不会这样）。
        String manifest = "{\"name\":\"dsh-plugin-demo\",\"version\":\"1.0.0\","
                + "\"description\":\"一句话简介\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"},\"overview\":\"包内概览\"}}";

        service.accept(prepared(manifest), command(),
                namespace, PluginVisibility.PUBLIC, ACTOR, false, null, null);

        ArgumentCaptor<String> snapshot = ArgumentCaptor.forClass(String.class);
        verify(versionState).freezeMetadataSnapshot(any(), snapshot.capture());
        PluginMetadata frozen = PluginMetadataJson.fromJson(snapshot.getValue());
        assertThat(frozen).isNotNull();
        assertThat(frozen.description()).isEqualTo("一句话简介");
        // 与技能侧 shortDescription() 同一条回落链：覆盖值优先，其次包内 description。
        assertThat(frozen.shortDescription()).isEqualTo("一句话简介");
        // 审核详情与详情概览都从这份快照读包内概览，清单丢了它们也一起变空。
        assertThat(frozen.packageOverview()).isEqualTo("包内概览");
    }

    /** 受理链路的最后一次落库视图：对象键与状态都以它为准。 */
    private PluginVersion capturedVersion() {
        ArgumentCaptor<PluginVersion> captor = ArgumentCaptor.forClass(PluginVersion.class);
        verify(versions, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    private PluginPublishCommand command() {
        return new PluginPublishCommand("team", "zip", "demo.zip", new byte[]{1, 2, 3}, null,
                "PUBLIC", List.of(), null, null, null, PluginPublishCommand.AvatarAction.KEEP, null);
    }

    /** 一份已构建的包：清单声明的入口就在包内，也没有 lockfile。 */
    private PluginPackageIntakeService.Prepared prepared() {
        // dsh.bundle 是清单合法性的一部分（解析器在解析阶段就要求），缺了拿不到 Prepared。
        String manifest = "{\"name\":\"dsh-plugin-demo\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"main\":\"lib/index.js\",\"bundle\":{\"patch\":\"./cordis.patch.yml\"}},"
                + "\"scripts\":{\"build\":\"bun build\"}}";
        return prepared(manifest);
    }

    /** 同一份包，换成给定清单：用来验证清单里的展示字段有没有被冻结进快照。 */
    private PluginPackageIntakeService.Prepared prepared(String manifest) {
        byte[] manifestBytes = manifest.getBytes(StandardCharsets.UTF_8);
        List<PackageEntry> entries = List.of(entry("package.json", manifestBytes),
                entry("lib/index.js", new byte[]{2}));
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
