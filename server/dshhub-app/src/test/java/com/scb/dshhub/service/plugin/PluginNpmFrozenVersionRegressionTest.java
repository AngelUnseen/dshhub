package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceMemberService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginIndexState;
import com.scb.dshhub.domain.plugin.index.PluginIndexStateRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanDecision;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.scan.TrustCheckReport;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 回归保护 9：npm 冻结版本全链路复用。
 *
 * <p>「提交那一刻解析到的版本」必须一路用到底：预检冻结字节 → 受理暂存 → 扫描读同一份字节
 * → 版本落库 → 上架。上游在提交之后又发了新版本（{@code latest} 从 1.0.0 推到 1.0.1）时，
 * 本链路必须<b>完全不受影响</b>：暂存的 tarball、落库的版本号、sha512 与上架记录都还是 1.0.0。
 *
 * <p>用户路径只调一次 {@code resolveLatest}（在预检里），{@code resolveMetadata}
 * 在受理与扫描路径<b>恒不被调用</b>。
 */
class PluginNpmFrozenVersionRegressionTest {

    private static final Instant FROZEN_AT = Instant.parse("2026-11-25T10:00:00Z");
    private static final long NAMESPACE_ID = 3L;
    private static final long PLUGIN_ID = 21L;
    private static final long VERSION_ID = 31L;
    private static final long REPORT_ID = 77L;

