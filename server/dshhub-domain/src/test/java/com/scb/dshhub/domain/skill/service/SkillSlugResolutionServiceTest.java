package com.scb.dshhub.domain.skill.service;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillVisibility;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SkillSlugResolutionServiceTest {

    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final SkillSlugResolutionService service = new SkillSlugResolutionService(skillRepository);

    @Test
    void prefersCurrentUsersOwnSkillWhenRequested() throws Exception {
        Skill publishedSkill = createSkill(1L, "demo", "user-2", 11L);
        Skill ownSkill = createSkill(2L, "demo", "user-1", 22L);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(publishedSkill, ownSkill));

        Skill resolved = service.resolve(1L, "demo", "user-1", SkillSlugResolutionService.Preference.CURRENT_USER);

        assertEquals(2L, resolved.getId());
    }

    @Test
    void prefersPublishedSkillForPublicInteractions() throws Exception {
        Skill ownDraft = createSkill(2L, "demo", "user-1", null);
        Skill publishedSkill = createSkill(1L, "demo", "user-2", 11L);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(ownDraft, publishedSkill));

        Skill resolved = service.resolve(1L, "demo", "user-1", SkillSlugResolutionService.Preference.PUBLISHED);

        assertEquals(1L, resolved.getId());
    }

    @Test
    void throwsWhenNoSkillMatchesSlug() {
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of());

        assertThrows(DomainBadRequestException.class, () ->
                service.resolve(1L, "demo", "user-1", SkillSlugResolutionService.Preference.CURRENT_USER));
    }

    @Test
    void throwsWhenOnlyUnpublishedSkillsBelongToOtherUsers() throws Exception {
        Skill otherUsersDraft = createSkill(3L, "demo", "user-2", null);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(otherUsersDraft));

        assertThrows(DomainBadRequestException.class, () ->
                service.resolve(1L, "demo", null, SkillSlugResolutionService.Preference.CURRENT_USER));
    }

    @Test
    void resolvesOtherUsersUnpublishedSkillForPlatformReviewer() throws Exception {
        Skill otherUsersDraft = createSkill(3L, "demo", "user-2", null);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(otherUsersDraft));

        Skill resolved = service.resolve(1L, "demo", "admin-1",
                SkillSlugResolutionService.Preference.CURRENT_USER, true);

        assertEquals(3L, resolved.getId());
    }

    @Test
    void platformReviewerStillPrefersPublishedRecordOverUnpublishedOne() throws Exception {
        Skill publishedSkill = createSkill(1L, "demo", "user-2", 11L);
        Skill draft = createSkill(5L, "demo", "user-3", null);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(publishedSkill, draft));

        Skill resolved = service.resolve(1L, "demo", "admin-1",
                SkillSlugResolutionService.Preference.CURRENT_USER, true);

        assertEquals(1L, resolved.getId());
    }

    @Test
    void throwsWhenOnlyPublishedSkillIsHiddenFromCurrentUser() throws Exception {
        Skill hiddenPublishedSkill = createSkill(4L, "demo", "user-2", 44L);
        hiddenPublishedSkill.setHidden(true);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(hiddenPublishedSkill));

        assertThrows(DomainBadRequestException.class, () ->
                service.resolve(1L, "demo", "user-9", SkillSlugResolutionService.Preference.CURRENT_USER));
    }

    private Skill createSkill(Long id, String slug, String ownerId, Long latestVersionId) throws Exception {
        Skill skill = new Skill(1L, slug, ownerId, SkillVisibility.PUBLIC);
        Field idField = Skill.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(skill, id);
        skill.setLatestVersionId(latestVersionId);
        return skill;
    }
}
