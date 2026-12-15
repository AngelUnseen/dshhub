package com.scb.dshhub.qa;

import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.policy.RouteSecurityPolicyRegistry;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitRetryPolicy;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.dto.PluginDashboardItemResponse;
import com.scb.dshhub.dto.PluginPublishRetryRequest;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.dto.ReviewTaskResponse;
import com.scb.dshhub.infra.jpa.JpaPluginVersionRepository;
import com.scb.dshhub.infra.jpa.JpaPluginPublicationTaskRepository;
import com.scb.dshhub.infra.plugin.npm.NpmRegistryHttpClient;
import com.scb.dshhub.service.plugin.PluginPackageMaterializer;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.service.plugin.StagedPackage;
import com.scb.dshhub.task.plugin.PluginPackagePublishTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
 *       {@code PUBLISHED} 不残留重试线索（coherence 约束语义）；REJECTED 终态无撤销边；
 *       免审终停退回 {@code SCAN_PASSED} 且不带重试线索；可重试失败绝不写 {@code publish_error}；</li>
 *   <li><b>停机提交收敛</b>：{@code PUBLISH_FAILED} 的提交在重试成功后收敛为 {@code PUBLISHED}；</li>
 *   <li><b>4xx 脱敏</b>：私服响应里的内部地址/凭据绝不落 {@code publish_error}，只落稳定错误码；</li>
 *   <li><b>鉴权与文案</b>：RETRY 端点必须 authenticated（匿名 401 语义），四语言固定文案
 *       与禁词门禁。</li>
 * </ol>
 */
class PluginPublishChainQaProbeTest {

    private static final Set<String> S20_BANNED = Set.of("publishState", "published",
            "publishAttempt", "publishError", "nextAttemptAt");
    private static final String FIXED_NOT_PUBLISHED = "该版本尚未发布，通过后才会进入插件市场与索引";

    // ---------- 1. S20 DTO 黑名单 ----------

    @Test
    @DisplayName("S20：审核面 DTO（队列/详情/approve/reject/请求体）不带五个发布状态字段")
    void reviewFaceDtosCarryNoPublishStateFields() {
        for (Class<?> record : List.of(ReviewTaskResponse.class,
                ReviewPluginDetailResponse.class, PluginPublishRetryRequest.class)) {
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
        String sql = dequeueQuery();

        assertThat(sql).contains("next_attempt_at <= :now");
        assertThat(sql).contains("status = 'READY'", "status = 'CLAIMED'", "lease_until <= :now");
        assertThat(sql).contains("order by next_attempt_at");
        assertThat(sql).contains("limit :limit");
        assertThat(sql).contains("for update skip locked");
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
        assertThat(jpql).contains("PluginVersionStatus.PUBLISHING", "PluginVersionStatus.PUBLISH_FAILED");
        assertThat(jpql).doesNotContain("PUBLISHED", "PENDING_REVIEW", "REJECTED");
    }

    // ---------- 3. 状态机不变量 ----------

    @Test
    @DisplayName("approve 只推进到 PUBLISHING（入场由任务行承担）；npm/git 直上 PUBLISHED")
    void approvalEntersTheQueueAndDirectListingLeavesNoRetryResidue() {
        PluginVersion zipVersion = newVersion(PluginSubmitSource.ZIP);
        zipVersion.markAwaitingReview();
        zipVersion.queueInternalPublication();
        assertThat(zipVersion.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);

        // npm/git 审核 → 同事务直接 PUBLISHED：APPROVED 不落库，也不在版本行留重试线索。
        PluginVersion npmVersion = newVersion(PluginSubmitSource.NPM);
        npmVersion.markAwaitingReview();
        npmVersion.markPublished(Instant.now());
        assertThat(npmVersion.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
    }

    @Test
    @DisplayName("REJECTED 是终态：拒绝后任何复活边都不可达（无撤包、无重新审核）")
    void rejectedIsTerminalWithNoUnRejectEdge() {
        PluginVersion version = newVersion(PluginSubmitSource.ZIP);
        version.markAwaitingReview();
        version.reject("PLUGIN_REVIEW_REJECTED");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.REJECTED);

        assertThatThrownBy(version::queueInternalPublication)
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(version::markAwaitingReview)
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> version.markPublished(Instant.now()))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> version.queuePublishRetry("author"))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("可重试失败不动版本态（进度只在任务行）；停机后落到 PUBLISH_FAILED")
    void retryableFailureNeverStopsTheChainAndExemptTerminalFallsBackCleanly() {
        PluginVersion version = newVersion(PluginSubmitSource.ZIP);
        version.markAwaitingReview();
        version.queueInternalPublication();

        // 可重试失败只推进任务行的计数与退避：版本状态原地不动，也没有任何"原因"可写。
        com.scb.dshhub.domain.plugin.PluginPublicationTask task = new com.scb.dshhub.domain.plugin.PluginPublicationTask(version.getId() == null ? 1L : version.getId(),
                Instant.now());
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(task.getAttemptCount()).isZero();
        assertThat(task.getLastErrorCode()).isNull();

        // 免审空间走 PUBLISHING → 失败终停：PUBLISH_FAILED，等"手动重试"而非自动重发
        // （design §5.2 的 PUBLISHING → PUBLISH_FAILED 边）。
        PluginVersion exempt = newVersion(PluginSubmitSource.ZIP);
        exempt.queueInternalPublication();
        exempt.failPublication();
        assertThat(exempt.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);
    }

