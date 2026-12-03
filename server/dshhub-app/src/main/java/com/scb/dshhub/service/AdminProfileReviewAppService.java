package com.scb.dshhub.service;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.user.ProfileChangeStatus;
import com.scb.dshhub.domain.user.ProfileReviewService;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.ProfileReviewSummaryResponse;
import com.scb.dshhub.repository.ProfileReviewQueryRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service bridging the admin controller and domain layer
 * for profile change request reviews.
 *
 * <p>Handles DTO mapping and user info resolution (userId → username/displayName).
 */
@Service
public class AdminProfileReviewAppService {

    private final ProfileReviewService profileReviewService;
    private final ProfileReviewQueryRepository profileReviewQueryRepository;

    public AdminProfileReviewAppService(ProfileReviewService profileReviewService,
                                        ProfileReviewQueryRepository profileReviewQueryRepository) {
        this.profileReviewService = profileReviewService;
        this.profileReviewQueryRepository = profileReviewQueryRepository;
    }

    /** List profile change requests by status with user info resolution. */
    @Transactional(readOnly = true)
    public PageResponse<ProfileReviewSummaryResponse> list(String status, int page, int size, String sortDirection) {
        var resolvedStatus = parseStatus(status);
        var requestPage = profileReviewService.listByStatus(
                resolvedStatus,
                PageRequest.of(page, size),
                sortDirection
        );
        var items = profileReviewQueryRepository.getProfileReviewSummaries(requestPage.getContent());

        return new PageResponse<>(items, requestPage.getTotalElements(),
                requestPage.getNumber(), requestPage.getSize());
    }

    private ProfileChangeStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return ProfileChangeStatus.PENDING;
        }
        try {
            return ProfileChangeStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new DomainBadRequestException("error.profileReview.status.invalid", status);
        }
    }
}
