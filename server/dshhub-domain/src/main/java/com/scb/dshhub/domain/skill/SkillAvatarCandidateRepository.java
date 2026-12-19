package com.scb.dshhub.domain.skill;

import java.util.List;

public interface SkillAvatarCandidateRepository {
    List<SkillAvatarCandidate> findBySkillIdOrderByCreatedAtDesc(Long skillId);
}
