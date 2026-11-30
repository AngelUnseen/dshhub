package com.iflytek.skillhub.domain.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.event.SkillPublishedEvent;
import com.iflytek.skillhub.domain.governance.GovernanceNotificationService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.service.SkillGovernanceService;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Regression guard 3 + S16, activation task T11 (design §16 items 3 and S16).
 *
 * <p>Adding ReviewSubjectType.PLUGIN_VERSION and its explicit rejection in T11
 * must not change the existing SKILL_VERSION / SKILL_METADATA / SUITE_VERSION
 * approve/reject paths. Platform admins must still approve SKILL_METADATA.
 */
@ExtendWith(MockitoExtension.class)
class ReviewRegressionGuardTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-18T10:00:00Z"), ZoneOffset.UTC);
    private static final long TASK_ID = 1L;
    private static final long SKILL_ID = 30L;
    private static final long VERSION_ID = 10L;
    private static final long NAMESPACE_ID = 20L;
    private static final String REVIEWER = "reviewer-1";
    private static final String SUBMITTER = "submitter-1";

    @Mock private ReviewTaskRepository reviewTaskRepository;
    @Mock private SkillVersionRepository skillVersionRepository;
    @Mock private SkillRepository skillRepository;
    @Mock private NamespaceRepository namespaceRepository;
    @Mock private ReviewPermissionChecker permissionChecker;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private SkillGovernanceService skillGovernanceService;
    @Mock private GovernanceNotificationService governanceNotificationService;
    @Mock private EntityManager entityManager;
    @Mock private ReviewAvatarParticipant avatarParticipant;

    private ReviewService reviewService;

    @BeforeEach
    void setUp() {
        reviewService = new ReviewService(
                org.mockito.Mockito.mock(SkillOwnerAccessPolicy.class),
                reviewTaskRepository,
                skillVersionRepository,
                skillRepository,
                namespaceRepository,
                permissionChecker,
                eventPublisher,
                new ObjectMapper(),
                skillGovernanceService,
                governanceNotificationService,
                entityManager,
                CLOCK);
    }

    private static void setField(Object target, String fieldName, Object value) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("missing field " + fieldName);
    }

    private static ReviewTask pendingSkillVersionTask() {
        ReviewTask task = new ReviewTask(VERSION_ID, SKILL_ID, NAMESPACE_ID, "1.0.0", SUBMITTER);
        setField(task, "id", TASK_ID);
        return task;
    }

    private static ReviewTask pendingSuiteVersionTask() {
        ReviewTask task = ReviewTask.forSuiteVersion(VERSION_ID, SKILL_ID, NAMESPACE_ID, "1.0.0", SUBMITTER);
        setField(task, "id", TASK_ID);
        // ReviewService keeps the legacy skill-version lookup for suite tasks.
        setField(task, "skillVersionId", VERSION_ID);
        return task;
    }

    private static ReviewTask pendingMetadataTask() {
        ReviewTask task = ReviewTask.forSkillMetadata(SKILL_ID, NAMESPACE_ID, SUBMITTER, 99L);
        setField(task, "id", TASK_ID);
        return task;
    }

    private static SkillVersion pendingVersion() {
        SkillVersion version = new SkillVersion(SKILL_ID, "1.0.0", SUBMITTER);
        setField(version, "id", VERSION_ID);
        version.setStatus(SkillVersionStatus.PENDING_REVIEW);
        return version;
    }

    private static Skill skill() {
        Skill skill = new Skill(NAMESPACE_ID, "demo-skill", SUBMITTER, SkillVisibility.PUBLIC);
        setField(skill, "id", SKILL_ID);
        return skill;
    }

    private static Namespace namespace() {
        Namespace namespace = new Namespace("team-a", "Team A", SUBMITTER);
        setField(namespace, "id", NAMESPACE_ID);
        assertEquals(NamespaceStatus.ACTIVE, namespace.getStatus());
        return namespace;
    }

    @Test
    void skillVersionApprovalStillPublishesThroughTheLegacyBranch() {
        ReviewTask task = pendingSkillVersionTask();
        SkillVersion version = pendingVersion();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), any())).thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.APPROVED, REVIEWER, "ok", 1))
                .thenReturn(1);
        when(skillVersionRepository.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(skill()));
        when(skillRepository.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo-skill")).thenReturn(List.of(skill()));

        ReviewTask result = reviewService.approveReview(TASK_ID, REVIEWER, "ok",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of());

        assertEquals(ReviewTaskStatus.APPROVED, result.getStatus());
        assertEquals(SkillVersionStatus.PUBLISHED, version.getStatus());
        verify(eventPublisher).publishEvent(any(SkillPublishedEvent.class));
    }

    @Test
    void skillVersionRejectionStillReturnsVersionToRejected() {
        ReviewTask task = pendingSkillVersionTask();
        SkillVersion version = pendingVersion();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), any())).thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.REJECTED, REVIEWER, "ok", 1))
                .thenReturn(1);
        when(skillVersionRepository.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(skill()));

        ReviewTask result = reviewService.rejectReview(TASK_ID, REVIEWER, "ok",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of());

        assertEquals(ReviewTaskStatus.REJECTED, result.getStatus());
        assertEquals(SkillVersionStatus.REJECTED, version.getStatus());
        verify(eventPublisher, never()).publishEvent(any(SkillPublishedEvent.class));
    }

    @Test
    void suiteVersionApprovalStillUsesTheExistingPath() {
        ReviewTask task = pendingSuiteVersionTask();
        SkillVersion version = pendingVersion();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), any())).thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.APPROVED, REVIEWER, "ok", 1))
                .thenReturn(1);
        when(skillVersionRepository.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(skill()));
        when(skillRepository.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo-skill")).thenReturn(List.of(skill()));

        assertEquals(ReviewSubjectType.SUITE_VERSION, task.getSubjectType());
        assertEquals(ReviewTaskStatus.APPROVED, reviewService.approveReview(TASK_ID, REVIEWER, "ok",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of()).getStatus());
        assertEquals(SkillVersionStatus.PUBLISHED, version.getStatus());
    }

    @Test
    void suiteVersionRejectionStillUsesTheExistingPath() {
        ReviewTask task = pendingSuiteVersionTask();
        SkillVersion version = pendingVersion();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), any())).thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.REJECTED, REVIEWER, "ok", 1))
                .thenReturn(1);
        when(skillVersionRepository.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(skill()));

        assertEquals(ReviewTaskStatus.REJECTED, reviewService.rejectReview(TASK_ID, REVIEWER, "ok",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of()).getStatus());
        assertEquals(SkillVersionStatus.REJECTED, version.getStatus());
    }

    @Test
    void skillMetadataApprovalStillUsesTheAvatarParticipantBranch() {
        reviewService.setAvatarParticipant(avatarParticipant);
        ReviewTask task = pendingMetadataTask();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), any())).thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.APPROVED, REVIEWER, "ok", 1))
                .thenReturn(1);

        ReviewTask result = reviewService.approveReview(TASK_ID, REVIEWER, "ok",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of());

        assertEquals(ReviewSubjectType.SKILL_METADATA, result.getSubjectType());
        assertEquals(ReviewTaskStatus.APPROVED, result.getStatus());
        verify(avatarParticipant).validateApproval(task, "ok");
        verify(avatarParticipant).decide(task, true, REVIEWER, "ok");
        verifyNoInteractions(skillVersionRepository);
    }

    @Test
    void skillMetadataRejectionStillUsesTheAvatarParticipantBranch() {
        reviewService.setAvatarParticipant(avatarParticipant);
        ReviewTask task = pendingMetadataTask();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), any())).thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.REJECTED, REVIEWER, "ok", 1))
                .thenReturn(1);

        ReviewTask result = reviewService.rejectReview(TASK_ID, REVIEWER, "ok",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of());

        assertEquals(ReviewTaskStatus.REJECTED, result.getStatus());
        verify(avatarParticipant).decide(task, false, REVIEWER, "ok");
        verifyNoInteractions(skillVersionRepository);
    }

    @Test
    void s16PlatformAdministratorCanStillApproveSkillMetadata() {
        reviewService.setAvatarParticipant(avatarParticipant);
        ReviewTask task = pendingMetadataTask();
        when(reviewTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace()));
        when(permissionChecker.canReview(any(), eq(REVIEWER), any(), any(), eq(Set.of("SUPER_ADMIN"))))
                .thenReturn(true);
        when(reviewTaskRepository.updateStatusWithVersion(TASK_ID, ReviewTaskStatus.APPROVED, REVIEWER, "ok", 1))
                .thenReturn(1);

        ReviewTask result = reviewService.approveReview(TASK_ID, REVIEWER, "ok", Map.of(), Set.of("SUPER_ADMIN"));

        assertNotNull(result);
        assertEquals(ReviewTaskStatus.APPROVED, result.getStatus());
        assertEquals(ReviewSubjectType.SKILL_METADATA, result.getSubjectType());
        verify(avatarParticipant).decide(task, true, REVIEWER, "ok");
        verifyNoInteractions(skillVersionRepository);
    }
}
