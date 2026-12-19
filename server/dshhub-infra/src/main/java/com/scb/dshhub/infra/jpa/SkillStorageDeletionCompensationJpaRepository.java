package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.skill.SkillStorageDeletionCompensation;
import com.scb.dshhub.domain.skill.SkillStorageDeletionCompensationStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface SkillStorageDeletionCompensationJpaRepository
        extends JpaRepository<SkillStorageDeletionCompensation, Long> {

    List<SkillStorageDeletionCompensation> findTop100ByStatusOrderByCreatedAtAsc(
            SkillStorageDeletionCompensationStatus status);
}
