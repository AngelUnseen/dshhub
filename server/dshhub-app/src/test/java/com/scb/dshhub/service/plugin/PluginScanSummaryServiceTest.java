package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginSubmit;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.scan.ScanReportStatus;
import com.scb.dshhub.dto.PluginScanReportResponse;
import com.scb.dshhub.dto.PluginScanSummaryResponse;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 扫描结论两个读取面的口径（design §7.1 匿名摘要、§7.2 治理侧完整证据，{@code §16} S26 ③）。
 *
 * <p>三条"故意做错就红"的断言：
 * <ol>
 *   <li><b>匿名面字段集逐键锁死</b>：序列化后的键集合必须<b>恰好</b>是
 *       {@code ["scanStatus"]}——多一个 {@code verdict} 就等于把 v2.20 ② 撤掉的披露又搬回用户侧；</li>
 *   <li><b>失败尝试不算"有结论"</b>：只有 {@code FAILED} 报告时必须 404，
 *       否则用户侧会看到一个"扫描过但没成功"的版本被当成已过闸门；</li>
 *   <li><b>治理面必须完整</b>：裁决 / 能力 / 红线 / 摘要 / 报告 / 截断标记 / 扫描器版本 /
 *       指纹 / sha512 一个都不能少，缺一个审核人就得去查库。</li>
 * </ol>
 */
class PluginScanSummaryServiceTest {

