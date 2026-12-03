package com.scb.dshhub.repository;

import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.dto.SkillSummaryResponse;
import java.util.List;

/**
 * Query-side repository for assembling the skill summary cards shown in
 * owner-facing and starred-skill lists.
 */
public interface MySkillQueryRepository {
    List<SkillSummaryResponse> getSkillSummaries(List<Skill> skills, String currentUserId);

    org.springframework.data.domain.Page<Skill> findPendingSkills(String ownerId, String keyword,
            Long namespaceId, org.springframework.data.domain.Pageable pageable);

    java.util.Map<Long, SkillSummaryResponse.ManagementState> getManagementStates(List<Skill> skills, String ownerId);

    List<SkillSummaryResponse> getHiddenSkillSummaries(List<Skill> skills);
}
