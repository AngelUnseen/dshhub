package com.iflytek.dshhub.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.auth.policy.RouteSecurityPolicyRegistry;
import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionRetryPolicy;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionStatus;
import com.iflytek.dshhub.domain.plugin.PluginTrustScanPort;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionStatus;
import com.iflytek.dshhub.domain.shared.exception.DomainConflictException;
import com.iflytek.dshhub.dto.PluginDashboardItemResponse;
import com.iflytek.dshhub.dto.PluginPublishRetryRequest;
import com.iflytek.dshhub.dto.ReviewTaskResponse;
import com.iflytek.dshhub.infra.jpa.JpaPluginVersionRepository;
import com.iflytek.dshhub.service.plugin.PluginPackageMaterializer;
import com.iflytek.dshhub.service.plugin.PluginSubmissionStateService;
import com.iflytek.dshhub.service.plugin.StagedPackage;
import com.iflytek.dshhub.task.plugin.PluginSubmissionWorker;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.jpa.repository.Query;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * T13 QA 独立验证探针（fresh eyes，tasks.md T13 / PRD §11 验收 16/17 / design §4.6、§5.2）。
 *
 * <p>不复用工程师测试的夹具与断言，独立钉住六条验收证据：
 * <ol>
 *   <li><b>S20 DTO 黑名单</b>：审核面四类 DTO 与响应记录不带发布状态五字段；「我的插件」
 *       投影只放行 {@code awaitingPublishVersion}/{@code publishError} 两列（作者视角）；
 *       </li>
 *   <li><b>worker 出队谓词</b>逐条对照 design §4.6（来源白名单 zip/folder、时间、状态、
 *       排序、limit，且永不收 {@code PUBLISHING} 与 npm/git）；</li>
 *   <li><b>状态机不变量</b>：approve 必带 {@code next_attempt_at}；npm/git 直上后
 *       {@code LISTED} 不残留重试线索（coherence 约束语义）；REJECTED 终态无撤销边；
 *       免审终停退回 {@code SCAN_PASSED} 且不带重试线索；可重试失败绝不写 {@code publish_error}；</li>
 *   <li><b>停机提交收敛</b>：{@code PUBLISH_FAILED} 的提交在重试成功后收敛为 {@code LISTED}；</li>
 *   <li><b>4xx 脱敏</b>：私服响应里的内部地址/凭据绝不落 {@code publish_error}，只落稳定错误码；</li>
 *   <li><b>鉴权与文案</b>：RETRY 端点必须 authenticated（匿名 401 语义），四语言固定文案
 *       与禁词门禁。</li>
 * </ol>
 */
class PluginPublishChainQaProbeTest {

    private static final Set<String> S20_BANNED = Set.of("publishState", "published",
            "publishAttempt", "publishError", "nextAttemptAt");
    private static final String FIXED_NOT_LISTED = "该版本尚未上架，通过后才会进入插件市场与索引";

    // ---------- 1. S20 DTO 黑名单 ----------

    @Test
    @DisplayName("S20：审核面 DTO（队列/详情/approve/reject/请求体）不带五个发布状态字段")
    void reviewFaceDtosCarryNoPublishStateFields() {
        for (Class<?> record : List.of(ReviewTaskResponse.class,
                ReviewTaskResponse.PluginVersionReview.class, PluginPublishRetryRequest.class)) {
            for (var component : record.getRecordComponents()) {
                assertThat(component.getName())
                        .as("%s must not expose %s on the review face", record.getSimpleName(),
                                component.getName())
                        .isNotIn(S20_BANNED);
            }
        }
    }

