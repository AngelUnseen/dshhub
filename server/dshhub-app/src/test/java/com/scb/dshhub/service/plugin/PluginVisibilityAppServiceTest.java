package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class PluginVisibilityAppServiceTest {
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestId = mock(RequestIdAccessor.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC);
    private final com.scb.dshhub.domain.plugin.PluginVersionRepository versions = mock(com.scb.dshhub.domain.plugin.PluginVersionRepository.class);
    private final com.scb.dshhub.domain.review.ReviewTaskRepository reviews = mock(com.scb.dshhub.domain.review.ReviewTaskRepository.class);
    private final com.scb.dshhub.repository.PluginVisibilityQueryRepository pending = mock(com.scb.dshhub.repository.PluginVisibilityQueryRepository.class);
    private final com.scb.dshhub.domain.security.SecurityAuditRepository audits =
            mock(com.scb.dshhub.domain.security.SecurityAuditRepository.class);
    private final PluginVisibilityAppService service =
            new PluginVisibilityAppService(namespaces, plugins, versions, reviews, pending, audits, index,
                    audit, requestId, clock);
    private final AuditRequestContext context = new AuditRequestContext("127.0.0.1", "test");

    @ParameterizedTest
    @CsvSource({"PUBLIC,NAMESPACE_ONLY", "PUBLIC,PRIVATE", "NAMESPACE_ONLY,PRIVATE"})
    void narrowingUpdatesTheLockedPluginAndRecordsAnAudit(PluginVisibility from, PluginVisibility to) {
        Plugin plugin = givenPlugin(from);

        service.change("team", "hello", to, "policy", "author", Map.of(), Set.of(), context);

        assertThat(plugin.getVisibility()).isEqualTo(to);
        assertThat(plugin.getUpdatedAt()).isEqualTo(clock.instant());
        verify(index).rebuild();
        verify(audit).record(eq("author"), eq(AuditAction.CHANGE_PLUGIN_VISIBILITY), eq("PLUGIN"), eq(2L),
                any(), eq("127.0.0.1"), eq("test"),
                eq("{\"previous\":\"%s\",\"requested\":\"%s\",\"reasonCode\":\"policy\"}".formatted(from, to)));
    }

    @Test
    void sameScopeIsRejectedWithoutAudit() {
        givenPlugin(PluginVisibility.PRIVATE);
        assertThatThrownBy(() -> service.change("team", "hello", PluginVisibility.PRIVATE, null, "author", Map.of(), Set.of(), context))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainBadRequestException.class);
        verifyNoInteractions(index, audit);
    }
    @Test
    void expansionCreatesBoundReviewWithoutChangingScope() {
        Plugin plugin = givenPlugin(PluginVisibility.PRIVATE);
        givenLatestAudit("scan-task-1");
        when(reviews.save(any())).thenAnswer(call -> call.getArgument(0));
        service.change("team", "hello", PluginVisibility.PUBLIC, null, "author", Map.of(), Set.of(), context);
        assertThat(plugin.getVisibility()).isEqualTo(PluginVisibility.PRIVATE);
        // 与技能侧同形：变更单绑定"最近一次扫描任务"，审批时凭 taskId 回查审计。
        verify(reviews).save(org.mockito.ArgumentMatchers.argThat(task -> task.getPluginRequestedVisibility() == PluginVisibility.PUBLIC
                && "scan-task-1".equals(task.getVisibilityScanTaskId()) && task.getSubjectVersionId().equals(3L)));
        verifyNoInteractions(index);
    }

    @Test
    void pendingContentBlocksScopeChanges() {
        Plugin plugin = givenPlugin(PluginVisibility.PUBLIC);
        when(pending.hasPendingWork(plugin)).thenReturn(true);
        assertThatThrownBy(() -> service.change("team", "hello", PluginVisibility.PRIVATE, null, "author", Map.of(), Set.of(), context))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainConflictException.class);
        assertThat(plugin.getVisibility()).isEqualTo(PluginVisibility.PUBLIC);
        verifyNoInteractions(audit, index);
    }
    @Test
    void transferredOwnerGainsManagementAndCreatorLosesIt() {
        Plugin plugin = givenPlugin(PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "ownerId", "new-owner");
        assertThatThrownBy(() -> service.change("team", "hello", PluginVisibility.PRIVATE, null, "author", Map.of(), Set.of(), context))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);
        service.change("team", "hello", PluginVisibility.PRIVATE, null, "new-owner", Map.of(), Set.of(), context);
        assertThat(plugin.getVisibility()).isEqualTo(PluginVisibility.PRIVATE);
    }
    @Test
    void stalePublishedVersionCannotBeApproved() {
        Plugin plugin = givenPlugin(PluginVisibility.PRIVATE);
        var version = versions.findById(3L).orElseThrow();
        var task = com.scb.dshhub.domain.review.ReviewTask.forPluginVisibility(plugin, version, PluginVisibility.PUBLIC, "author");
        when(plugins.findLockedById(2L)).thenReturn(Optional.of(plugin));
        plugin.pointToLatestVersion(4L);
        var newer = mock(com.scb.dshhub.domain.plugin.PluginVersion.class);
        when(newer.getId()).thenReturn(4L);
        when(newer.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISHED);
        when(versions.findById(4L)).thenReturn(Optional.of(newer));
        assertThatThrownBy(() -> service.approve(task, "admin", context))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainConflictException.class);
        verifyNoInteractions(audit, index);
    }

    @Test
    void approvalChangesScopeAndAuditsBoundRequestWithoutPublishingVersion() {
        Plugin plugin = givenPlugin(PluginVisibility.PRIVATE);
        var version = versions.findById(3L).orElseThrow();
        var task = com.scb.dshhub.domain.review.ReviewTask.forPluginVisibility(plugin, version, PluginVisibility.PUBLIC, "author");
        ReflectionTestUtils.setField(task, "id", 19L);
        when(plugins.findLockedById(2L)).thenReturn(Optional.of(plugin));
        givenLatestAudit("scan-task-1");
        task.setVisibilityScanTaskId("scan-task-1");
        service.approve(task, "reviewer", context);
        assertThat(plugin.getVisibility()).isEqualTo(PluginVisibility.PUBLIC);
        assertThat(plugin.getLatestVersionId()).isEqualTo(3L);
        assertThat(plugin.getUpdatedBy()).isEqualTo("reviewer");
        verify(index).rebuild();
        verify(audit).record(eq("reviewer"), eq(AuditAction.CHANGE_PLUGIN_VISIBILITY), eq("PLUGIN"), eq(2L), any(),
                eq("127.0.0.1"), eq("test"), org.mockito.ArgumentMatchers.contains("\"reviewTaskId\":19"));
        org.mockito.Mockito.verify(versions, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void withdrawRecordsGenericReviewWithdrawAudit() {
        Plugin plugin = givenPlugin(PluginVisibility.PRIVATE);
        var version = versions.findById(3L).orElseThrow();
        var task = com.scb.dshhub.domain.review.ReviewTask.forPluginVisibility(
                plugin, version, PluginVisibility.PUBLIC, "author");
        ReflectionTestUtils.setField(task, "id", 21L);
        when(pending.pending(2L)).thenReturn(Optional.of(task));
        when(requestId.current()).thenReturn("req-1");

        service.withdraw("team", "hello", "author", Map.of(), Set.of(), context);

        verify(audit).record(eq("author"), eq(AuditAction.REVIEW_WITHDRAW), eq("PLUGIN"), eq(2L),
                eq("req-1"), eq("127.0.0.1"), eq("test"),
                eq("{\"previous\":\"PRIVATE\",\"requested\":\"PUBLIC\",\"reviewTaskId\":21}"));
    }

    /** 最近一次插件扫描审计：已扫描、无失败、结论为安全。 */
    private void givenLatestAudit(String taskId) {
        var audit = mock(com.scb.dshhub.domain.security.SecurityAudit.class);
        when(audit.getTaskId()).thenReturn(taskId);
        when(audit.getScannedAt()).thenReturn(clock.instant());
        when(audit.getFailureReason()).thenReturn(null);
        when(audit.getIsSafe()).thenReturn(true);
        when(audits.findLatestActiveByVersionIdAndSubjectTypeAndScannerType(3L,
                com.scb.dshhub.domain.security.SecuritySubjectType.PLUGIN_VERSION,
                com.scb.dshhub.domain.security.ScannerType.PLUGIN_SCANNER))
                .thenReturn(Optional.of(audit));
    }

    private Plugin givenPlugin(PluginVisibility visibility) {
        Namespace namespace = new Namespace("team", "Team", "owner");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        when(namespaces.findById(1L)).thenReturn(Optional.of(namespace));
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author", visibility);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        when(plugins.findByNamespaceIdAndSlug(1L, "hello")).thenReturn(Optional.of(plugin));
        plugin.pointToLatestVersion(3L);
        var version = mock(com.scb.dshhub.domain.plugin.PluginVersion.class);
        when(version.getId()).thenReturn(3L);
        when(version.getPluginId()).thenReturn(2L);
        when(version.getStatus()).thenReturn(com.scb.dshhub.domain.plugin.PluginVersionStatus.PUBLISHED);
        when(versions.findById(3L)).thenReturn(Optional.of(version));
        when(pending.pending(2L)).thenReturn(Optional.empty());
        return plugin;
    }
}
