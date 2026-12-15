package com.scb.dshhub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.controller.portal.ReviewController;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.dto.ReviewTaskResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.GovernanceWorkflowAppService;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;

class PluginReviewResponseTest {
    enum Surface { QUEUE, DETAIL, PLUGIN_DETAIL, APPROVE, REJECT }

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final GovernanceWorkflowAppService workflow = mock(GovernanceWorkflowAppService.class);
    private final ReviewController controller = new ReviewController(workflow,
            new ApiResponseFactory(new StaticMessageSource(), Clock.systemUTC(), mock(RequestIdAccessor.class)));

    @ParameterizedTest
    @EnumSource(Surface.class)
    void serializedPluginReviewResponsesDoNotExposePublishState(Surface surface) {
        ReviewTaskResponse task = new ReviewTaskResponse(
                91L, null, "team", null, "1.0.0", "PENDING", "author", "Author",
                null, null, null, null, null, "PLUGIN_VERSION", 21L, 31L, "example-plugin");
        // 审核详情不再内联扫描证据（只有可见性变更单带一个派生状态）。
        var review = new ReviewPluginDetailResponse(
                new ReviewPluginDetailResponse.PluginProfile(21L, "team", "example-plugin", "@team/example-plugin",
                        "Example plugin", "Summary", "PUBLIC", null),
                "1.0.0", 42L, "PENDING", null, null, null, null,
                "/api/v1/reviews/91/download", null, null, null);
        Object response = switch (surface) {
            case QUEUE -> {
                when(workflow.listReviewQueue("PENDING", null, "", null, null, 0, 20, "DESC", "author", Map.of()))
                        .thenReturn(new PageResponse<>(List.of(task), 1, 0, 20));
                yield controller.listReviews("PENDING", null, "", null, null, 0, 20, "DESC", "author", Map.of());
            }
            case DETAIL -> {
                when(workflow.getReviewDetail(91L, "author", Map.of()))
                        .thenReturn(task);
                yield controller.getReviewDetail(91L, "author", Map.of());
            }
            case PLUGIN_DETAIL -> {
                when(workflow.getReviewPluginDetail(91L, "author", Map.of())).thenReturn(review);
                yield controller.getReviewPluginDetail(91L, "author", Map.of());
            }
            case APPROVE -> {
                when(workflow.approveReview(eq(91L), eq(null), eq("author"), eq(Map.of()), any()))
                        .thenReturn(task);
                yield controller.approveReview(91L, null, "author", Map.of(), new MockHttpServletRequest());
            }
            case REJECT -> {
                when(workflow.rejectReview(eq(91L), eq(null), eq("author"), eq(Map.of()), any()))
                        .thenReturn(task);
                yield controller.rejectReview(91L, null, "author", Map.of(), new MockHttpServletRequest());
            }
        };

        var data = mapper.valueToTree(response).path("data");
        assertThat(data.isObject()).isTrue();
        for (String field : List.of("isAuthor", "canReviewReasonCode", "canViewStagedFiles")) {
            assertThat(data.findValue(field)).as("%s exposes %s", surface, field).isNull();
        }
        if (surface == Surface.APPROVE || surface == Surface.REJECT) {
            assertThat(data.size()).isEqualTo(1);
            assertThat(data.path("status").asText()).isEqualTo(task.status());
        }
        if (surface == Surface.DETAIL) {
            assertThat(data.has("pluginVersion")).isFalse();
            assertThat(data.path("subjectType").asText()).isEqualTo("PLUGIN_VERSION");
        }
        if (surface == Surface.PLUGIN_DETAIL) {
            assertThat(data.path("versionId").asLong()).isEqualTo(42L);
        }
        for (String field : List.of("publishState", "published", "publishAttempt", "publishError", "nextAttemptAt")) {
            assertThat(data.findValue(field)).as("%s exposes %s", surface, field).isNull();
        }
    }
}
