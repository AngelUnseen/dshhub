package com.scb.dshhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.review.ReviewService;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.SkillVersionStatus;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.domain.skill.service.SkillGovernanceService;
import com.scb.dshhub.domain.skill.service.SkillPublishService;
import com.scb.dshhub.domain.skill.service.SkillReviewSubmitService;
import com.scb.dshhub.domain.skill.service.SkillSlugResolutionService;
import com.scb.dshhub.dto.AdminSkillActionRequest;
import com.scb.dshhub.observability.RequestIdAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.Optional;

class SkillLifecycleAppServiceTest {

    private final NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
    private final SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
    private final SkillGovernanceService skillGovernanceService = mock(SkillGovernanceService.class);
    private final ReviewService reviewService = mock(ReviewService.class);
    private final SkillPublishService skillPublishService = mock(SkillPublishService.class);
    private final SkillReviewSubmitService skillReviewSubmitService = mock(SkillReviewSubmitService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final SkillSlugResolutionService skillSlugResolutionService = mock(SkillSlugResolutionService.class);
    private final RequestIdAccessor requestIdAccessor = mock(RequestIdAccessor.class);
    private final SkillLifecycleAppService service = new SkillLifecycleAppService(
            mock(com.scb.dshhub.auth.rbac.RbacService.class), namespaceRepository,
            skillVersionRepository,
            skillGovernanceService,
            reviewService,
            skillPublishService,
            skillReviewSubmitService,
            auditLogService,
            skillSlugResolutionService,
            requestIdAccessor
    );

    @Test
    void archiveSkill_resolvesNamespaceAndDelegatesLifecycleMutation() {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        ReflectionTestUtils.setField(namespace, "id", 7L);
        Skill skill = new Skill(7L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 11L);
        skill.setStatus(com.scb.dshhub.domain.skill.SkillStatus.ARCHIVED);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillSlugResolutionService.resolve(7L, "demo-skill", "owner-1", SkillSlugResolutionService.Preference.CURRENT_USER))
                .thenReturn(skill);
        when(skillGovernanceService.archiveSkill(eq(11L), eq("owner-1"), anyMap(), nullable(String.class), nullable(String.class), eq("cleanup"), org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(skill);

        var response = service.archiveSkill(
                "global",
                "demo-skill",
                new AdminSkillActionRequest("cleanup"),
                "owner-1",
                Map.of(7L, NamespaceRole.OWNER),
                new AuditRequestContext("127.0.0.1", "JUnit")
        );

        assertThat(response.resourceId()).isEqualTo(11L);
        assertThat(response.action()).isEqualTo("ARCHIVE");
        assertThat(response.status()).isEqualTo("ARCHIVED");
        verify(skillGovernanceService).archiveSkill(11L, "owner-1", Map.of(7L, NamespaceRole.OWNER), "127.0.0.1", "JUnit", "cleanup", java.util.Set.of());
    }

    @Test
    void deleteVersion_locksAllSkillVersionsBeforeDelegatingLifecycleMutation() {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        ReflectionTestUtils.setField(namespace, "id", 7L);
        Skill skill = new Skill(7L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 11L);
        SkillVersion version = new SkillVersion(11L, "1.0.0", "owner-1");
        ReflectionTestUtils.setField(version, "id", 13L);
        version.setStatus(SkillVersionStatus.REJECTED);
        SkillVersion retainedVersion = new SkillVersion(11L, "2.0.0", "owner-1");
        ReflectionTestUtils.setField(retainedVersion, "id", 14L);
        retainedVersion.setStatus(SkillVersionStatus.UPLOADED);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillSlugResolutionService.resolve(
                7L,
                "demo-skill",
                "owner-1",
                SkillSlugResolutionService.Preference.CURRENT_USER
        )).thenReturn(skill);
        when(skillVersionRepository.findBySkillIdForUpdate(11L))
                .thenReturn(java.util.List.of(version, retainedVersion));

        var response = service.deleteVersion(
                "global",
                "demo-skill",
                "1.0.0",
                "owner-1",
                Map.of(7L, NamespaceRole.OWNER),
                new AuditRequestContext("127.0.0.1", "JUnit")
        );

        assertThat(response.versionId()).isEqualTo(13L);
        assertThat(response.action()).isEqualTo("DELETE_VERSION");
        verify(skillVersionRepository).findBySkillIdForUpdate(11L);
        verify(skillGovernanceService).deleteVersion(
                skill,
                version,
                "owner-1",
                Map.of(7L, NamespaceRole.OWNER),
                "127.0.0.1",
                "JUnit",
                "global", java.util.Set.of()
        );
    }

    @Test
    void yankVersion_locksAllSkillVersionsBeforeDelegatingLifecycleMutation() {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        ReflectionTestUtils.setField(namespace, "id", 7L);
        Skill skill = new Skill(7L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 11L);
        SkillVersion version = new SkillVersion(11L, "1.0.0", "owner-1");
        ReflectionTestUtils.setField(version, "id", 13L);
        version.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillSlugResolutionService.resolve(
                7L,
                "demo-skill",
                "owner-1",
                SkillSlugResolutionService.Preference.CURRENT_USER
        )).thenReturn(skill);
        when(skillVersionRepository.findBySkillIdForUpdate(11L))
                .thenReturn(java.util.List.of(version));
        when(skillGovernanceService.yankVersion(
                eq(skill),
                eq(version),
                eq("owner-1"),
                anyMap(),
                nullable(String.class),
                nullable(String.class),
                eq("broken"), org.mockito.ArgumentMatchers.anySet()
        )).thenReturn(version);

        var response = service.yankVersion(
                "global",
                "demo-skill",
                "1.0.0",
                new AdminSkillActionRequest("broken"),
                "owner-1",
                Map.of(7L, NamespaceRole.OWNER),
                new AuditRequestContext("127.0.0.1", "JUnit")
        );

        assertThat(response.versionId()).isEqualTo(13L);
        assertThat(response.action()).isEqualTo("YANK");
        verify(skillVersionRepository).findBySkillIdForUpdate(11L);
        verify(skillGovernanceService).yankVersion(
                skill,
                version,
                "owner-1",
                Map.of(7L, NamespaceRole.OWNER),
                "127.0.0.1",
                "JUnit",
                "broken", java.util.Set.of()
        );
    }

