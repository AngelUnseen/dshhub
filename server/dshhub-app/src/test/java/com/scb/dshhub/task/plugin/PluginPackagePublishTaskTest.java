package com.scb.dshhub.task.plugin;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.source.NpmPackageMetadata;
import com.scb.dshhub.infra.plugin.npm.NpmRegistryHttpClient;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 内部代发的执行链（design §4.4 / §4.6）。
 *
 * <p>队列只认 {@code plugin_publication_task}（版本 ID 唯一），因此这里断言的是：
 * <ul>
 *   <li>认领到的任务按版本 ID 读出冻结的暂存包，发出去的字节就是被扫过的那一份；</li>
 *   <li>409 只有在 registry 完整性值与审批摘要一致时才收敛为上架，否则停机；</li>
 *   <li>外部发布成功而数据库更新失败时，任务保持已认领，不误报失败也不虚报上架。</li>
 * </ul>
 */
class PluginPackagePublishTaskTest {

    private static final long VERSION_ID = 77L;
    private static final long PLUGIN_ID = 1L;
    private static final int MAX_ATTEMPTS = 5;

    @TempDir
    Path workRoot;

    private PluginVersionStateService state;
    private PluginPackageMaterializer materializer;
    private NpmRegistryHttpClient npmRegistry;
    private Plugin plugin;
    private PluginPackagePublishTask worker;

    @BeforeEach
    void setUp() {
        state = mock(PluginVersionStateService.class);
        materializer = mock(PluginPackageMaterializer.class);
        npmRegistry = mock(NpmRegistryHttpClient.class);
        plugin = mock(Plugin.class);
        when(plugin.getPackageName()).thenReturn("demo");
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        worker = new PluginPackagePublishTask(state, materializer, npmRegistry,
                new PluginSubmitRetryPolicy(MAX_ATTEMPTS), 20);
    }

    @Test
    void claimedPublicationTaskCompletesAfterExternalPublish() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        claim(List.of(new com.scb.dshhub.domain.plugin.PluginPublicationTask(VERSION_ID, Instant.now())), version, staged);

        worker.dispatchPublicationTasks();

