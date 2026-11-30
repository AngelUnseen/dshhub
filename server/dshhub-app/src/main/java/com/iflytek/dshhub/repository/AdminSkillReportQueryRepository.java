package com.iflytek.dshhub.repository;

import com.iflytek.dshhub.domain.report.SkillReport;
import com.iflytek.dshhub.dto.AdminSkillReportSummaryResponse;
import java.util.List;

/**
 * Query-side repository for admin-facing skill report summary rows.
 */
public interface AdminSkillReportQueryRepository {
    List<AdminSkillReportSummaryResponse> getSkillReportSummaries(List<SkillReport> reports);
}
