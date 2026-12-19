package com.scb.dshhub.repository;

import com.scb.dshhub.dto.SkillReviewResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface SkillReviewQueryRepository {
    Page<SkillReviewResponse> list(Long skillId, String viewerId, boolean includeHidden, Pageable pageable);
}
