package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.skill.SkillStorageDeletionCompensation;
import com.iflytek.dshhub.domain.skill.SkillStorageDeletionCompensationStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface SkillStorageDeletionCompensationJpaRepository
        extends JpaRepository<SkillStorageDeletionCompensation, Long> {

    List<SkillStorageDeletionCompensation> findTop100ByStatusOrderByCreatedAtAsc(
            SkillStorageDeletionCompensationStatus status);
}