    private final Clock clock = Clock.fixed(FROZEN_AT, ZoneOffset.UTC);
    private final ArchiveLimits limits =
            new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                    8L * 1024L * 1024L);

    private NpmRegistryPort npmRegistry;
    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginIndexStateRepository indexStates;
    private PluginScanReportRepository reports;
    private ObjectStorageService objectStorage;
    private PluginNpmPreflight preflight;

    private PluginSubmitService submissionService;
    private PluginVersionStateService stateService;
    private final AtomicReference<PluginVersion> acceptedVersion = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        npmRegistry = mock(NpmRegistryPort.class);
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        indexStates = mock(PluginIndexStateRepository.class);
        reports = mock(PluginScanReportRepository.class);
        objectStorage = mock(ObjectStorageService.class);
        preflight = mock(PluginNpmPreflight.class);

        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        // T04：受理第一段会判提交能力，平台空间 + ACTIVE 才放行（团队空间还要看开关）。
        when(namespace.getType()).thenReturn(NamespaceType.GLOBAL);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        when(namespaces.findBySlug("team-alpha")).thenReturn(Optional.of(namespace));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));

        submissionService = new PluginSubmitService(plugins, versions, namespaces,
                mock(NamespaceMemberService.class), npmRegistry, new SafeZipExtractor(),
                new NpmTarballNormalizer(), new PluginMetadataParser(), objectStorage,
                mock(AuditLogService.class), mock(RequestIdAccessor.class), limits,
                new PluginSubmitCapabilityConfig(true, false), GitSourceConfig.disabled(),
                mock(PluginGitPreflight.class), preflight, clock);

        when(indexStates.findById((short) 1)).thenReturn(Optional.of(PluginIndexState.seeded()));
        when(reports.save(any())).thenAnswer(invocation -> {
            var saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", REPORT_ID);
            return saved;
        });

        stateService = new PluginVersionStateService(plugins, versions,
                mock(PluginPublicationTaskRepository.class), reports,
                mock(PluginScanWaiverRepository.class), indexStates, namespaces,
                mock(NamespaceMemberRepository.class), mock(PluginIconStorePort.class),
                mock(AuditLogService.class), mock(RequestIdAccessor.class),
                new PluginSubmitRetryPolicy(5), clock, mock(ReviewTaskRepository.class),
                mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @Test
    @DisplayName("the whole chain stays on 1.0.0 even after upstream latest moves to 1.0.1")
    void frozenVersionSurvivesAnUpstreamRelease() throws IOException {
        byte[] tarball = npmTarball("demo", "1.0.0");
        String sha512 = NpmTarballNormalizer.sha512Hex(tarball);
        when(preflight.inspect("demo", FROZEN_AT))
                .thenReturn(new PluginNpmPreflight.Result("demo", "1.0.0", FROZEN_AT, tarball, sha512));

        var acceptedPlugin = new AtomicReference<Plugin>();
        when(plugins.findLockedActiveByPackageName("demo"))
                .thenAnswer(invocation -> Optional.ofNullable(acceptedPlugin.get()));
        when(plugins.save(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", PLUGIN_ID);
            acceptedPlugin.set(saved);
            return saved;
        });
        when(plugins.findLockedById(PLUGIN_ID))
                .thenAnswer(invocation -> Optional.ofNullable(acceptedPlugin.get()));
        when(versions.findByPluginIdAndVersion(anyLong(), anyString())).thenReturn(Optional.empty());
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", VERSION_ID);
            acceptedVersion.set(saved);
            return saved;
        });
        when(versions.findById(VERSION_ID)).thenAnswer(invocation -> Optional.of(acceptedVersion.get()));
        when(versions.findByIdForUpdate(VERSION_ID))
                .thenAnswer(invocation -> Optional.of(acceptedVersion.get()));

        var command = PluginSubmitCommand.json("team-alpha", "PUBLIC", "npm", Map.of("packageName", "demo"));
        var prepared = submissionService.prepare(command, "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER));
        PluginSubmitAccepted accepted = submissionService.accept(prepared, "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null);

        assertThat(accepted.versionId()).isEqualTo(VERSION_ID);
        assertThat(accepted.status()).isEqualTo(PluginVersionStatus.DRAFT.name());
        assertThat(accepted.pollAfterMs()).isPositive();
        // 冻结发生在受理之前：版本行与暂存对象都已经是 1.0.0 的那份字节。
        PluginVersion version = acceptedVersion.get();
        assertThat(version.getVersion()).isEqualTo("1.0.0");
        assertThat(version.getSha512()).isEqualTo(sha512);
        assertThat(version.getStagedTarballKey()).isEqualTo("plugin/staging/31/package.tgz");
        assertThat(PluginSubmitPayload.resolvedVersion(version.getSourcePayload())).contains("1.0.0");
        assertThat(PluginSubmitPayload.resolvedAt(version.getSourcePayload())).contains(FROZEN_AT);
        assertThat(PluginSubmitPayload.visibility(version.getSourcePayload()))
                .contains(PluginVisibility.PUBLIC);
        verify(objectStorage).putObject(eq("plugin/staging/31/package.tgz"), any(), eq((long) tarball.length),
                eq("application/gzip"));
        verify(preflight, times(1)).inspect("demo", FROZEN_AT);
        verify(npmRegistry, never()).resolveMetadata(anyString(), any());

        // 上游此刻发布了 1.0.1：任何"重新解析"的实现都会立刻拿到 1.0.1 并暴露出来。
        when(npmRegistry.resolveLatest("demo")).thenReturn(metadata("1.0.1"));

        version.claimScan(FROZEN_AT, java.time.Duration.ofMinutes(5), "worker-1");
        StagedPackage staged = new StagedPackage(VERSION_ID, "demo", "1.0.0",
                com.scb.dshhub.domain.plugin.PluginSourceType.NPM,
                com.scb.dshhub.domain.plugin.submit.PluginSubmitSource.NPM, null,
                "plugin/staging/31/package.tgz", tarball.length, sha512, null, null,
                "{\"name\":\"demo\"}", null, null, null);
        TrustCheckReport report = TrustCheckReport.ok(null, List.of(), List.of(), Map.of(),
                "fingerprint-1.0.0", "dsh-trust-check@0.2.1", 2, 15L);
        PluginScanDecision.ScanJudgement judgement = new PluginScanDecision().judge(report);
        assertThat(judgement.outcome()).isEqualTo(PluginScanDecision.ScanOutcome.CLEAR);

        stateService.completeVersionScan(VERSION_ID, 1, staged, report, judgement);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(version.getVersion()).isEqualTo("1.0.0");
        assertThat(version.getSha512()).isEqualTo(staged.sha512());
        assertThat(version.getTarballKey()).isEqualTo(staged.stagedTarballKey());

        // 上架把索引标脏，且只发生了一次：索引条目与 tarball 都不会有第二次变化。
        assertThat(indexStates.findById((short) 1)).hasValueSatisfying(
                state -> assertThat(state.isDirty()).isTrue());
        verify(indexStates, times(1)).save(any(PluginIndexState.class));
        verify(reports, times(1)).save(any());
        verify(npmRegistry, never()).resolveLatest(anyString());
        verify(npmRegistry, never()).resolveMetadata(anyString(), any());
        verify(npmRegistry, never()).downloadTarball(anyString(), anyString(), any());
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
