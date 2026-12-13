package com.scb.dshhub.task.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.config.PluginBuildProperties;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.build.PluginBuildException;
import com.scb.dshhub.domain.plugin.build.PluginBuildTask;
import com.scb.dshhub.domain.plugin.build.PluginBuilder;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 构建 worker 的失败分类与重入语义。
 *
 * <p>三条容易写错的：
 *
 * <ol>
 *   <li><b>可重试与终态的代价不对称</b>：把终态判成可重试，作者要多等两轮退避才看到同一结论；
 *       把可重试判成终态，一次网络抖动就让版本永久失败；</li>
 *   <li><b>重入只看产物在不在</b>：{@code tarball_key != null} 说明构建那一步已经完成，
 *       再调一次 builder 会重写产物字节、让已经落库的 sha512 失效；</li>
 *   <li><b>没有包名就不构建</b>：盖不出构建请求，也无法核对产物坐标，只能让作者重传。</li>
 * </ol>
 */
class PluginBuildWorkerTest {

    private static final long VERSION_ID = 41L;
    private static final String PACKAGE_NAME = "@scope/demo";
    private static final String VERSION = "1.2.3";

    private PluginVersionStateService state;
    private PluginBuilder builder;
    private ObjectStorageService objectStorage;
    private SecurityScanService securityScanService;
    private PluginBuildProperties properties;
    private PluginBuildWorker worker;

    @BeforeEach
    void setUp() throws Exception {
        state = mock(PluginVersionStateService.class);
        builder = mock(PluginBuilder.class);
        objectStorage = mock(ObjectStorageService.class);
        securityScanService = mock(SecurityScanService.class);

        properties = new PluginBuildProperties();
        properties.setMaxAttempts(3);
        properties.setRetryBackoff(Duration.ofSeconds(30));

        when(objectStorage.getObject(anyString()))
                .thenAnswer(invocation -> new ByteArrayInputStream(new byte[] {1, 2, 3}));

        worker = new PluginBuildWorker(state, builder, objectStorage,
                mock(TarGzPackageReader.class), mock(NpmTarballNormalizer.class),
                mock(PluginMetadataParser.class), mock(PluginPackageValidator.class),
                new ArchiveLimits(100, 1024L * 1024L, 1024L * 1024L, 512L * 1024L, 100, 1024L * 1024L),
                securityScanService, properties, true);
    }

    @Test
    void retryableFailureBelowTheLimitReschedulesInsteadOfFailing() {
        PluginVersion version = version(null);
        PluginBuildTask task = task(1);
        when(builder.build(any())).thenThrow(
                PluginBuildException.retryable("busy", "builder is busy; retry shortly", null));

        worker.build(task, version);

        verify(state).retryBuildTask(eq(VERSION_ID), anyString(), anyString(), any());
        // 版本仍在 BUILDING：界面显示「构建中」比「失败→构建中」反复闪要诚实。
        verify(state, never()).failBuildTask(anyLong(), anyString(), anyString());
    }

    @Test
    void retryableFailureAtTheLimitBecomesTerminal() {
        PluginVersion version = version(null);
        PluginBuildTask task = task(3);
        when(builder.build(any())).thenThrow(
                PluginBuildException.retryable("registry_unreachable", "the registry was unreachable", null));

        worker.build(task, version);

        // 认领者标识每次调用都带一个新的 UUID（同一进程的不同轮次也要能分辨），只能按形状匹配。
        verify(state).failBuildTask(eq(VERSION_ID), anyString(), eq("the registry was unreachable"));
        verify(state, never()).retryBuildTask(anyLong(), anyString(), anyString(), any());
    }

    @Test
    void terminalFailureIsNotRetried() {
        PluginVersion version = version(null);
        PluginBuildTask task = task(1);
        when(builder.build(any())).thenThrow(
                PluginBuildException.terminal("build_failed", "Plugin build failed: esbuild exited with code 1"));

        worker.build(task, version);

        verify(state).failBuildTask(eq(VERSION_ID), anyString(),
                eq("Plugin build failed: esbuild exited with code 1"));
        verify(state, never()).retryBuildTask(anyLong(), anyString(), anyString(), any());
        // 终态失败绝不走尾段：没有产物就没有可审核/可分发的东西，进了尾段只会把空版本推给审核员。
        verify(state, never()).applyBuildTail(anyLong());
    }

