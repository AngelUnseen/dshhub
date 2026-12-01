package com.iflytek.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginScanReportResponse;
import com.iflytek.dshhub.dto.PluginScanSummaryResponse;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import com.iflytek.dshhub.service.plugin.PluginScanSummaryService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

/**
 * 扫描两端点的控制器纪律（{@code design §7.1} / {@code §7.2}，{@code §16} S26 ③）。
 *
 * <p>三条断言：
 * <ol>
 *   <li>匿名摘要端点只回 {@code scanStatus} 且带 {@code no-store}；</li>
 *   <li>任何未命中都映射成 <b>404</b>（含范围外用户），不泄漏存在性；</li>
 *   <li>治理端点的 403 与 404 分开映射，且调用方投影把治理身份一起传下去
 *       （只传成员集合会让空间 ADMIN 看不了私有插件）。</li>
 * </ol>
 */
class PluginSecurityScanControllerTest {

    private final PluginScanSummaryService scanSummaryService = mock(PluginScanSummaryService.class);
    private final PluginSecurityScanController controller =
            new PluginSecurityScanController(scanSummaryService, responseFactory());

    private final PlatformPrincipal principal = new PlatformPrincipal("user-1", "user-1",
            "user-1@example.com", null, "github", Set.of("SUPER_ADMIN"));

    @BeforeEach
    void resetStubs() {
        org.mockito.Mockito.reset(scanSummaryService);
    }

    @Test
    @DisplayName("匿名摘要：200 + no-store + 只有一个 scanStatus")
    void securityScanReturnsOnlyScanStatus() {
        when(scanSummaryService.userSummary(eq("team-a"), eq("hello"), eq("1.1.0"), any()))
                .thenReturn(PluginQueryService.Lookup.found(PluginScanSummaryResponse.succeeded()));

        ResponseEntity<ApiResponse<PluginScanSummaryResponse>> response =
                controller.securityScan("team-a", "hello", "1.1.0", null, Map.of());

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data().scanStatus())
                .isEqualTo(PluginScanSummaryResponse.SUCCEEDED);
    }

    @Test
    @DisplayName("匿名摘要：无成功报告 / 范围外用户 → 404，不是 403")
    void securityScanMapsEveryMissToNotFound() {
        when(scanSummaryService.userSummary(eq("team-a"), eq("hello"), eq("1.1.0"), any()))
                .thenReturn(PluginQueryService.Lookup.notFound());

        DomainNotFoundException error = catchThrowableOfType(
                () -> controller.securityScan("team-a", "hello", "1.1.0", null, Map.of()),
                DomainNotFoundException.class);

        assertThat(error).isNotNull();
    }

    @Test
    @DisplayName("调用方投影同时带成员与治理身份（漏了 admin 集合会让空间 ADMIN 拿到 403）")
    void actorProjectionCarriesMembershipAndGovernance() {
        when(scanSummaryService.userSummary(eq("team-a"), eq("hello"), eq("1.1.0"), any()))
                .thenReturn(PluginQueryService.Lookup.notFound());

        // 未命中会抛 404：本用例只关心"传下去的投影长什么样"，因此显式接住这个异常。
        catchThrowableOfType(
                () -> controller.securityScan("team-a", "hello", "1.1.0", principal,
                        Map.of(42L, NamespaceRole.ADMIN, 43L, NamespaceRole.MEMBER)),
                DomainNotFoundException.class);

        ArgumentCaptor<PluginVisibilityActor> captor = ArgumentCaptor.forClass(PluginVisibilityActor.class);
        verify(scanSummaryService).userSummary(eq("team-a"), eq("hello"), eq("1.1.0"), captor.capture());
        PluginVisibilityActor actor = captor.getValue();
        assertThat(actor.id()).isEqualTo("user-1");
        assertThat(actor.memberNamespaceIds()).containsExactlyInAnyOrder(42L, 43L);
        assertThat(actor.adminNamespaceIds()).containsExactly(42L);
        assertThat(actor.superAdmin()).isTrue();
    }

    @Test
    @DisplayName("治理面：200 + 完整证据 + no-store")
    void scanReportReturnsTheFullEvidence() {
        ObjectMapper objectMapper = new ObjectMapper();
        PluginScanReportResponse evidence = new PluginScanReportResponse(9L, 501L, 77L, 1, "SUCCESS",
                "red", objectMapper.createArrayNode(), objectMapper.createArrayNode(),
                objectMapper.createObjectNode(), objectMapper.createObjectNode(), true,
                "dsh-trust-check@0.2.1", 2, "fp-abc", "sha512-value", 1200, null,
                Instant.parse("2026-12-02T09:00:00Z"));
        when(scanSummaryService.governanceReport(eq(9L), eq("user-1"), anySet(), anySet()))
                .thenReturn(PluginQueryService.Lookup.found(evidence));

        ResponseEntity<ApiResponse<PluginScanReportResponse>> response =
                controller.scanReport(9L, principal, Map.of(42L, NamespaceRole.MEMBER));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data().verdict()).isEqualTo("red");
        assertThat(response.getBody().data().reportTruncated()).isTrue();
    }

    @Test
    @DisplayName("治理面：403 与 404 分开映射")
    void scanReportSeparatesForbiddenFromNotFound() {
        when(scanSummaryService.governanceReport(eq(9L), any(), anySet(), anySet()))
                .thenReturn(PluginQueryService.Lookup.forbidden());
        when(scanSummaryService.governanceReport(eq(10L), any(), anySet(), anySet()))
                .thenReturn(PluginQueryService.Lookup.notFound());

        assertThat(catchThrowableOfType(() -> controller.scanReport(9L, principal, Map.of()),
                DomainForbiddenException.class)).isNotNull();
        assertThat(catchThrowableOfType(() -> controller.scanReport(10L, principal, Map.of()),
                DomainNotFoundException.class)).isNotNull();
    }

    private ApiResponseFactory responseFactory() {
        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("response.success.read", java.util.Locale.getDefault(), "ok");
        return new ApiResponseFactory(messageSource,
                Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
                new RequestIdAccessor());
    }
}
