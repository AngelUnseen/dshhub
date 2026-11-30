package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.organization.MembershipSourceType;
import com.iflytek.dshhub.domain.organization.OrganizationMembership;
import com.iflytek.dshhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.dshhub.domain.organization.OrganizationMembershipStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** JPA adapter that exposes only organization-scoped membership reads to domain callers. */
@Repository
public class JpaOrganizationMembershipRepositoryAdapter
        implements OrganizationMembershipRepository {

    private final OrganizationMembershipSpringDataRepository delegate;

    public JpaOrganizationMembershipRepositoryAdapter(
            OrganizationMembershipSpringDataRepository delegate
    ) {
        this.delegate = delegate;
    }

    @Override
    public Optional<OrganizationMembership> findByOrganizationIdAndId(
            String organizationId,
            String membershipId
    ) {
        return delegate.findByOrganizationIdAndId(organizationId, membershipId);
    }

    @Override
    public Optional<OrganizationMembership> findCurrentByOrganizationIdAndUserId(
            String organizationId,
            String userId
    ) {
        return delegate.findByOrganizationIdAndUserIdAndStatusNot(
                organizationId,
                userId,
                OrganizationMembershipStatus.DEPROVISIONED
        );
    }

    @Override
    public Optional<OrganizationMembership> findCurrentByOrganizationIdAndSource(
            String organizationId,
            MembershipSourceType sourceType,
            String sourceId
    ) {
        return delegate.findByOrganizationIdAndSourceTypeAndSourceIdAndStatusNot(
                organizationId,
                sourceType,
                sourceId,
                OrganizationMembershipStatus.DEPROVISIONED
        );
    }

    @Override
    public List<OrganizationMembership> findIdentityCorrelationCandidatesByPrimaryEmail(
            String organizationId,
            String email
    ) {
        return delegate.findTop2ByOrganizationIdAndPrimaryEmailIgnoreCaseOrderById(
                organizationId,
                email
        );
    }

    @Override
    public OrganizationMembership save(OrganizationMembership membership) {
        return delegate.save(membership);
    }
}
