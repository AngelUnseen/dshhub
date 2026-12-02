package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.governance.GovernanceNotificationService;
import com.iflytek.dshhub.domain.plugin.*;
import com.iflytek.dshhub.domain.shared.exception.DomainConflictException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class PluginScanGovernanceServiceTest {
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginSubmissionRepository submissions = mock(PluginSubmissionRepository.class);
    private final PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
    private final PluginScanWaiverRepository waivers = mock(PluginScanWaiverRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final GovernanceNotificationService notifications = mock(GovernanceNotificationService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final Clock clock = Clock.systemUTC();
    private final PluginScanGovernanceService service = new PluginScanGovernanceService(
            mock(JdbcTemplate.class), plugins, versions, submissions, reports, waivers, index,
            notifications, audit, requestIds, new ObjectMapper(), clock);
    private final Plugin plugin = mock(Plugin.class);
    private final PluginVersion version = mock(PluginVersion.class);
    private final PluginSubmission submission = mock(PluginSubmission.class);
    private final PluginGovernanceService.Actor actor =
            new PluginGovernanceService.Actor(PluginVisibilityActor.of("admin", Set.of(), true), true);
    private final AuditRequestContext request = new AuditRequestContext("127.0.0.1", "test");

    @BeforeEach
    void configureRedReport() {
        when(requestIds.current()).thenReturn("trace");
        PluginScanReport report = mock(PluginScanReport.class);
        when(report.getPluginSubmissionId()).thenReturn(2L);
        when(report.getVerdict()).thenReturn(PluginScanVerdict.RED);
        when(report.getFingerprint()).thenReturn("fingerprint");
        when(report.getRedLineCodes()).thenReturn("[\"TEST_RED\"]");
        when(reports.findById(1L)).thenReturn(Optional.of(report));
        when(submissions.findById(2L)).thenReturn(Optional.of(submission));
        when(submissions.findLockedById(2L)).thenReturn(Optional.of(submission));
        when(submission.getId()).thenReturn(2L);
        when(submission.getPackageName()).thenReturn("example-plugin");
        when(submission.getVersion()).thenReturn("1.0.0");
    }

    @Test
    void grantingCurrentRedSubmissionRecordsWaiverAndRequeuesIt() {
        when(submission.getStatus()).thenReturn(PluginSubmissionStatus.SCAN_RED);
        when(submission.getScanReportId()).thenReturn(1L);

        assertThat(service.changeWaiver(1L, true, "reviewed reason", actor, request).waived()).isTrue();

        verify(waivers).save(argThat(waiver -> waiver.isEffective() && waiver.getWaivedBy().equals("admin")));
        verify(submission).requeueAfterWaiver(any());
        verify(submissions).save(submission);
        verify(audit).record(eq("admin"), eq("PLUGIN_WAIVER_GRANTED"), eq("PLUGIN_SCAN_REPORT"), eq(1L),
                eq("trace"), eq("127.0.0.1"), eq("test"), contains("reviewed reason"));
    }

    @Test
    void revokedPublishedWaiverHidesPluginNotifiesAuthorAndOriginalReviewerAndAuditsOnce() {
        var waiver = new PluginScanWaiver("example-plugin", "1.0.0", "fingerprint", 2L, "reviewer", "initial");
        when(waivers.findByFingerprint("example-plugin", "1.0.0", "fingerprint")).thenReturn(Optional.of(waiver));
        when(plugins.findLockedActiveByPackageName("example-plugin")).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(3L);
        when(plugin.getStatus()).thenReturn(PluginStatus.LISTED);
        when(versions.findByPluginIdAndVersion(3L, "1.0.0")).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(4L);
        when(version.getScanReportId()).thenReturn(1L);
        when(version.getScanVerdict()).thenReturn(PluginScanVerdict.RED);
        when(version.getStatus()).thenReturn(PluginVersionStatus.LISTED);
        when(version.getVersion()).thenReturn("1.0.0");
        when(version.getCreatedBy()).thenReturn("author");
        when(notifications.notifyUserBestEffort(anyString(), anyString(), anyString(), anyLong(),
                anyString(), anyString())).thenReturn(true);

        var result = service.changeWaiver(1L, false, "revoked reason", actor, request);

        assertThat(result.waived()).isFalse();
        assertThat(result.affectedVersions()).containsExactly("1.0.0");
        assertThat(result.notificationsSent()).isTrue();
        assertThat(waiver.isEffective()).isFalse();
        verify(version).clearScanWaiver();
        verify(plugin).hide("admin", "SCAN_WAIVER_REVOKED");
        verify(index).markDirty();
        for (String recipient : Set.of("author", "reviewer")) {
            verify(notifications).notifyUserBestEffort(eq(recipient), eq("PLUGIN_WAIVER_REVOKED"), eq("PLUGIN_VERSION"),
                    eq(4L), anyString(), contains("revoked reason"));
        }
        verify(audit).record(eq("admin"), eq("PLUGIN_WAIVER_REVOKED"), eq("PLUGIN_SCAN_REPORT"), eq(1L),
                eq("trace"), eq("127.0.0.1"), eq("test"), argThat(detail -> detail.contains("revoked reason")
                        && detail.contains("\"newVerdict\":\"red\"")
                        && detail.contains("\"affectedVersions\":[\"1.0.0\"]")));
        assertThatThrownBy(() -> service.changeWaiver(1L, true, "attempt again", actor, request))
                .isInstanceOf(DomainConflictException.class);
    }
}
