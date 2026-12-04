package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.PluginSubmitStatus;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.source.TarballRef;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.env.Environment;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 回归保护 9：npm 冻结版本全链路复用。
 *
 * <p>「提交那一刻解析到的版本」必须一路用到底：受理冻结 → 物化下载 → 扫描 → 版本落库 → 上架。
 * 上游在提交之后又发了新版本（{@code latest} 从 1.0.0 推到 1.0.1）时，本链路必须<b>完全不受影响</b>：
 * 下载的 tarball、落库的版本号、tarball 的 sha512、上架记录都还是 1.0.0。
 *
 * <p>这条测试直接对应 design §4.2 的不变量与 {@link PluginSubmitPayload} 的注释：
 * 用户路径只调一次 {@code resolveLatest}，{@code resolveMetadata} 在用户路径<b>恒不被调用</b>。
 */
class PluginNpmFrozenVersionRegressionTest {

    private static final Instant FROZEN_AT = Instant.parse("2026-11-25T10:00:00Z");
    private static final long NAMESPACE_ID = 3L;
    private static final long SUBMISSION_ID = 11L;
    private static final long PLUGIN_ID = 21L;
    private static final long VERSION_ID = 31L;

    @TempDir
    Path tempDir;

    private final Clock clock = Clock.fixed(FROZEN_AT, ZoneOffset.UTC);
    private final ArchiveLimits limits =
            new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                    8L * 1024L * 1024L);

    private NpmRegistryPort npmRegistry;
    private PluginSubmitRepository submissions;
    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginIndexStateRepository indexStates;

    private PluginSubmitService submissionService;
    private PluginPackageMaterializer materializer;
    private PluginSubmitStateService stateService;
    private PluginSubmit persisted;

    @BeforeEach
    void setUp() {
        npmRegistry = Mockito.mock(NpmRegistryPort.class);
        submissions = Mockito.mock(PluginSubmitRepository.class);
        plugins = Mockito.mock(PluginRepository.class);
        versions = Mockito.mock(PluginVersionRepository.class);
        indexStates = Mockito.mock(PluginIndexStateRepository.class);
        ObjectStorageService objectStorage = Mockito.mock(ObjectStorageService.class);

        NamespaceRepository namespaces = Mockito.mock(NamespaceRepository.class);
        Namespace namespace = Mockito.mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        // T04：受理第一段会判提交能力，个人空间 + ACTIVE 才放行（团队空间还要看开关）。
        when(namespace.getType()).thenReturn(NamespaceType.GLOBAL);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-alpha")).thenReturn(Optional.of(namespace));

        submissionService = new PluginSubmitService(submissions, plugins, versions, namespaces,
                Mockito.mock(com.scb.dshhub.domain.namespace.NamespaceMemberService.class), npmRegistry, new SafeZipExtractor(), new NpmTarballNormalizer(),
                new PluginPackageInspector(), objectStorage, Mockito.mock(AuditLogService.class),
                Mockito.mock(RequestIdAccessor.class), limits,
                new PluginSubmitCapabilityConfig(true, false), clock);

        materializer = new PluginPackageMaterializer(npmRegistry, objectStorage,
                new TarGzPackageReader(), new PluginPackageInspector(), limits, "",
                tempDir.resolve("staging"));

        when(indexStates.findById((short) 1)).thenReturn(Optional.of(PluginIndexState.seeded()));

        Environment environment = Mockito.mock(Environment.class);
        when(environment.getProperty("dshhub.plugin.npm.registry-url", ""))
                .thenReturn("https://registry.internal");

        stateService = new PluginSubmitStateService(submissions, plugins, versions,
                Mockito.mock(PluginScanReportRepository.class),
                Mockito.mock(PluginScanWaiverRepository.class),
                indexStates, Mockito.mock(NamespaceRepository.class),
                Mockito.mock(NamespaceMemberRepository.class),
                Mockito.mock(PluginIconStorePort.class), new PluginScanDecision(),
                Mockito.mock(AuditLogService.class), Mockito.mock(RequestIdAccessor.class),
                new PluginSubmitRetryPolicy(5), environment, clock,
                Mockito.mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class),
                Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @Test
    @DisplayName("the whole chain stays on 1.0.0 even after upstream latest moves to 1.0.1")
    void frozenVersionSurvivesAnUpstreamRelease() throws IOException {
        when(npmRegistry.resolveLatest("demo")).thenReturn(metadata("1.0.0"));
        when(submissions.findActiveByPackageNameAndVersion(anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(submissions.save(any(PluginSubmit.class))).thenAnswer(invocation -> {
            PluginSubmit saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", SUBMISSION_ID);
            persisted = saved;
            return saved;
        });
        when(submissions.findById(SUBMISSION_ID))
                .thenAnswer(invocation -> Optional.ofNullable(persisted));

        PluginSubmitAccepted accepted = submissionService.accept(
                PluginSubmitCommand.json("team-alpha", "PUBLIC", "npm", Map.of("packageName", "demo")),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null);

        assertThat(accepted.submissionId()).isEqualTo(SUBMISSION_ID);
        assertThat(accepted.status()).isEqualTo(PluginSubmitStatus.RECEIVED.name());
        assertThat(accepted.pollAfterMs()).isPositive();
        verify(npmRegistry, times(1)).resolveLatest("demo");
        verify(npmRegistry, never()).resolveMetadata(anyString(), any());

        PluginSubmit submission = persisted;
        assertThat(PluginSubmitPayload.resolvedVersion(submission.getSourcePayload()))
                .contains("1.0.0");
        assertThat(PluginSubmitPayload.resolvedAt(submission.getSourcePayload())).contains(FROZEN_AT);
        assertThat(PluginSubmitPayload.visibility(submission.getSourcePayload()))
                .contains(PluginVisibility.PUBLIC);

        // 上游此刻发布了 1.0.1：任何"重新解析"的实现都会立刻拿到 1.0.1 并暴露出来。
        when(npmRegistry.resolveLatest("demo")).thenReturn(metadata("1.0.1"));

        byte[] tarball = npmTarball("demo", "1.0.0");
        when(npmRegistry.downloadTarball(eq("demo"), eq("1.0.0"), any(Path.class)))
                .thenAnswer(invocation -> {
                    Path target = invocation.getArgument(2);
                    Files.createDirectories(target.getParent());
                    Files.write(target, tarball);
                    return new TarballRef(target, tarball.length, NpmTarballNormalizer.sha512Hex(tarball));
                });

        StagedPackage staged = materializer.materialize(submission);

        assertThat(staged.version()).isEqualTo("1.0.0");
        assertThat(staged.packageName()).isEqualTo("demo");
        verify(npmRegistry, times(1)).downloadTarball(eq("demo"), eq("1.0.0"), any(Path.class));
        verify(npmRegistry, never()).downloadTarball(anyString(), eq("1.0.1"), any(Path.class));
        verify(npmRegistry, never()).resolveMetadata(anyString(), any());

        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint-1.0.0", "dsh-trust-check@0.2.1", 2, 15L);
        PluginScanDecision.ScanJudgement judgement = new PluginScanDecision().judge(report);
        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.CLEAR);

        // 状态机前置：worker 在物化后已经推进到 SCANNING。
        submission.toMaterializing();
        submission.toScanning();
        when(plugins.findActiveByPackageName("demo")).thenReturn(Optional.empty());
        when(plugins.save(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", PLUGIN_ID);
            return saved;
        });
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", VERSION_ID);
            return saved;
        });

        boolean listed = stateService.markScanPassed(SUBMISSION_ID, staged, 77L, judgement, false, false);

        assertThat(listed).isTrue();
        assertThat(submission.getStatus()).isEqualTo(PluginSubmitStatus.PUBLISHED);
        assertThat(submission.getPluginVersionId()).isEqualTo(VERSION_ID);

        ArgumentCaptor<PluginVersion> versionCaptor = ArgumentCaptor.forClass(PluginVersion.class);
        verify(versions, Mockito.atLeastOnce()).save(versionCaptor.capture());
        PluginVersion persistedVersion = versionCaptor.getValue();
        assertThat(persistedVersion.getVersion()).isEqualTo("1.0.0");
        assertThat(persistedVersion.getSha512()).isEqualTo(staged.sha512());
        assertThat(persistedVersion.getTarballKey()).isEqualTo(staged.stagedTarballKey());

        // 上架把索引标脏，且只发生了一次：索引条目与 tarball 都不会有第二次变化。
        assertThat(indexStates.findById((short) 1)).hasValueSatisfying(
                state -> assertThat(state.isDirty()).isTrue());
        verify(indexStates, times(1)).save(any(PluginIndexState.class));
        verify(npmRegistry, times(1)).resolveLatest("demo");
        verify(npmRegistry, never()).resolveMetadata(anyString(), any());
    }

    private NpmPackageMetadata metadata(String version) {
        return new NpmPackageMetadata("demo", version, Map.of("latest", version),
                "https://registry.internal/demo/-/demo-" + version + ".tgz", "sha1", Map.of(), List.of());
    }

    /** 规范化 npm tarball（{@code package/} 根）：与服务端生成物的形状一致。 */
    private static byte[] npmTarball(String name, String version) throws IOException {
        String manifest = "{\"name\":\"" + name + "\",\"version\":\"" + version + "\","
                + "\"dsh\":{\"bundle\":\"index.js\"}}";
        Map<String, String> entries = new java.util.LinkedHashMap<>();
        entries.put("package/package.json", manifest);
        entries.put("package/index.js", "module.exports = 1;\n");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(buffer);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                byte[] payload = entry.getValue().getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry tarEntry = new TarArchiveEntry(entry.getKey());
                tarEntry.setSize(payload.length);
                tarEntry.setMode(0644);
                tar.putArchiveEntry(tarEntry);
                tar.write(payload);
                tar.closeArchiveEntry();
            }
        }
        return buffer.toByteArray();
    }
}
