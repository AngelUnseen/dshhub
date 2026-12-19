package com.scb.dshhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.review.ReviewService;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.suite.SkillSuiteActionContext;
import com.scb.dshhub.domain.suite.SkillSuiteLifecycleService;
import com.scb.dshhub.dto.ReviewTaskResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.GovernanceQueryRepository;
import com.scb.dshhub.repository.ReviewProgressQueryRepository;
import com.scb.dshhub.repository.ReviewQueueQueryRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

@ExtendWith(MockitoExtension.class)
class ReviewPortalAppServiceTest {

    @Mock private ReviewQueueQueryRepository reviewQueueQueryRepository;
    @Mock private com.scb.dshhub.domain.review.ReviewPermissionChecker reviewPermissionChecker;
    @Mock private ReviewService reviewService;
    @Mock private ReviewTaskRepository reviewTaskRepository;
    @Mock private NamespaceRepository namespaceRepository;
    @Mock private GovernanceQueryRepository governanceQueryRepository;
    @Mock private ReviewProgressQueryRepository reviewProgressQueryRepository;
    @Mock private RbacService rbacService;
    @Mock private AuditLogService auditLogService;
    @Mock private RequestIdAccessor requestIdAccessor;
    @Mock private SkillSuiteLifecycleService suiteLifecycleService;

    private ReviewPortalAppService service;

    @BeforeEach
    void setUp() {
        service = new ReviewPortalAppService(
                reviewService,
                reviewTaskRepository,
                namespaceRepository,
                governanceQueryRepository,
                reviewProgressQueryRepository,
                rbacService,
                auditLogService,
                requestIdAccessor,
                suiteLifecycleService,
                reviewQueueQueryRepository,
                reviewPermissionChecker,
                org.mockito.Mockito.mock(com.scb.dshhub.service.plugin.PluginReviewDecisionService.class));
    }

