package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.review.ReviewKind;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskStatus;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

class PluginReviewDecisionServiceTest {
    private static final long NAMESPACE_ID = 7L;
    private static final long PLUGIN_ID = 21L;
    private static final long VERSION_ID = 31L;
    private static final long TASK_ID = 91L;

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository publicationTasks =
            mock(com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final com.scb.dshhub.domain.review.ReviewTaskRepository reviewTasks =
            mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final PluginReviewDecisionService service =
            new PluginReviewDecisionService(plugins, versions,
                    publicationTasks,
                    index, audit, requestIds, mapper,
                    namespaces, new ReviewPermissionChecker(), mock(PluginVisibilityAppService.class),
                    mock(PluginAvatarUploadService.class), reviewTasks);

    @BeforeEach
    void loadTeamNamespace() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getType()).thenReturn(NamespaceType.TEAM);
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void userWithoutReviewAuthorityCannotDecide(boolean approve) {
        ReviewTask task = task();

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.decide(task, approve, "reason", "ordinary-user", Map.of(), Set.of(), null));

        assertThat(failure.statusCode()).isEqualTo(403);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_AUTH_NO_PERMISSION");
        assertThat(failure.messageCode()).isEqualTo("plugin.error.noPermission");
        assertThat(task.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        verifyNoInteractions(plugins, versions, audit, index);
    }

    @ParameterizedTest
    @CsvSource({"true,author,true", "false,author,true", "true,other-admin,false", "false,other-admin,false",
            "true,platform-admin,false", "false,platform-admin,false"})
    void authorizedReviewerCanDecideAndAuditRecordsSelfReview(boolean approve, String reviewer,
            boolean selfReview) throws Exception {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.ZIP);
        when(requestIds.current()).thenReturn("request-test");

        boolean platformAdmin = reviewer.equals("platform-admin");
        ReviewTask result = service.decide(task, approve, "reason", reviewer,
                platformAdmin ? Map.of() : Map.of(NAMESPACE_ID, NamespaceRole.ADMIN),
                platformAdmin ? Set.of("SKILL_ADMIN") : Set.of(), null);

        assertThat(result.getStatus()).isEqualTo(approve ? ReviewTaskStatus.APPROVED : ReviewTaskStatus.REJECTED);
        assertThat(result.getReviewedBy()).isEqualTo(reviewer);
        assertThat(result.getReviewComment()).isEqualTo("reason");
        verify(versions).save(version);
        verifyNoInteractions(index);