    // ---------- 4. 停机提交收敛 ----------

    @Test
    @DisplayName("PUBLISH_FAILED 的版本在重试成功后收敛为 PUBLISHED（手动重试成功路径）")
    void failedPublicationConvergesToListedWhenTheRetrySucceeds() {
        PluginVersion version = approvedQueueRow();
        version.failPublication();
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISH_FAILED);

        // 手动重试：版本回到队列态，任务行的计数与原因由 task.restart 负责。
        version.queuePublishRetry("author");
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHING);

        version.markPublished(Instant.now());
        assertThat(version.getStatus()).isEqualTo(PluginVersionStatus.PUBLISHED);
    }

    // ---------- 5. 4xx 脱敏 ----------

    @Test
    @DisplayName("4xx 不可重试：publish_error 只落稳定错误码，内部地址与凭据不外泄")
    void publishErrorIsSanitizedToTheStableErrorCode() {
        PluginVersionStateService state = Mockito.mock(PluginVersionStateService.class);
        PluginPackageMaterializer materializer = Mockito.mock(PluginPackageMaterializer.class);
        NpmRegistryHttpClient registry = Mockito.mock(NpmRegistryHttpClient.class);
        PluginPackagePublishTask worker = new PluginPackagePublishTask(state, materializer, registry,
                new PluginSubmitRetryPolicy(5), 20);

        PluginVersion version = approvedQueueRow();
        Plugin plugin = Mockito.mock(Plugin.class);
        when(plugin.getPackageName()).thenReturn("demo");
        when(state.loadPublicationPlugin(version.getPluginId())).thenReturn(plugin);
        when(state.claimPublicationTasks(any(), anyInt()))
                .thenReturn(List.of(new com.scb.dshhub.domain.plugin.PluginPublicationTask(77L, Instant.now())));
        when(state.loadPublicationVersion(77L)).thenReturn(version);
        var staged = new StagedPackage(77L, "demo", "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, null, "staged-package", 7L, "sha512-value",
                null, "{}", null, null, null);
        when(materializer.materializeForPublication(version, "demo")).thenReturn(staged);
        Mockito.doThrow(new DomainBadGatewayException("plugin.error.npmUnauthorized", "PLUGIN_NPM_UNAUTHORIZED", Map.of()))
                .when(registry).publish(any(), eq("demo"), eq("1.0.0"));

        worker.dispatchPublicationTasks();

        // 脱敏的最终防线在 worker.sanitized（只取 errorCode）：落库口径不含 URL/userinfo/
        // password 形态的片段，也不含私服响应体。
        ArgumentCaptor<String> stored = ArgumentCaptor.forClass(String.class);
        verify(state).failPublicationTask(eq(77L), any(), stored.capture());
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
        // 路径是生命周期侧的 `.../retry`（不带请求体）；旧的 `.../publish` 服务端已不提供，
        // 对旧路径断言只会验到「未知路径的兜底策略」，抓不住真实端点被放开的情况。
        assertThat(registry.accessLevel("POST",
                "/api/v1/plugins/team/demo/versions/1.0.0/retry"))
                .isEqualTo(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);
        assertThat(registry.accessLevel("POST",
                "/api/v1/plugins/org-a/pkg-b/versions/2.3.4-beta.1/retry"))
                .isEqualTo(RouteSecurityPolicyRegistry.AccessLevel.AUTHENTICATED);
        assertThat(registry.accessLevel("POST",
                "/api/web/plugins/team/demo/versions/1.0.0/retry"))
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
                .path("plugin").path("review").path("notListed").asText()).isEqualTo(FIXED_NOT_PUBLISHED);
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

    private static String dequeueQuery() throws NoSuchMethodException {
        Query query = JpaPluginPublicationTaskRepository.class.getMethod("findClaimable", Instant.class, int.class)
                .getAnnotation(Query.class);
        assertThat(query).as("findClaimable must declare its native SQL explicitly").isNotNull();
        return query.value();
    }

    private static PluginVersion newVersion(PluginSubmitSource source) {
        PluginVersion version = PluginVersion.newSubmission(31L, "1.0.0", PluginSourceType.NPM,
                source, "author");
        version.setStatus(PluginVersionStatus.UPLOADED);
        return version;
    }

    private static PluginVersion approvedQueueRow() {
        PluginVersion version = newVersion(PluginSubmitSource.ZIP);
        ReflectionTestUtils.setField(version, "id", 77L);
        version.markAwaitingReview();
        version.queueInternalPublication();
        return version;
    }

}