    @Test
    void pluginScopeWithdrawalNeverTouchesPublishedContent() {
        ReviewTask task = ReviewTask.forPluginVersion(3L, 2L, 7L, "visibility:test", "author",
                com.scb.dshhub.domain.review.ReviewKind.VISIBILITY_CHANGE);
        org.springframework.test.util.ReflectionTestUtils.setField(task, "pluginRequestedVisibility", com.scb.dshhub.domain.plugin.PluginVisibility.PUBLIC);
        var visibility = org.mockito.Mockito.mock(com.scb.dshhub.service.plugin.PluginVisibilityAppService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pluginVisibility", visibility);
        when(reviewTaskRepository.findById(93L)).thenReturn(Optional.of(task));
        when(rbacService.getUserRoleCodes("author")).thenReturn(Set.of());
        service.withdrawReview(93L, "author", Map.of(7L, NamespaceRole.MEMBER), null);
        verify(visibility).withdrawTask(eq(task), eq("author"), any(), any(), eq(null));
        org.mockito.Mockito.verifyNoInteractions(reviewService, suiteLifecycleService);
    }

    @Test
    void approveReviewDispatchesSuiteSubjectsToSuiteLifecycle() {
        ReviewTask task = suiteTask(91L);
        ReviewTaskResponse response = response(91L);
        when(reviewTaskRepository.findById(91L)).thenReturn(Optional.of(task));
        when(rbacService.getUserRoleCodes("reviewer")).thenReturn(Set.of("SKILL_ADMIN"));
        when(requestIdAccessor.current()).thenReturn("request-1");
        when(suiteLifecycleService.approveReview(
                org.mockito.ArgumentMatchers.eq(91L),
                org.mockito.ArgumentMatchers.eq("looks good"),
                org.mockito.ArgumentMatchers.any(SkillSuiteActionContext.class)))
                .thenReturn(task);
        when(governanceQueryRepository.getReviewTaskResponse(task)).thenReturn(response);

        ReviewTaskResponse actual = service.approveReview(
                91L, "looks good", "reviewer", Map.of(7L, NamespaceRole.ADMIN),
                new AuditRequestContext("127.0.0.1", "test"));

        assertThat(actual).isSameAs(response);
        ArgumentCaptor<SkillSuiteActionContext> context = ArgumentCaptor.forClass(SkillSuiteActionContext.class);
        verify(suiteLifecycleService).approveReview(
                org.mockito.ArgumentMatchers.eq(91L),
                org.mockito.ArgumentMatchers.eq("looks good"),
                context.capture());
        assertThat(context.getValue().requestId()).isEqualTo("request-1");
        assertThat(context.getValue().platformRoles()).containsExactly("SKILL_ADMIN");
        verify(reviewService, never()).approveReview(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.anySet());
    }

    @Test
    void withdrawReviewDispatchesSuiteSubjectsWithoutSkillVersionAccess() {
        ReviewTask task = suiteTask(92L);
        when(reviewTaskRepository.findById(92L)).thenReturn(Optional.of(task));
        when(rbacService.getUserRoleCodes("author")).thenReturn(Set.of());

        service.withdrawReview(92L, "author", Map.of(7L, NamespaceRole.MEMBER), null);

        verify(suiteLifecycleService).withdrawReview(
                org.mockito.ArgumentMatchers.eq(92L),
                org.mockito.ArgumentMatchers.any(SkillSuiteActionContext.class));
        verify(reviewService, never()).withdrawReview(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void userAdminDoesNotReceiveSkillReviewQueuePermission() {
        when(rbacService.getUserRoleCodes("user-admin")).thenReturn(Set.of("USER_ADMIN"));
        assertThatThrownBy(() -> service.listReviewQueue("PENDING", null, "", null, null,
                0, 20, "DESC", "user-admin", Map.of()))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);
        verify(reviewQueueQueryRepository, never()).list(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyBoolean(), org.mockito.ArgumentMatchers.anySet(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void teamQueuePassesOnlyOwnerAndAdminScopesToDatabaseFiltering() {
        when(rbacService.getUserRoleCodes("team-admin")).thenReturn(Set.of("USER_ADMIN"));
        when(reviewQueueQueryRepository.list(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.eq(Set.of(7L, 9L)),
                org.mockito.ArgumentMatchers.any())).thenReturn(org.springframework.data.domain.Page.empty());
        when(governanceQueryRepository.getReviewTaskResponses(java.util.List.of())).thenReturn(java.util.List.of());
        service.listReviewQueue("ALL", null, "name", "ALL", "dangerous", 0, 20, "ASC", "team-admin",
                Map.of(7L, NamespaceRole.OWNER, 9L, NamespaceRole.ADMIN, 11L, NamespaceRole.MEMBER));
        verify(reviewQueueQueryRepository).list(
                new com.scb.dshhub.repository.ReviewQueueQueryRepository.Filter(null, null, "name", null, "DANGEROUS"),
                false, Set.of(7L, 9L), org.springframework.data.domain.PageRequest.of(0, 20,
                        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "submittedAt")
                                .and(org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "id"))));
    }

    @Test
    void queueUsesDomainPermissionForEachReviewSubject() {
        var plugin = ReviewTask.forPluginVersion(31L, 21L, 7L, "1.0.0", "other-author",
                com.scb.dshhub.domain.review.ReviewKind.FIRST_PUBLISH);
        var suite = suiteTask(92L);
        var namespace = new Namespace("team", "Team", "owner");
        setField(namespace, "id", 7L);
        var platformRoles = Set.of("SKILL_ADMIN");
        when(rbacService.getUserRoleCodes("author")).thenReturn(platformRoles);
        when(reviewQueueQueryRepository.list(any(), eq(true), eq(Set.of()), any())).thenReturn(new PageImpl<>(List.of(
                new ReviewQueueQueryRepository.Entry(plugin, "Plugin", null, "PLUGIN_VERSION", null),
                new ReviewQueueQueryRepository.Entry(suite, "Suite", null, "SUITE_PUBLISH", null))));
        when(namespaceRepository.findByIdIn(List.of(7L))).thenReturn(List.of(namespace));
        when(governanceQueryRepository.getReviewTaskResponses(List.of(plugin, suite)))
                .thenReturn(List.of(response(91L), response(92L)));
        when(reviewPermissionChecker.canReview(plugin, "author", namespace.getType(), Map.of(), platformRoles))
                .thenReturn(true);

        var queue = service.listReviewQueue("PENDING", null, null, null, null, 0, 20, "ASC", "author", Map.of());

        assertThat(queue.items()).extracting(ReviewTaskResponse::canReview).containsExactly(true, false);
        verify(reviewPermissionChecker).canReview(suite, "author", namespace.getType(), Map.of(), platformRoles);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readableOwnTaskUsesDomainPermissionForApprovalControls(boolean plugin) {
        ReviewTask task = plugin ? ReviewTask.forPluginVersion(31L, 21L, 7L, "1.0.0", "author",
                com.scb.dshhub.domain.review.ReviewKind.FIRST_PUBLISH) : suiteTask(91L);
        var namespace = new com.scb.dshhub.domain.namespace.Namespace("team", "Team", "owner");
        when(reviewTaskRepository.findById(91L)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(rbacService.getUserRoleCodes("author")).thenReturn(Set.of("SKILL_ADMIN"));
        when(reviewService.canViewReview(task, "author", namespace.getType(), Map.of(), Set.of("SKILL_ADMIN")))
                .thenReturn(true);
        when(governanceQueryRepository.getReviewTaskResponse(task)).thenReturn(response(91L));
        when(reviewPermissionChecker.canReview(task, "author", namespace.getType(), Map.of(), Set.of("SKILL_ADMIN")))
                .thenReturn(false);
        assertThat(service.getReviewDetail(91L, "author", Map.of()).canReview()).isFalse();
        when(reviewPermissionChecker.canReview(task, "author", namespace.getType(), Map.of(), Set.of("SKILL_ADMIN")))
                .thenReturn(true);
        assertThat(service.getReviewDetail(91L, "author", Map.of()).canReview()).isTrue();
    }

    @Test
    void platformReviewScopesIncludeNamespacesWithoutMembershipAndAreSorted() {
        when(rbacService.getUserRoleCodes("platform")).thenReturn(Set.of("SKILL_ADMIN"));
        var team = new com.scb.dshhub.domain.namespace.Namespace("z-team", "Team", "owner");
        var global = new com.scb.dshhub.domain.namespace.Namespace("global", "Global", "owner");
        global.setType(com.scb.dshhub.domain.namespace.NamespaceType.GLOBAL);
        when(namespaceRepository.findAll()).thenReturn(java.util.List.of(team, global));
        assertThat(service.listReviewScopes("platform", Map.of())).extracting("slug")
                .containsExactly("global", "z-team");
    }

    @Test
    void teamReviewScopesExcludeNonTeamsAndUserAdminDoesNotGainAccess() {
        when(rbacService.getUserRoleCodes("team")).thenReturn(Set.of("USER_ADMIN"));
        var team = new com.scb.dshhub.domain.namespace.Namespace("team", "Team", "owner");
        team.setType(com.scb.dshhub.domain.namespace.NamespaceType.TEAM);
        var catalog = new com.scb.dshhub.domain.namespace.Namespace("catalog", "Catalog", "owner");
        catalog.setType(com.scb.dshhub.domain.namespace.NamespaceType.CATALOG);
        when(namespaceRepository.findByIdIn(org.mockito.ArgumentMatchers.anyList())).thenReturn(java.util.List.of(team, catalog));
        assertThat(service.listReviewScopes("team", Map.of(7L, NamespaceRole.OWNER, 9L, NamespaceRole.ADMIN)))
                .extracting("slug").containsExactly("team");
        assertThatThrownBy(() -> service.listReviewScopes("team", Map.of()))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);
    }

    private ReviewTask suiteTask(Long id) {
        ReviewTask task = ReviewTask.forSuiteVersion(31L, 21L, 7L, "1.0.0", "author");
        setField(task, "id", id);
        return task;
    }

    private ReviewTaskResponse response(Long id) {
        return new ReviewTaskResponse(
                id, null, "team", null, "1.0.0", "PENDING", "author", "Author",
                null, null, null, null, null,
                "SUITE_VERSION", 21L, 31L, "starter-pack");
    }

    private void setField(Object target, String fieldName, Object value) {
        try {
            var field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
