package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginReport;
import com.iflytek.dshhub.domain.plugin.PluginReportRepository;
import org.springframework.data.repository.Repository;

public interface JpaPluginReportRepository extends Repository<PluginReport, Long>, PluginReportRepository {
}
