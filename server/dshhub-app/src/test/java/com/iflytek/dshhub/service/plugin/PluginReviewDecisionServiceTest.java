package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginScanReport;
import com.iflytek.dshhub.domain.plugin.PluginScanReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRepository;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.review.ReviewTask;
import com.iflytek.dshhub.domain.review.ReviewTaskStatus;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class PluginReviewDecisionServiceTest {
    private static final long NAMESPACE_ID = 7L;
    private static final long PLUGIN_ID = 21L;
    private static final long VERSION_ID = 31L;
    private static final long REPORT_ID = 41L;
    private static final long SUBMISSION_ID = 51L;
    private static final long TASK_ID = 91L;

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
    private final PluginSubmissionRepository submissions = mock(PluginSubmissionRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final PluginReviewDecisionService service =
            new PluginReviewDecisionService(plugins, versions, reports, submissions, index, audit, requestIds, mapper);

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void platformAdministratorWithoutNamespaceAuthorityCannotDecide(boolean approve) {
        ReviewTask task = task();

        var failure = assertThrows(PluginApiException.class,
                () -> service.decide(task, approve, "reason", "platform-admin", Map.of(), null));

        assertThat(failure.statusCode()).isEqualTo(403);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_AUTH_NO_PERMISSION");
        assertThat(failure.i18nKey()).isEqualTo("plugin.error.noPermission");
        assertThat(task.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        verifyNoInteractions(plugins, versions, reports, submissions, audit, index);
    }

    @ParameterizedTest
    @CsvSource({"true,author,true", "false,author,true", "true,other-admin,false", "false,other-admin,false"})
    void namespaceAdministratorCanDecideAndAuditRecordsSelfReview(boolean approve, String reviewer,
            boolean selfReview) throws Exception {
        ReviewTask task = task();
        Plugin plugin = mock(Plugin.class);
        PluginVersion version = mock(PluginVersion.class);
        PluginScanReport report = mock(PluginScanReport.class);
        PluginSubmission submission = mock(PluginSubmission.class);
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(PLUGIN_ID);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getScanReportId()).thenReturn(REPORT_ID);
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report));
        when(report.getPluginSubmissionId()).thenReturn(SUBMISSION_ID);
        when(submissions.findById(SUBMISSION_ID)).thenReturn(Optional.of(submission));
        when(submission.getPluginVersionId()).thenReturn(VERSION_ID);
        when(submission.getSource()).thenReturn(PluginSubmissionSource.ZIP);
        when(requestIds.current()).thenReturn("request-test");

        ReviewTask result = service.decide(task, approve, "reason", reviewer,
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), null);

        assertThat(result.getStatus()).isEqualTo(approve ? ReviewTaskStatus.APPROVED : ReviewTaskStatus.REJECTED);
        assertThat(result.getReviewedBy()).isEqualTo(reviewer);
        assertThat(result.getReviewComment()).isEqualTo("reason");
        verify(versions).save(version);
        verifyNoInteractions(index);

        var detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(eq(reviewer), eq(approve ? "PLUGIN_REVIEW_APPROVED" : "PLUGIN_VERSION_REJECTED"),
                eq("REVIEW_TASK"), eq(TASK_ID), eq("request-test"), isNull(), isNull(), detail.capture());
        var json = mapper.readTree(detail.getValue());
        assertThat(json.path("selfReview").isBoolean()).isTrue();
        assertThat(json.path("selfReview").booleanValue()).isEqualTo(selfReview);
        assertThat(json.path("reason").asText()).isEqualTo("reason");
    }

    private static ReviewTask task() {
        ReviewTask task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author");
        ReflectionTestUtils.setField(task, "id", TASK_ID);
        return task;
    }
}
