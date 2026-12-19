package com.scb.dshhub.repository;

import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.dto.SkillSummaryResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Map;

/**
 * Query-side repository for assembling the skill summary cards shown in
 * owner-facing and starred-skill lists.
 */
public interface MySkillQueryRepository {
    List<SkillSummaryResponse> getSkillSummaries(List<Skill> skills, String currentUserId);

    Page<Skill> findPendingSkills(String ownerId, String keyword,
                                  Long namespaceId, Pageable pageable);

    Map<Long, SkillSummaryResponse.ManagementState> getManagementStates(List<Skill> skills, String ownerId);

    List<SkillSummaryResponse> getHiddenSkillSummaries(List<Skill> skills);
}
