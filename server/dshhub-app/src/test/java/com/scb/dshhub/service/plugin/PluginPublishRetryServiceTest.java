package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 手动重试发布的权限矩阵、前置与幂等（design §5.2 手动重试行 / §7.2，tasks.md T13）。
 */
class PluginPublishRetryServiceTest {

    private static final long NAMESPACE_ID = 7L;
    private static final long PLUGIN_ID = 31L;
    private static final long VERSION_ID = 41L;
    private static final String AUTHOR = "author";
    private static final String ACTOR = "actor-1";

    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository publicationTasks =
            mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class);
    private final com.scb.dshhub.domain.plugin.PluginPublicationTask publicationTask =
            new com.scb.dshhub.domain.plugin.PluginPublicationTask(VERSION_ID,
                    java.time.Instant.parse("2026-12-12T00:00:00Z"));
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final PluginPublishRetryService service = new PluginPublishRetryService(namespaces,
            plugins, versions, publicationTasks, audit, requestIds, Clock.systemUTC(), mapper);

    private Namespace namespace;
    private Plugin plugin;
    private PluginVersion version;

    /** 把任务行摆成"停机待人工重试"的形态：计数与原因都在任务侧。 */
    private void stoppedTask() {
        ReflectionTestUtils.setField(publicationTask, "status", "FAILED");
        ReflectionTestUtils.setField(publicationTask, "attemptCount", 1);
        ReflectionTestUtils.setField(publicationTask, "lastErrorCode", "PLUGIN_NPM_UNAUTHORIZED");
    }

    @BeforeEach
    void setUp() {
        namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        plugin = new Plugin(NAMESPACE_ID, "demo", "demo", AUTHOR, PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", PLUGIN_ID);
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo")).thenReturn(Optional.of(plugin));
        version = approvedZipVersion();
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.0")).thenReturn(Optional.of(version));
        when(publicationTasks.findByVersionId(VERSION_ID)).thenReturn(Optional.of(publicationTask));
        when(requestIds.current()).thenReturn("request-test");
    }

    @Test
    @DisplayName("作者本人可重试：计数清零、原因清掉、回队列，审计 PLUGIN_VERSION_PUBLISH_RETRIED")
    void authorCanRetryAndTheAuditIsRecordedOnce() {
        version.failPublication();
        stoppedTask();
        when(audit.record(anyString(), any(AuditAction.class), anyString(), anyLong(), anyString(),
                any(), any(), anyString())).thenReturn(null);

        service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null);

        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(publicationTask.getAttemptCount()).isZero();
        assertThat(publicationTask.getLastErrorCode()).isNull();
        assertThat(publicationTask.getStatus()).isEqualTo("READY");
        var action = ArgumentCaptor.forClass(AuditAction.class);
        verify(audit).record(eq(AUTHOR), action.capture(), eq("PLUGIN_VERSION"), eq(VERSION_ID),
                eq("request-test"), any(), any(), anyString());
        assertThat(action.getValue()).isEqualTo(AuditAction.PLUGIN_VERSION_PUBLISH_RETRIED);

        // 幂等：已在队列中等候时重复调用不改首次审计。
        service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null);
        verify(audit, times(1)).record(anyString(), any(AuditAction.class), anyString(), anyLong(),
                anyString(), any(), any(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"OWNER", "ADMIN"})
    @DisplayName("空间 OWNER/ADMIN 可重试：停机版本回队列")
    void namespaceAdminsCanRetry(String role) {
        version.failPublication();
        stoppedTask();
        service.retryPublish("team", "demo", "1.0.0", ACTOR,
                Map.of(NAMESPACE_ID, NamespaceRole.valueOf(role)), Set.of(), null);
        verify(versions).save(version);
        assertThat(publicationTask.getAttemptCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SKILL_ADMIN", "SUPER_ADMIN"})
    @DisplayName("平台管理员（SKILL_ADMIN / SUPER_ADMIN）可重试：停机版本回队列")
    void platformAdminsCanRetry(String role) {
        version.failPublication();
        stoppedTask();
        service.retryPublish("team", "demo", "1.0.0", ACTOR, Map.of(), Set.of(role), null);
        verify(versions).save(version);
        assertThat(publicationTask.getAttemptCount()).isZero();
    }

    @Test
    @DisplayName("非成员 403：状态与审计都不动")
    void nonMemberIsForbidden() {
        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.retryPublish("team", "demo", "1.0.0", ACTOR,
                        Map.of(NAMESPACE_ID, NamespaceRole.MEMBER), Set.of(), null));

        assertThat(failure.statusCode()).isEqualTo(403);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_AUTH_NO_PERMISSION");
        // 审核通过本身已把版本排进发布队列（任务行 READY + next_attempt_at = now）；403 不得改动它。
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(publicationTask.getStatus()).isEqualTo("READY");
        verify(versions, never()).save(any());
        verify(audit, never()).record(anyString(), any(AuditAction.class), anyString(), anyLong(),
                anyString(), any(), any(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NPM", "GIT"})
    @DisplayName("npm/git 来源恒不可重试：固定文案业务错误（409）")
    void npmAndGitSourcesAreNeverRetryable(String source) {
        PluginVersion directVersion = new PluginVersion(PLUGIN_ID, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.valueOf(source), AUTHOR);
        ReflectionTestUtils.setField(directVersion, "id", VERSION_ID);
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.0")).thenReturn(Optional.of(directVersion));

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null));

        assertThat(failure.statusCode()).isEqualTo(409);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE");
        assertThat(failure.messageCode()).isEqualTo("plugin.error.publishNotRetryable");
        verify(versions, never()).save(any());
    }

    @Test
    @DisplayName("版本不在 PUBLISH_FAILED：409 固定文案")
    void otherStatusesAreNotRetryable() {
        PluginVersion rejected = new PluginVersion(PLUGIN_ID, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, AUTHOR);
        ReflectionTestUtils.setField(rejected, "id", VERSION_ID);
        rejected.setStatus(PluginVersionStatus.UPLOADED);
        rejected.markAwaitingReview();
        rejected.reject("PLUGIN_REVIEW_REJECTED");
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.0")).thenReturn(Optional.of(rejected));

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null));

        assertThat(failure.statusCode()).isEqualTo(409);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE");
    }

    @Test
    @DisplayName("父插件已上架：409（该版本的重试入口没有意义）")
    void listedParentIsNotRetryable() {
        plugin.pointToLatestVersion(99L);

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null));

        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE");
    }

    @Test
    @DisplayName("空间、插件或版本不存在：404")
    void unknownCoordinatesAreNotFound() {
        when(namespaces.findBySlug("team")).thenReturn(Optional.empty());

        assertThrows(DomainNotFoundException.class,
                () -> service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null));
    }

    @Test
    @DisplayName("没有任何代发任务的版本：409 固定文案，而不是 500")
    void aVersionWithoutAPublicationTaskIsRefusedNotCrashed() {
        // 刚上传、还在扫描/草稿态的版本没有代发任务行。取任务行先于状态判定时，这种请求
        // 会以一个 500 抛给调用方——而它本来就是「不可重试」，应该是固定文案的 409。
        when(publicationTasks.findByVersionId(VERSION_ID)).thenReturn(Optional.empty());

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.retryPublish("team", "demo", "1.0.0", AUTHOR, Map.of(), Set.of(), null));

        assertThat(failure.statusCode()).isEqualTo(409);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE");
        verify(versions, never()).save(any());
    }

    private PluginVersion approvedZipVersion() {
        PluginVersion zipVersion = new PluginVersion(PLUGIN_ID, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, AUTHOR);
        ReflectionTestUtils.setField(zipVersion, "id", VERSION_ID);
        zipVersion.setStatus(PluginVersionStatus.UPLOADED);
        zipVersion.markAwaitingReview();
        zipVersion.queueInternalPublication();
        return zipVersion;
    }
}