        var detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(eq(reviewer), eq(approve ? AuditAction.PLUGIN_VERSION_REVIEW_APPROVED : AuditAction.PLUGIN_VERSION_REVIEW_REJECTED),
                eq("PLUGIN_VERSION"), eq(VERSION_ID), eq("request-test"), isNull(), isNull(), detail.capture());
        var json = mapper.readTree(detail.getValue());
        assertThat(json.path("selfReview").isBoolean()).isTrue();
        assertThat(json.path("selfReview").booleanValue()).isEqualTo(selfReview);
        assertThat(json.path("reason").asText()).isEqualTo("reason");
    }

    @Test
    @DisplayName("npm 审核通过：同一事务直接 PUBLISHED（markDirty + 两条审计），APPROVED 不落库")
    void npmApprovalListsDirectly() throws Exception {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(plugin.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginStatus.ACTIVE);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.NPM);
        when(requestIds.current()).thenReturn("request-test");

        ReviewTask result = service.decide(task, true, null, "admin",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of(), null);

        assertThat(result.getStatus()).isEqualTo(ReviewTaskStatus.APPROVED);
        // APPROVED 不落库：版本只走 markPublished 这一条迁移，容器状态不再因审核通过而变。
        verify(version, never()).queueInternalPublication();
        verify(version).markPublished(any(Instant.class));
        verify(index).rebuild();
        var actions = ArgumentCaptor.forClass(AuditAction.class);
        verify(audit, Mockito.times(2)).record(eq("admin"), actions.capture(),
                eq("PLUGIN_VERSION"), eq(VERSION_ID), eq("request-test"), isNull(), isNull(), anyString());
        assertThat(actions.getAllValues()).containsExactly(
                AuditAction.PLUGIN_VERSION_REVIEW_APPROVED, AuditAction.PLUGIN_VERSION_LISTED);
    }

    @Test
    @DisplayName("git 审核通过：与 zip/folder 同路，进代发队列而不是直接上架（索引只出现 npm）")
    void gitApprovalOnlyQueuesThePublication() throws Exception {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.GIT);
        when(requestIds.current()).thenReturn("request-test");

        service.decide(task, true, null, "admin",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of(), null);

        verify(version).queueInternalPublication();
        var publicationTask = org.mockito.ArgumentCaptor.forClass(
                com.scb.dshhub.domain.plugin.PluginPublicationTask.class);
        verify(publicationTasks).save(publicationTask.capture());
        assertThat(publicationTask.getValue().getPluginVersionId()).isEqualTo(VERSION_ID);
        verify(version, never()).markPublished(any(Instant.class));
        verify(index, never()).rebuild();
    }

    @Test
    @DisplayName("zip/folder 审核通过：进代发队列（markApproved），不动索引；后续失败不回滚结论")
    void uploadApprovalOnlyQueuesThePublication() throws Exception {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.ZIP);
        when(requestIds.current()).thenReturn("request-test");

        ReviewTask result = service.decide(task, true, null, "author",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of(), null);

        assertThat(result.getStatus()).isEqualTo(ReviewTaskStatus.APPROVED);
        verify(version).queueInternalPublication();
        var publicationTask = org.mockito.ArgumentCaptor.forClass(
                com.scb.dshhub.domain.plugin.PluginPublicationTask.class);
        verify(publicationTasks).save(publicationTask.capture());
        assertThat(publicationTask.getValue().getPluginVersionId()).isEqualTo(VERSION_ID);
        verify(index, never()).rebuild();
        verify(versions).save(version);
        // 审核结论落库即生效：worker 停机（markPublishStopped）只会保留 APPROVED，不回滚。
        verify(version, never()).reject(anyString());
    }

    @Test
    @DisplayName("审核通过把版本请求的可见范围写回容器（与技能侧 ReviewService 同一条落点）")
    void approvalAppliesTheRequestedVisibility() {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(plugin.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginStatus.ACTIVE);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.NPM);
        when(version.getRequestedVisibility())
                .thenReturn(com.scb.dshhub.domain.plugin.PluginVisibility.NAMESPACE_ONLY);
        when(requestIds.current()).thenReturn("request-test");

        service.decide(task, true, null, "admin",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of(), null);

        // 范围是审批结论，与上架结果解耦：npm 直发时容器在同一事务内换成目标范围。
        verify(plugin).setVisibility(com.scb.dshhub.domain.plugin.PluginVisibility.NAMESPACE_ONLY);
        verify(plugins).save(plugin);
    }

    @Test
    @DisplayName("拒绝路径不变：REJECTED 终态，无撤包动作")
    void rejectionIsTerminalWithoutAnyPackageUndo() {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.ZIP);
        when(requestIds.current()).thenReturn("request-test");

        service.decide(task, false, "bad bundle", "admin", Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of(), null);

        verify(version).reject("PLUGIN_REVIEW_REJECTED");
        verify(index, never()).rebuild();
        verify(version, never()).markPublished(any(Instant.class));
    }

    @Test
    @DisplayName("免审直发（npm）：条件更新成功即 SYSTEM_AUTOMATIC 通过并直接上架")
    void automaticApprovalListsNpmVersion() throws Exception {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(reviewTasks.updateStatusWithVersion(eq(TASK_ID), eq(ReviewTaskStatus.APPROVED), isNull(), isNull(), eq(1)))
                .thenReturn(1);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginVersionStatus.PENDING_REVIEW);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.NPM);
        when(requestIds.current()).thenReturn("request-test");

        boolean approved = service.approveAutomatically(task, VERSION_ID, "scan-1");

        assertThat(approved).isTrue();
        assertThat(task.getStatus()).isEqualTo(ReviewTaskStatus.APPROVED);
        assertThat(task.getDecisionMethod()).isEqualTo(com.scb.dshhub.domain.review.ReviewDecisionMethod.SYSTEM_AUTOMATIC);
        assertThat(task.getDecisionScanTaskId()).isEqualTo("scan-1");
        verify(reviewTasks).recordDecision(TASK_ID,
                com.scb.dshhub.domain.review.ReviewDecisionMethod.SYSTEM_AUTOMATIC, "scan-1");
        verify(version).markPublished(any(Instant.class));
        verify(index).rebuild();
        var actions = ArgumentCaptor.forClass(AuditAction.class);
        verify(audit, Mockito.times(2)).record(eq("system"), actions.capture(),
                eq("PLUGIN_VERSION"), eq(VERSION_ID), eq("request-test"), isNull(), isNull(), anyString());
        assertThat(actions.getAllValues()).containsExactly(
                AuditAction.PLUGIN_VERSION_REVIEW_APPROVED, AuditAction.PLUGIN_VERSION_LISTED);
    }

    @Test
    @DisplayName("免审直发命中代发队列：git 版本只登记内部代发，不直接上架")
    void automaticApprovalQueuesUploadedVersion() {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        when(reviewTasks.updateStatusWithVersion(anyLong(), eq(ReviewTaskStatus.APPROVED), isNull(), isNull(), any()))
                .thenReturn(1);
        when(plugins.findLockedById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginVersionStatus.PENDING_REVIEW);
        when(version.getSubmissionSource()).thenReturn(PluginSubmitSource.GIT);

        assertThat(service.approveAutomatically(task, VERSION_ID, "scan-1")).isTrue();

        verify(version).queueInternalPublication();
        verify(version, never()).markPublished(any(Instant.class));
        verify(index, never()).rebuild();
        verify(publicationTasks).save(any(com.scb.dshhub.domain.plugin.PluginPublicationTask.class));
    }

    @Test
    @DisplayName("并发人工决定抢走状态：条件更新落空即返回 false，不写任何副作用")
    void automaticApprovalLosesRace() {
        ReviewTask task = task();
        PluginVersion version = mock(PluginVersion.class);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginVersionStatus.PENDING_REVIEW);
        when(reviewTasks.updateStatusWithVersion(anyLong(), any(), any(), any(), any())).thenReturn(0);

        assertThat(service.approveAutomatically(task, VERSION_ID, "scan-1")).isFalse();

        assertThat(task.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        verifyNoInteractions(index, publicationTasks);
        verify(plugins, never()).findLockedById(anyLong());
        verify(audit, never()).record(any(), any(AuditAction.class), anyString(), anyLong(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("版本已不待审（例如人工已通过）：免审直发直接放弃")
    void automaticApprovalRequiresPendingVersion() {
        ReviewTask task = task();
        PluginVersion version = mock(PluginVersion.class);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISHING);

        assertThat(service.approveAutomatically(task, VERSION_ID, "scan-1")).isFalse();

        verify(reviewTasks, never()).updateStatusWithVersion(anyLong(), any(), any(), any(), any());
        verifyNoInteractions(index, publicationTasks);
    }

    private static ReviewTask task() {
        ReviewTask task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        ReflectionTestUtils.setField(task, "id", TASK_ID);
        return task;
    }
}