    @Test
    void unexpectedExceptionIsTreatedAsRetryable() {
        // 认领与构建之间的意外（例如状态服务抖动）不该直接判死一个版本。
        PluginVersion version = version(null);
        PluginBuildTask task = task(1);
        when(builder.build(any())).thenThrow(new IllegalStateException("boom"));

        worker.build(task, version);

        verify(state).retryBuildTask(eq(VERSION_ID), anyString(), anyString(), any());
        verify(state, never()).failBuildTask(anyLong(), anyString(), anyString());
    }

    @Test
    void reentryAfterTheArtifactExistsSkipsTheBuilderAndOnlyRunsTheTail() {
        // 可恢复点：产物已经在库里，重入只能重做尾段，否则会重写产物字节并让已落库的 sha512 失效。
        PluginVersion version = version("plugins/41/product.tgz");
        PluginVersion built = version("plugins/41/product.tgz");
        when(state.loadBuildVersion(VERSION_ID)).thenReturn(built);

        worker.build(task(2), version);

        verify(builder, never()).build(any());
        verify(state).applyBuildTail(VERSION_ID);
        verify(securityScanService).triggerScan(eq(VERSION_ID), eq("plugins/41/product.tgz"), any(), any());
        verify(state).completeBuildTask(eq(VERSION_ID), anyString(), any());
    }

    @Test
    void aSubmissionWithoutAPackageNameFailsInsteadOfBuildingSomethingElse() {
        PluginVersion version = version(null);
        // 构建分支把包名冻结在 source_payload.build 里；这里刻意抹掉，模拟迁移前的老载荷。
        version.setSourcePayload(Map.of(PluginSubmitPayload.BUILD, Map.of()));

        worker.build(task(1), version);

        assertThat(captorOfFailure()).contains("cannot be built").contains("Resubmit");
        verify(builder, never()).build(any());
    }

    @Test
    void anAlreadyBuiltArtifactIsNotRescannedWhenScanningIsOff() throws Exception {
        PluginVersion version = version("plugins/41/product.tgz");
        when(state.loadBuildVersion(VERSION_ID)).thenReturn(version);
        PluginBuildWorker noScan = new PluginBuildWorker(state, builder, objectStorage,
                mock(TarGzPackageReader.class), mock(NpmTarballNormalizer.class),
                mock(PluginMetadataParser.class), mock(PluginPackageValidator.class),
                new ArchiveLimits(100, 1024L * 1024L, 1024L * 1024L, 512L * 1024L, 100, 1024L * 1024L),
                securityScanService, properties, false);

        noScan.build(task(1), version);

        verify(securityScanService, never()).triggerScan(anyLong(), anyString(), anyString(), any());
        verify(state).applyBuildTail(VERSION_ID);
    }

    // ---- helpers ----

    private String captorOfFailure() {
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(state).failBuildTask(eq(VERSION_ID), anyString(), reason.capture());
        return reason.getValue();
    }

    private PluginBuildTask task(int attemptCount) {
        PluginBuildTask task = mock(PluginBuildTask.class);
        when(task.getPluginVersionId()).thenReturn(VERSION_ID);
        when(task.getAttemptCount()).thenReturn(attemptCount);
        return task;
    }

    private PluginVersion version(String tarballKey) {
        PluginVersion version = PluginVersion.newSubmission(31L, VERSION, PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "user-1");
        ReflectionTestUtils.setField(version, "id", VERSION_ID);
        version.setTarballKey(tarballKey);
        // 与受理一致：包名冻结在 source_payload.build 里（顶层那份是 npm 来源的历史位置）。
        Map<String, Object> build = new LinkedHashMap<>();
        build.put(PluginSubmitPayload.PACKAGE_NAME, PACKAGE_NAME);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(PluginSubmitPayload.BUILD, build);
        version.setSourcePayload(payload);
        return version;
    }
}