    @Test
    @DisplayName("S20：作者面投影只放行 awaitingPublishVersion/publishError，重试细节不下发")
    void dashboardProjectionOnlyExposesTheAuthorFacingPublishColumns() {
        List<String> names = java.util.Arrays.stream(PluginDashboardItemResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
        assertThat(names).contains("awaitingPublishVersion", "publishError");
        // 作者需要"卡在哪、能不能重试"，publishAttempt/nextAttemptAt 等队列内部细节不下发。
        assertThat(names).doesNotContain("publishState", "published", "publishAttempt", "nextAttemptAt");
    }

    // ---------- 2. worker 出队谓词 ----------

    @Test
    @DisplayName("出队 SQL 谓词逐条对照 design §4.6：来源白名单、到期时间、队列态、排序、limit")
    void dequeuePredicateMatchesTheDesign() throws NoSuchMethodException {
        String sql = dequeueQuery("findPublishQueued");

        assertThat(sql).contains("next_attempt_at <= :now");
        assertThat(sql).contains("submission_source in ('zip', 'folder')");
        assertThat(sql).contains("status = 'APPROVED'");
        // 免审失败退回 SCAN_PASSED 的行只有手动重试（next_attempt_at 非空）才回队列；
        // 新扫描通过的 SCAN_PASSED 行不带该列，绝不会被 worker 领走。
        assertThat(sql).contains("status = 'SCAN_PASSED' and next_attempt_at is not null");
        assertThat(sql).contains("order by next_attempt_at asc");
        assertThat(sql).contains("limit :limit");
        // PUBLISHING 从不持久化（约束所迫），谓词不得收它；npm/git 不经代发。
        assertThat(sql).doesNotContain("PUBLISHING");
        assertThat(sql).doesNotContain("'npm'");
        assertThat(sql).doesNotContain("'git'");
    }

    @Test
    @DisplayName("「我的插件」待上架投影只取上传型来源的 APPROVED/SCAN_PASSED")
    void awaitingPublicationProjectionOnlyCoversUploadSources() throws NoSuchMethodException {
        var method = JpaPluginVersionRepository.class.getMethod("findAwaitingPublicationByPluginIdIn",
                List.class);
        Query query = method.getAnnotation(Query.class);
        assertThat(query).isNotNull();
        String jpql = query.value();
        assertThat(jpql).contains("'zip', 'folder'");
        assertThat(jpql).contains("PluginVersionStatus.APPROVED");
        assertThat(jpql).contains("PluginVersionStatus.SCAN_PASSED");
        assertThat(jpql).doesNotContain("LISTED", "REVIEW_PENDING", "PUBLISHING", "REJECTED");
    }

    // ---------- 3. 状态机不变量 ----------

    @Test
    @DisplayName("approve 必带 next_attempt_at；npm/git 直上 LISTED 后无重试残留（coherence 语义）")
    void approvalEntersTheQueueAndDirectListingLeavesNoRetryResidue() {
        PluginVersion zipVersion = newVersion(PluginSubmissionSource.ZIP);
        zipVersion.markAwaitingReview();
        zipVersion.markApproved("reviewer-1");
        assertThat(zipVersion.getStatus()).isEqualTo(PluginVersionStatus.APPROVED);
        assertThat(zipVersion.getNextAttemptAt()).isNotNull();

        // npm/git 审核 → 同事务直接 LISTED：APPROVED 不落库，重试线索必须清空，
        // 否则 ck_plugin_version_publish_retry_coherence 会拒绝这行。
        PluginVersion npmVersion = newVersion(PluginSubmissionSource.NPM);
        npmVersion.markAwaitingReview();
        npmVersion.markApproved("reviewer-1");
        npmVersion.markListed(Instant.now().toEpochMilli());
        assertThat(npmVersion.getStatus()).isEqualTo(PluginVersionStatus.LISTED);
        assertThat(npmVersion.getNextAttemptAt()).isNull();
        assertThat(npmVersion.getPublishError()).isNull();
    }

    @Test
    @DisplayName("REJECTED 是终态：拒绝后任何复活边都不可达（无撤包、无重新审核）")
    void rejectedIsTerminalWithNoUnRejectEdge() {
        PluginVersion version = newVersion(PluginSubmissionSource.ZIP);
        version.markAwaitingReview();
        version.reject("PLUGIN_REVIEW_REJECTED");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.REJECTED);
        assertThat(version.getPublishError()).isNull();

        assertThatThrownBy(() -> version.markApproved("reviewer-1"))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(version::markAwaitingReview)
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> version.markListed(Instant.now().toEpochMilli()))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> version.queuePublishRetry("author"))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("可重试失败绝不写 publish_error（自动链不能被停机标记掐断）；免审终停退回 SCAN_PASSED 且无重试线索")
    void retryableFailureNeverStopsTheChainAndExemptTerminalFallsBackCleanly() {
        PluginVersion version = newVersion(PluginSubmissionSource.ZIP);
        version.markAwaitingReview();
        version.markApproved("reviewer-1");

        version.schedulePublishRetry(Instant.now().plusSeconds(4));
        assertThat(version.getPublishAttempt()).isEqualTo(1);
        assertThat(version.getPublishError()).isNull();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.APPROVED);
        assertThat(version.getNextAttemptAt()).isNotNull();

        // 免审空间走 PUBLISHING → 失败终停：SCAN_PASSED + next_attempt_at 置 null，
        // 等"手动重试"而非自动重发（design §5.2 的 PUBLISHING → SCAN_PASSED 边）。
        PluginVersion exempt = newVersion(PluginSubmissionSource.ZIP);
        exempt.markPublishing();
        exempt.markPublishStopped("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
        assertThat(exempt.getStatus()).isEqualTo(PluginVersionStatus.SCAN_PASSED);
        assertThat(exempt.getNextAttemptAt()).isNull();
        assertThat(exempt.getPublishError()).isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
    }

    // ---------- 4. 停机提交收敛 ----------

    @Test
    @DisplayName("PUBLISH_FAILED 的提交在重试成功后收敛为 LISTED（手动重试成功路径）")
    void failedPublicationConvergesToListedWhenTheRetrySucceeds() {
        PluginSubmission submission = new PluginSubmission(1L, "user-1",
                PluginSubmissionSource.ZIP, "demo", "1.0.0");
        submission.toMaterializing();
        submission.toScanning();
        submission.toPublishing(31L, 41L);
        submission.failTerminal("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED", "plugin.error.registryPublishFailed");
        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.PUBLISH_FAILED);

        submission.convergeToListed(31L, 41L);
        assertThat(submission.getStatus()).isEqualTo(PluginSubmissionStatus.LISTED);
    }

    // ---------- 5. 4xx 脱敏 ----------

    @Test
    @DisplayName("4xx 不可重试：publish_error 只落稳定错误码，内部地址与凭据不外泄")
    void publishErrorIsSanitizedToTheStableErrorCode() {
        PluginSubmissionStateService state = Mockito.mock(PluginSubmissionStateService.class);
        PluginPackageMaterializer materializer = Mockito.mock(PluginPackageMaterializer.class);
        NpmRegistryPort registry = Mockito.mock(NpmRegistryPort.class);
        PluginSubmissionWorker worker = new PluginSubmissionWorker(state, materializer,
                Mockito.mock(PluginTrustScanPort.class), new PluginScanDecision(), registry,
                new PluginSubmissionRetryPolicy(5), 20);

        PluginVersion version = approvedQueueRow();
        PluginSubmission submission = zipSubmission();
        when(state.findSubmissionByVersion(77L)).thenReturn(Optional.of(submission));
        when(state.claimBatch(any(), anyInt())).thenReturn(List.of());
        when(state.findPublishQueuedVersions(any(Instant.class), anyInt()))
                .thenReturn(List.of(version));
        var staged = new StagedPackage(7L, "demo", "1.0.0", PluginSourceType.NPM,
                PluginSubmissionSource.ZIP, null, "staged-package", 7L, "sha512-value",
                null, null, Map.of(), null, null, null);
        when(materializer.materialize(submission)).thenReturn(staged);
        Mockito.doThrow(new PluginApiException("PLUGIN_NPM_UNAUTHORIZED", "plugin.error.npmUnauthorized"))
                .when(registry).publish(any(), eq("demo"), eq("1.0.0"));

        worker.runOnce();

        // 脱敏的最终防线在 worker.sanitized（只取 errorCode）：落库口径不含 URL/userinfo/
        // password 形态的片段，也不含私服响应体。
        ArgumentCaptor<String> stored = ArgumentCaptor.forClass(String.class);
        verify(state).markQueuedVersionFailed(eq(77L), stored.capture());
        assertThat(stored.getValue()).isEqualTo("PLUGIN_NPM_UNAUTHORIZED")
                .doesNotContain("://")
                .doesNotContain("password")
                .doesNotContain("Basic ");
    }

    // ---------- 6. 鉴权与文案 ----------

    @Test
    @DisplayName("RETRY 端点必须 authenticated；两段通配覆盖任意 ns/slug/version")
    void retryEndpointRequiresASession() {
        RouteSecurityPolicyRegistry registry = new RouteSecurityPolicyRegistry();
        assertThat(registry.accessLevel("POST",
                "/api/v1/plugins/team/demo/versions/1.0.0/publish"))
                .isEqualTo(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);
        assertThat(registry.accessLevel("POST",
                "/api/v1/plugins/org-a/pkg-b/versions/2.3.4-beta.1/publish"))
                .isEqualTo(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);
    }

    @Test
    @DisplayName("四语言固定文案与重试键齐平；locale 不出现 代发/内部源/私服")
    void localeParityAndForbiddenWords() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        Path locales = repoRoot().resolve("web/src/i18n/locales");
        List<String> languages = List.of("zh", "en", "ko", "ru");
        for (String language : languages) {
            JsonNode root = mapper.readTree(Files.readString(
                    locales.resolve(language + ".json")));
            JsonNode review = root.path("plugin").path("review");
            assertThat(review.path("notListed").asText()).as("%s notListed", language).isNotBlank();
            assertThat(review.path("awaitingPublish").asText()).as("%s awaitingPublish", language).isNotBlank();
            assertThat(review.path("awaitingPublishReason").asText()).as("%s awaitingPublishReason", language)
                    .isNotBlank();
            assertThat(review.path("publishRetry").asText()).as("%s publishRetry", language).isNotBlank();
            assertThat(root.path("plugin").path("error").path("publishNotRetryable").asText())
                    .as("%s publishNotRetryable", language).isNotBlank();
        }
        // PRD v2.21 定稿文案逐字符比对（zh）。
        assertThat(mapper.readTree(Files.readString(locales.resolve("zh.json")))
                .path("plugin").path("review").path("notListed").asText()).isEqualTo(FIXED_NOT_LISTED);
        // 用户可见表面不得出现平台内部动作/通道说法（S20）。
        for (String language : languages) {
            String json = Files.readString(locales.resolve(language + ".json"));
            assertThat(json).as("%s locale leaks internal wording", language)
                    .doesNotContain("代发", "内部源", "私服");
        }
    }

    // ---------- 夹具 ----------

    private static Path repoRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static String dequeueQuery(String method) throws NoSuchMethodException {
        Query query = JpaPluginVersionRepository.class.getMethod(method, Instant.class, int.class)
                .getAnnotation(Query.class);
        assertThat(query).as("findPublishQueued must declare its native SQL explicitly").isNotNull();
        return query.value();
    }

    private static PluginVersion newVersion(PluginSubmissionSource source) {
        return new PluginVersion(31L, "1.0.0", PluginSourceType.NPM, source, "author");
    }

    private static PluginVersion approvedQueueRow() {
        PluginVersion version = newVersion(PluginSubmissionSource.ZIP);
        ReflectionTestUtils.setField(version, "id", 77L);
        version.markAwaitingReview();
        version.markApproved("reviewer-1");
        return version;
    }

    private static PluginSubmission zipSubmission() {
        PluginSubmission submission = new PluginSubmission(7L, "author",
                PluginSubmissionSource.ZIP, "demo", "1.0.0");
        ReflectionTestUtils.setField(submission, "id", 7L);
        return submission;
    }
}
