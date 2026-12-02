package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.dshhub.DshhubApplication;
import com.iflytek.dshhub.TestRedisConfig;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.plugin.TrustCheckReport;
import com.iflytek.dshhub.repository.PluginIndexQueryRepository;
import com.iflytek.dshhub.search.SearchRebuildService;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.storage.ObjectStorageService;
import com.iflytek.dshhub.support.PostgresTestImage;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = DshhubApplication.class, properties = {
        "dshhub.builtin-skills.enabled=false", "dshhub.bootstrap.admin.enabled=false",
        "dshhub.plugin.submission.worker-enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class PluginRescanPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired PluginRescanService rescans;
    @Autowired PluginIndexQueryRepository index;
    @Autowired PluginScanDecision decision;
    @Autowired PluginScanGovernanceService scanGovernance;
    @Autowired PluginGovernanceService governance;
    @MockBean ObjectStorageService storage;
    @MockBean SearchRebuildService searchRebuild;
    @MockBean JavaMailSender mail;

    @Test
    void rescanLimitsRequestsRetainsHistoryAndUpgradeDriftExcludesPluginFromIndex() throws Exception {
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('test-admin', 'Test admin'), ('t17-author', 'T17 author')");
        Long namespace = jdbc.queryForObject("""
                INSERT INTO namespace (slug, display_name, type)
                VALUES ('t17-scan', 'T17 scan', 'GLOBAL') RETURNING id
                """, Long.class);
        Long plugin = jdbc.queryForObject("""
                INSERT INTO plugin (namespace_id, slug, package_name, status, visibility, created_by)
                VALUES (?, 't17-probe', 't17-probe', 'LISTED', 'PUBLIC', 't17-author') RETURNING id
                """, Long.class, namespace);
        Long version = jdbc.queryForObject("""
                INSERT INTO plugin_version
                  (plugin_id, version, source_type, npm_registry, status, submission_source, scan_verdict, created_by)
                VALUES (?, '1.0.0', 'npm', 'https://registry.npmjs.org', 'LISTED', 'npm', 'clear', 't17-author')
                RETURNING id
                """, Long.class, plugin);
        Long submission = jdbc.queryForObject("""
                INSERT INTO plugin_submission
                  (namespace_id, submitted_by, source, status, package_name, version, plugin_id, plugin_version_id, verdict)
                VALUES (?, 't17-author', 'npm', 'LISTED', 't17-probe', '1.0.0', ?, ?, 'clear')
                RETURNING id
                """, Long.class, namespace, plugin, version);
        Long initialReport = jdbc.queryForObject("""
                INSERT INTO plugin_scan_report
                  (plugin_submission_id, plugin_version_id, attempt_no, status, verdict, tool_version, schema_version)
                VALUES (?, ?, 1, 'SUCCESS', 'clear', 'scanner-before', 2) RETURNING id
                """, Long.class, submission, version);
        jdbc.update("UPDATE plugin SET latest_version_id = ?, latest_scan_verdict = 'clear' WHERE id = ?", version, plugin);
        jdbc.update("UPDATE plugin_version SET scan_report_id = ? WHERE id = ?", initialReport, version);
        jdbc.update("UPDATE plugin_submission SET scan_report_id = ? WHERE id = ?", initialReport, submission);
        assertThat(index.loadIndexablePlugins(100).entries()).anyMatch(entry -> entry.plugin().getId().equals(plugin));

        var principal = new PlatformPrincipal("test-admin", "test-admin", "admin@example.com", null,
                "local", Set.of("SUPER_ADMIN"));
        var admin = authentication(new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
        String url = "/api/v1/plugins/t17-scan/t17-probe/versions/1.0.0/rescan";
        for (int attempt = 0; attempt < 5; attempt++) {
            mvc.perform(post(url).with(admin).with(csrf())).andExpect(status().isAccepted());
        }
        mvc.perform(post(url).with(admin).with(csrf())).andExpect(status().isTooManyRequests());
        var clear = TrustCheckReport.ok(PluginScanVerdict.CLEAR, List.of(), List.of(), Map.of(),
                "clear-fingerprint", "scanner-before", 2, 1);
        for (int attempt = 0; attempt < 5; attempt++) {
            var job = rescans.claim().getFirst();
            rescans.complete(job, clear, decision.judge(clear));
        }
        assertThat(jdbc.queryForList("SELECT attempt_no FROM plugin_scan_report WHERE plugin_submission_id = ? ORDER BY attempt_no",
                Integer.class, submission)).containsExactly(1, 2, 3, 4, 5, 6);

        rescans.queueUpgrade("scanner-after");
        var job = rescans.claim().getFirst();
        assertThat(job.targetToolVersion()).isEqualTo("scanner-after");
        var red = TrustCheckReport.ok(PluginScanVerdict.RED, List.of(), List.of("TEST_RED"), Map.of(),
                "red-fingerprint", "scanner-after", 2, 1);
        rescans.complete(job, red, decision.judge(red));

        assertThat(jdbc.queryForObject("SELECT status FROM plugin WHERE id = ?", String.class, plugin)).isEqualTo("HIDDEN");
        assertThat(jdbc.queryForObject("SELECT verdict FROM plugin_scan_report WHERE id = ?", String.class, initialReport))
                .isEqualTo("clear");
        assertThat(jdbc.queryForList("SELECT attempt_no FROM plugin_scan_report WHERE plugin_submission_id = ? ORDER BY attempt_no",
                Integer.class, submission)).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(jdbc.queryForObject("""
                SELECT detail_json::text FROM audit_log
                WHERE action = 'PLUGIN_AUTO_HIDDEN_SCAN_DRIFT' AND target_id = ?
                """, String.class, version)).contains("1.0.0", "clear", "red", "TEST_RED", "/api/v1/plugins/scan-reports/");
        assertThat(index.loadIndexablePlugins(100).entries()).noneMatch(entry -> entry.plugin().getId().equals(plugin));

        Long redReport = jdbc.queryForObject("SELECT scan_report_id FROM plugin_version WHERE id = ?", Long.class, version);
        var actor = new PluginGovernanceService.Actor(PluginVisibilityActor.of("test-admin", Set.of(), true), true);
        var request = new AuditRequestContext("127.0.0.1", "test");
        assertThat(scanGovernance.changeWaiver(redReport, true, "manual scoped review", actor, request).waived()).isTrue();
        governance.lifecycle("t17-scan", "t17-probe", PluginGovernanceService.LifecycleAction.RESTORE,
                "MANUAL", actor, request);
        jdbc.execute("ALTER TABLE user_notification ADD CONSTRAINT t17_probe_delivery_failure CHECK (user_id <> 't17-author')");
        var revoked = scanGovernance.changeWaiver(redReport, false, "revoke and re-evaluate", actor, request);

        assertThat(revoked.affectedVersions()).containsExactly("1.0.0");
        assertThat(revoked.notificationsSent()).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM plugin WHERE id = ?", String.class, plugin)).isEqualTo("HIDDEN");
        assertThat(jdbc.queryForList("""
                SELECT user_id FROM user_notification WHERE category = 'PLUGIN_WAIVER_REVOKED' AND entity_id = ?
                """, String.class, version)).containsExactly("test-admin");
        assertThat(jdbc.queryForObject("""
                SELECT detail_json ->> 'notifyFailed' FROM audit_log
                WHERE action = 'PLUGIN_WAIVER_REVOKED' AND target_id = ?
                """, String.class, redReport)).isEqualTo("true");
    }
}