    @Test
    void hideSkill_byIdDelegatesToGovernanceWithRequestId() {
        Skill skill = new Skill(7L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 11L);
        when(requestIdAccessor.current()).thenReturn("req-1");
        when(skillGovernanceService.hideSkill(11L, "root", "127.0.0.1", "JUnit", "req-1", "policy")).thenReturn(skill);

        Skill result = service.hideSkill(11L, "policy", "root", new AuditRequestContext("127.0.0.1", "JUnit"));

        assertThat(result).isSameAs(skill);
        verify(skillGovernanceService).hideSkill(11L, "root", "127.0.0.1", "JUnit", "req-1", "policy");
    }

    @Test
    void unhideSkill_byIdDelegatesToGovernanceWithRequestId() {
        Skill skill = new Skill(7L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        ReflectionTestUtils.setField(skill, "id", 11L);
        when(requestIdAccessor.current()).thenReturn("req-1");
        when(skillGovernanceService.unhideSkill(11L, "root", "127.0.0.1", "JUnit", "req-1")).thenReturn(skill);

        Skill result = service.unhideSkill(11L, "root", new AuditRequestContext("127.0.0.1", "JUnit"));

        assertThat(result).isSameAs(skill);
        verify(skillGovernanceService).unhideSkill(11L, "root", "127.0.0.1", "JUnit", "req-1");
    }

    @Test
    void yankVersionByIdDelegatesToGovernanceWithRequestId() {
        SkillVersion version = new SkillVersion(11L, "1.0.0", "owner-1");
        ReflectionTestUtils.setField(version, "id", 13L);
        version.setStatus(SkillVersionStatus.YANKED);
        when(requestIdAccessor.current()).thenReturn("req-1");
        when(skillGovernanceService.yankVersion(13L, "root", "127.0.0.1", "JUnit", "req-1", "broken"))
                .thenReturn(version);

        SkillVersion result = service.yankVersionById(13L, "broken", "root",
                new AuditRequestContext("127.0.0.1", "JUnit"));

        assertThat(result.getId()).isEqualTo(13L);
        verify(skillGovernanceService).yankVersion(13L, "root", "127.0.0.1", "JUnit", "req-1", "broken");
    }
}