    @Test
    void versionReportUsesCurrentOwnerAndRequestedVersion() {
        givenVisiblePublicPlugin();
        Plugin plugin = plugin(true, PluginVisibility.PUBLIC);
        when(plugin.getOwnerId()).thenReturn("new-owner");
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "hello")).thenReturn(Optional.of(plugin));
        PluginVersion published = version(PluginVersionStatus.PUBLISHED);
        when(versions.findByPluginIdAndVersion(1L, "1.1.0"))
                .thenReturn(Optional.of(published));
        when(scanReports.findLatestSucceededByVersionId(VERSION_ID)).thenReturn(Optional.of(succeededReport(9L)));
        assertThat(service.managementReport("team-a", "hello", "1.1.0",
                PluginVisibilityActor.of("new-owner", Set.of(), false)).value().reportId()).isEqualTo(9L);
        assertThat(service.managementReport("team-a", "hello", "1.1.0",
                PluginVisibilityActor.of(SUBMITTER, Set.of(), false)).denial())
                .isEqualTo(PluginQueryService.Denial.FORBIDDEN);
        assertThat(service.managementReport("team-a", "hello", "1.1.0",
                PluginVisibilityActor.anonymous()).denial()).isEqualTo(PluginQueryService.Denial.FORBIDDEN);
    }

    private static final Instant NOW = Instant.parse("2026-12-02T09:00:00Z");
    private static final Long NAMESPACE_ID = 42L;
    private static final String SUBMITTER = "user-submitter";
    private static final Long VERSION_ID = 77L;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private NamespaceRepository namespaces;
    private PluginScanReportRepository scanReports;
    private PluginSubmitRepository submissions;
    private PluginScanSummaryService service;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        namespaces = mock(NamespaceRepository.class);
        scanReports = mock(PluginScanReportRepository.class);
        submissions = mock(PluginSubmitRepository.class);
        service = new PluginScanSummaryService(plugins, versions, namespaces, scanReports, submissions,
                new PluginNamespaceContexts(), objectMapper);
    }

    @Test
    @DisplayName("匿名面：存在成功报告 → 只回 scanStatus，键集合恰为一个字段")
    void userSummaryExposesOnlyScanStatus() throws Exception {
        givenVisiblePublicPlugin();
        when(scanReports.findLatestSucceededByVersionId(VERSION_ID))
                .thenReturn(Optional.of(succeededReport(9L)));

        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = service.userSummary(
                "team-a", "hello", "1.1.0", PluginVisibilityActor.anonymous());

        assertThat(lookup.isFound()).isTrue();
        assertThat(lookup.value().scanStatus()).isEqualTo(PluginScanSummaryResponse.SUCCEEDED);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(lookup.value()));
        assertThat(fieldNames(json)).containsExactly("scanStatus");
        // 反例清单：任何一个出现都等于把披露搬回用户侧。
        assertThat(json.has("verdict")).isFalse();
        assertThat(json.has("capabilities")).isFalse();
        assertThat(json.has("redLineCodes")).isFalse();
        assertThat(json.has("summary")).isFalse();
        assertThat(json.has("report")).isFalse();
        assertThat(json.has("toolVersion")).isFalse();
        assertThat(json.has("scannedAt")).isFalse();
    }

    @Test
    @DisplayName("匿名面：只有失败尝试 → 404（失败尝试不携带任何可展示结论）")
    void userSummaryIsNotFoundWhenOnlyFailuresExist() {
        givenVisiblePublicPlugin();
        when(scanReports.findLatestSucceededByVersionId(VERSION_ID)).thenReturn(Optional.empty());

        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = service.userSummary(
                "team-a", "hello", "1.1.0", PluginVisibilityActor.anonymous());

        assertThat(lookup.denial()).isEqualTo(PluginQueryService.Denial.NOT_FOUND);
    }

    @Test
    @DisplayName("匿名面：范围外用户 → 404（不是 403，不泄漏存在性）")
    void userSummaryIsNotFoundWhenTheCallerCannotViewThePlugin() {
        givenPlugin(PluginVisibility.PRIVATE);
        when(scanReports.findLatestSucceededByVersionId(VERSION_ID))
                .thenReturn(Optional.of(succeededReport(9L)));

        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = service.userSummary(
                "team-a", "hello", "1.1.0", PluginVisibilityActor.anonymous());

        assertThat(lookup.denial()).isEqualTo(PluginQueryService.Denial.NOT_FOUND);
    }

    @Test
    @DisplayName("匿名面：版本不在可见历史（待审 / 上架中）→ 404，不能借它探测审核进度")
    void userSummaryIsNotFoundForVersionsOutsideTheVisibleHistory() {
        givenPlugin(PluginVisibility.PUBLIC);
        PluginVersion pending = version(PluginVersionStatus.PENDING_REVIEW);
        when(versions.findByPluginId(1L)).thenReturn(List.of(pending));

        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = service.userSummary(
                "team-a", "hello", "1.1.0", PluginVisibilityActor.anonymous());

        assertThat(lookup.denial()).isEqualTo(PluginQueryService.Denial.NOT_FOUND);
    }

    @Test
    @DisplayName("匿名面：hidden=true 的 PUBLISHED 插件 → 404（公开扫描报告读路径排除隐藏插件）")
    void userSummaryIsNotFoundForHiddenPlugin() {
        Namespace namespace = namespace();
        Plugin hidden = plugin(false, PluginVisibility.PUBLIC);
        PluginVersion listed = version(PluginVersionStatus.PUBLISHED);
        PluginScanReport report = succeededReport(9L);
        when(hidden.isHidden()).thenReturn(true);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "hello")).thenReturn(Optional.of(hidden));
        when(versions.findByPluginId(1L)).thenReturn(List.of(listed));
        when(scanReports.findLatestSucceededByVersionId(VERSION_ID)).thenReturn(Optional.of(report));

        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = service.userSummary(
                "team-a", "hello", "1.1.0", PluginVisibilityActor.anonymous());

        assertThat(lookup.denial()).isEqualTo(PluginQueryService.Denial.NOT_FOUND);
    }

    @Test
    @DisplayName("匿名面：插件未上架 → 404")
    void userSummaryIsNotFoundWhenThePluginIsNotListed() {
        Namespace namespace = namespace();
        Plugin pending = plugin(false, PluginVisibility.PUBLIC);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "hello")).thenReturn(Optional.of(pending));

        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = service.userSummary(
                "team-a", "hello", "1.1.0", PluginVisibilityActor.anonymous());

        assertThat(lookup.denial()).isEqualTo(PluginQueryService.Denial.NOT_FOUND);
    }

    @Test
    @DisplayName("治理面：提交者拿到完整证据，键集合逐键锁死")
    void governanceReportReturnsEveryEvidenceField() throws Exception {
        PluginScanReport report = succeededReport(9L);
        PluginSubmit submission = submission();
        when(scanReports.findById(9L)).thenReturn(Optional.of(report));
        when(submissions.findById(501L)).thenReturn(Optional.of(submission));

        PluginQueryService.Lookup<PluginScanReportResponse> lookup = service.governanceReport(
                9L, SUBMITTER, Set.of(), Set.of("USER"));

        assertThat(lookup.isFound()).isTrue();
        PluginScanReportResponse value = lookup.value();
        assertThat(value.verdict()).isEqualTo("clear");
        assertThat(value.status()).isEqualTo("SUCCESS");
        assertThat(value.capabilities().get(0).asText()).isEqualTo("shell");
        assertThat(value.redLineCodes().isArray()).isTrue();
        assertThat(value.redLineCodes().size()).isZero();
        assertThat(value.summary().get("scored").asBoolean()).isTrue();
        assertThat(value.report().get("score").asInt()).isEqualTo(7);
        assertThat(value.reportTruncated()).isFalse();
        assertThat(value.toolVersion()).isEqualTo("dsh-trust-check@0.2.1");
        assertThat(value.schemaVersion()).isEqualTo(2);
        assertThat(value.fingerprint()).isEqualTo("fp-abc");
        assertThat(value.tarballSha512()).isEqualTo("sha512-value");
        assertThat(value.durationMs()).isEqualTo(1200);
        assertThat(value.errorMessage()).isNull();
        assertThat(value.attemptNo()).isEqualTo(1);
        assertThat(value.submissionId()).isEqualTo(501L);
        assertThat(value.versionId()).isEqualTo(VERSION_ID);
        assertThat(value.createdAt()).isEqualTo(NOW);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(value));
        assertThat(fieldNames(json)).containsExactlyInAnyOrder(
                "reportId", "submissionId", "versionId", "attemptNo", "status", "verdict",
                "capabilities", "redLineCodes", "summary", "report", "reportTruncated",
                "toolVersion", "schemaVersion", "fingerprint", "tarballSha512", "durationMs",
                "errorMessage", "createdAt");
        // 三处同源的计数与浏览数都不属于这份 DTO：它们各自有自己的面（S26 ④）。
        assertThat(json.has("promptCopyCount")).isFalse();
        assertThat(json.has("viewCount")).isFalse();
        assertThat(json.has("scanStatus")).isFalse();
    }

    @Test
    @DisplayName("治理面：空间成员与 SKILL_ADMIN 可读，无关用户 403")
    void governanceReportAppliesTheAccessMatrix() {
        PluginScanReport report = succeededReport(9L);
        PluginSubmit submission = submission();
        when(scanReports.findById(9L)).thenReturn(Optional.of(report));
        when(submissions.findById(501L)).thenReturn(Optional.of(submission));

        assertThat(service.governanceReport(9L, "user-member", Set.of(NAMESPACE_ID), Set.of("USER"))
                .isFound()).isTrue();
        assertThat(service.governanceReport(9L, "user-reviewer", Set.of(), Set.of("SKILL_ADMIN"))
                .isFound()).isTrue();
        assertThat(service.governanceReport(9L, "user-other", Set.of(7L), Set.of("USER")).denial())
                .isEqualTo(PluginQueryService.Denial.FORBIDDEN);
        assertThat(service.governanceReport(9L, null, Set.of(), Set.of()).denial())
                .isEqualTo(PluginQueryService.Denial.FORBIDDEN);
    }

    @Test
    @DisplayName("治理面：报告不存在 → 404（不合并成 403）")
    void governanceReportIsNotFoundForAMissingReport() {
        when(scanReports.findById(404L)).thenReturn(Optional.empty());

        assertThat(service.governanceReport(404L, SUBMITTER, Set.of(), Set.of()).denial())
                .isEqualTo(PluginQueryService.Denial.NOT_FOUND);
        assertThat(service.governanceReport(null, SUBMITTER, Set.of(), Set.of()).denial())
                .isEqualTo(PluginQueryService.Denial.NOT_FOUND);
    }

    @Test
    @DisplayName("治理面：坏 JSON 列只降级该字段，不让整份报告 500")
    void governanceReportDegradesUnparsableJson() {
        PluginScanReport report = succeededReport(9L);
        ReflectionTestUtils.setField(report, "capabilities", "not-json");
        PluginSubmit submission = submission();
        when(scanReports.findById(9L)).thenReturn(Optional.of(report));
        when(submissions.findById(501L)).thenReturn(Optional.of(submission));

        PluginQueryService.Lookup<PluginScanReportResponse> lookup = service.governanceReport(
                9L, SUBMITTER, Set.of(), Set.of());

        assertThat(lookup.isFound()).isTrue();
        assertThat(lookup.value().capabilities().isNull()).isTrue();
        assertThat(lookup.value().verdict()).isEqualTo("clear");
    }

    private void givenVisiblePublicPlugin() {
        givenPlugin(PluginVisibility.PUBLIC);
    }

    private void givenPlugin(PluginVisibility visibility) {
        // 桩必须"先造夹具、再 when(...)"：把 mock()/when() 塞进 thenReturn 的参数里，
        // Mockito 会把它当成一次嵌套 stubbing（UnfinishedStubbing），且报错位置具有误导性。
        Namespace namespace = namespace();
        Plugin plugin = plugin(true, visibility);
        PluginVersion listed = version(PluginVersionStatus.PUBLISHED);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "hello")).thenReturn(Optional.of(plugin));
        when(versions.findByPluginId(1L)).thenReturn(List.of(listed));
    }

    private Namespace namespace() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespace.getSlug()).thenReturn("team-a");
        when(namespace.getDisplayName()).thenReturn("Team A");
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        return namespace;
    }

    /** {@code listed} 是派生值 {@code isPublished()} 的桩：容器状态恒为 ACTIVE，上架与否另有依据。 */
    private Plugin plugin(boolean listed, PluginVisibility visibility) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getId()).thenReturn(1L);
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(plugin.getSlug()).thenReturn("hello");
        when(plugin.getPackageName()).thenReturn("dsh-plugin-hello");
        when(plugin.getStatus()).thenReturn(PluginStatus.ACTIVE);
        when(plugin.isPublished()).thenReturn(listed);
        when(plugin.getVisibility()).thenReturn(visibility);
        when(plugin.getCreatedBy()).thenReturn(SUBMITTER);
        return plugin;
    }

    private PluginVersion version(PluginVersionStatus status) {
        PluginVersion version = mock(PluginVersion.class);
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(1L);
        when(version.getVersion()).thenReturn("1.1.0");
        when(version.getStatus()).thenReturn(status);
        return version;
    }

    private PluginScanReport succeededReport(Long id) {
        PluginScanReport report = new PluginScanReport(501L, 1, ScanReportStatus.SUCCESS,
                PluginScanVerdict.CLEAR, "dsh-trust-check@0.2.1", 2);
        report.setPluginVersionId(VERSION_ID);
        report.setCapabilities("[\"shell\"]");
        report.setRedLineCodes("[]");
        report.setSummary("{\"scored\":true}");
        report.setReport("{\"score\":7}", false);
        report.setFingerprint("fp-abc");
        report.setTarballSha512("sha512-value");
        report.setDurationMs(1200);
        ReflectionTestUtils.setField(report, "id", id);
        ReflectionTestUtils.setField(report, "createdAt", NOW);
        return report;
    }

    private PluginSubmit submission() {
        PluginSubmit submission = mock(PluginSubmit.class);
        when(submission.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(submission.getSubmittedBy()).thenReturn(SUBMITTER);
        return submission;
    }

    private static List<String> fieldNames(JsonNode node) {
        Set<String> names = new HashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return List.copyOf(names);
    }
}
