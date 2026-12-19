package com.scb.dshhub.repository;

import com.scb.dshhub.domain.report.SkillReport;
import com.scb.dshhub.dto.AdminSkillReportSummaryResponse;
import java.util.List;

/**
 * Query-side repository for admin-facing skill report summary rows.
 */
public interface AdminSkillReportQueryRepository {
    List<AdminSkillReportSummaryResponse> getSkillReportSummaries(List<SkillReport> reports);
}