        verify(npmRegistry).publish(staged.tarballPath(), "demo", "1.0.0");
        verify(state).completePublicationTask(eq(VERSION_ID), anyString(), eq(staged));
        verify(state, never()).failPublicationTask(anyLong(), anyString(), anyString());
        verify(state, never()).retryPublicationTask(anyLong(), anyString(), anyString(), any());
        verify(materializer).cleanup(staged.tarballPath().getParent());
    }

    @Test
    @DisplayName("external publish succeeded but the database update failed: the task stays claimed")
    void externalSuccessAndDatabaseFailureKeepsTaskRecoverable() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        claim(List.of(new com.scb.dshhub.domain.plugin.PluginPublicationTask(VERSION_ID, Instant.now())), version, staged);
        doThrow(new DataIntegrityViolationException("database unavailable"))
                .when(state).completePublicationTask(eq(VERSION_ID), anyString(), eq(staged));

        worker.dispatchPublicationTasks();

        verify(npmRegistry).publish(staged.tarballPath(), "demo", "1.0.0");
        verify(state, never()).failPublicationTask(anyLong(), anyString(), anyString());
        verify(state, never()).retryPublicationTask(anyLong(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("a task pointing at an external source is stopped instead of published")
    void externalSourceTaskIsStopped() {
        PluginVersion version = queuedVersion(0, PluginSubmitSource.NPM);

        worker.publish(task(0), version);

        verify(state).failPublicationTask(eq(VERSION_ID), anyString(), eq("PLUGIN_PUBLICATION_SOURCE_INVALID"));
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
        verify(materializer, never()).materializeForPublication(any(), anyString());
    }

    @Test
    @DisplayName("a row whose last failure was scheduled for retry is published again")
    void scheduledRetryIsRepublished() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        com.scb.dshhub.domain.plugin.PluginPublicationTask task = task(1);
        // retry() 会把上次的失败码写在行上，同时把状态退回 READY：末次错误只说明「排了下一次」，
        // 不是停机信号——否则一次网络抖动就会让后面的 4 次预算全部作废。
        ReflectionTestUtils.setField(task, "lastErrorCode", "PLUGIN_NPM_REGISTRY_UNREACHABLE");
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);

        worker.publish(task, version);

        verify(npmRegistry).publish(staged.tarballPath(), "demo", "1.0.0");
        verify(state).completePublicationTask(eq(VERSION_ID), anyString(), eq(staged));
        verify(state, never()).failPublicationTask(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("a version whose attempt budget is already spent never reaches the registry")
    void exhaustedAttemptBudgetStopsBeforePublishing() {
        PluginVersion version = queuedVersion(MAX_ATTEMPTS);

        worker.publish(task(MAX_ATTEMPTS + 1), version);

        verify(state).failPublicationTask(eq(VERSION_ID), anyString(), eq("PLUGIN_PUBLICATION_RETRY_EXHAUSTED"));
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("an unreadable staged package stops the version: it cannot heal itself")
    void unreadableStagedPackageStops() {
        PluginVersion version = queuedVersion(0);
        when(materializer.materializeForPublication(version, "demo"))
                .thenThrow(new DomainConflictException("plugin.error.stagedPackageMismatch", "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of()));

        worker.publish(task(0), version);

        verify(state).failPublicationTask(eq(VERSION_ID), anyString(),
                eq("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH"));
        verify(npmRegistry, never()).publish(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("an unexpected local failure is retried, not stopped")
    void unexpectedMaterialisationFailureRetries() {
        PluginVersion version = queuedVersion(0);
        when(materializer.materializeForPublication(version, "demo"))
                .thenThrow(new IllegalStateException("disk hiccup"));

        worker.publish(task(0), version);

        verify(state).retryPublicationTask(eq(VERSION_ID), anyString(),
                eq("PLUGIN_NPM_REGISTRY_UNREACHABLE"), any(Instant.class));
        verify(state, never()).failPublicationTask(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("a 409 whose registry integrity matches the approved digest converges as listed")
    void conflictWithMatchingDigestConverges() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        doThrow(new DomainConflictException("plugin.error.versionExists", "PLUGIN_CONFLICT_VERSION_EXISTS", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());
        when(npmRegistry.resolveMetadata("demo", "1.0.0")).thenReturn(metadata(
                "sha512-" + Base64.getEncoder().encodeToString(new byte[64])));

        worker.publish(task(0), version);

        verify(state).completePublicationTask(eq(VERSION_ID), anyString(), isNull());
        verify(state, never()).failPublicationTask(anyLong(), anyString(), anyString());
        verify(state, never()).retryPublicationTask(anyLong(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("a 409 with different bytes stays unlisted: this is not the package we approved")
    void conflictWithDifferentBytesStops() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        doThrow(new DomainConflictException("plugin.error.versionExists", "PLUGIN_CONFLICT_VERSION_EXISTS", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());
        when(npmRegistry.resolveMetadata("demo", "1.0.0")).thenReturn(metadata("sha512-different"));

        worker.publish(task(0), version);

        verify(state).failPublicationTask(eq(VERSION_ID), anyString(), eq("PLUGIN_CONFLICT_VERSION_EXISTS"));
        verify(state, never()).completePublicationTask(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("a 409 without a readable artifact on the registry retries instead of guessing")
    void conflictWithoutArtifactRetries() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        doThrow(new DomainConflictException("plugin.error.versionExists", "PLUGIN_CONFLICT_VERSION_EXISTS", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());
        when(npmRegistry.resolveMetadata("demo", "1.0.0"))
                .thenThrow(new DomainBadRequestException("plugin.error.npmPackageNotFound", "PLUGIN_NPM_PACKAGE_NOT_FOUND", Map.of()));

        worker.publish(task(0), version);

        verify(state).retryPublicationTask(eq(VERSION_ID), anyString(),
                eq("PLUGIN_NPM_REGISTRY_UNREACHABLE"), any(Instant.class));
        verify(state, never()).completePublicationTask(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("a non-retryable 4xx stops the version with only the sanitized error code")
    void nonRetryableFailureStops() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        doThrow(new DomainBadGatewayException("plugin.error.npmUnauthorized", "PLUGIN_NPM_UNAUTHORIZED", Map.of()))
                .when(npmRegistry).publish(any(), anyString(), anyString());

        worker.publish(task(0), version);

        verify(state).failPublicationTask(eq(VERSION_ID), anyString(), eq("PLUGIN_NPM_UNAUTHORIZED"));
        verify(state, never()).retryPublicationTask(anyLong(), anyString(), anyString(), any());
        verify(state, never()).completePublicationTask(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("an unreachable registry schedules an exponential backoff")
    void retryableFailureSchedulesBackoff() {
        PluginVersion version = queuedVersion(0);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        doThrow(new DomainUnavailableException("plugin.error.npmRegistryUnreachable", "PLUGIN_NPM_REGISTRY_UNREACHABLE", Map.of("retryable", true)))
                .when(npmRegistry).publish(any(), anyString(), anyString());

        worker.publish(task(0), version);

        ArgumentCaptor<Instant> nextAttemptAt = ArgumentCaptor.forClass(Instant.class);
        verify(state).retryPublicationTask(eq(VERSION_ID), anyString(),
                eq("PLUGIN_NPM_REGISTRY_UNREACHABLE"), nextAttemptAt.capture());
        // backoff(0) = 2^1 = 2 秒；断言落在 (now, now+3s) 的宽区间里，不钉死钟差。
        Instant now = Instant.now();
        assertThat(nextAttemptAt.getValue()).isAfter(now).isBefore(now.plusSeconds(3));
        verify(state, never()).failPublicationTask(anyLong(), anyString(), anyString());
        verify(state, never()).completePublicationTask(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("exhausting maxAttempts stops the version and warns")
    void exhaustionStopsWithAlert() {
        PluginVersion version = queuedVersion(MAX_ATTEMPTS - 1);
        StagedPackage staged = staged(PluginSubmitSource.ZIP);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        doThrow(new DomainUnavailableException("plugin.error.npmRegistryUnreachable", "PLUGIN_NPM_REGISTRY_UNREACHABLE", Map.of("retryable", true)))
                .when(npmRegistry).publish(any(), anyString(), anyString());

        worker.publish(task(MAX_ATTEMPTS), version);

        verify(state).failPublicationTask(eq(VERSION_ID), anyString(), eq("PLUGIN_NPM_REGISTRY_UNREACHABLE"));
        verify(state, never()).retryPublicationTask(anyLong(), anyString(), anyString(), any());
        verify(state, never()).completePublicationTask(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("the lease owner id always fits the 64 character column")
    void ownerIdFitsTheColumn() {
        assertThat(PluginWorkerIdentity.ownerId()).isNotBlank().hasSizeLessThanOrEqualTo(64);
    }

    private void claim(List<com.scb.dshhub.domain.plugin.PluginPublicationTask> tasks, PluginVersion version, StagedPackage staged) {
        when(state.claimPublicationTasks(anyString(), anyInt())).thenReturn(tasks);
        when(state.loadPublicationVersion(VERSION_ID)).thenReturn(version);
        when(state.loadPublicationPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
    }

    private PluginVersion queuedVersion(int attemptCount) {
        return queuedVersion(attemptCount, PluginSubmitSource.ZIP);
    }

    private PluginVersion queuedVersion(int attemptCount, PluginSubmitSource source) {
        PluginVersion version = new PluginVersion(PLUGIN_ID, "1.0.0", PluginSourceType.NPM, source, "user-1");
        ReflectionTestUtils.setField(version, "id", VERSION_ID);
        version.setSha512("00".repeat(64));
        version.setStatus(PluginVersionStatus.UPLOADED);
        if (source != PluginSubmitSource.NPM) {
            version.markAwaitingReview();
            version.queueInternalPublication();
        }
        return version;
    }

    /** 代发计数只活在任务行上：尝试次数与末次错误码都由它承载。 */
    private com.scb.dshhub.domain.plugin.PluginPublicationTask task(int attemptCount) {
        com.scb.dshhub.domain.plugin.PluginPublicationTask task = new com.scb.dshhub.domain.plugin.PluginPublicationTask(VERSION_ID, Instant.now());
        ReflectionTestUtils.setField(task, "attemptCount", attemptCount);
        return task;
    }

    private StagedPackage staged(PluginSubmitSource source) {
        return new StagedPackage(VERSION_ID, "demo", "1.0.0", PluginSourceType.NPM, source,
                workRoot.resolve("version-77-abc").resolve("package.tgz"), "plugin/staging/77/package.tgz",
                1024L, "sha512-value", null, "{\"name\":\"demo\"}", null, null, null);
    }

    private NpmPackageMetadata metadata(String shasum) {
        return new NpmPackageMetadata("demo", "1.0.0", Map.of(),
                "https://registry.example/demo/-/demo-1.0.0.tgz", shasum, Map.of(), List.of());
    }
}
