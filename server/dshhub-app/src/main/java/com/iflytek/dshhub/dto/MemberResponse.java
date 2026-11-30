package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.namespace.NamespaceMember;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.user.UserAccount;

import java.time.Instant;

public record MemberResponse(
        Long id,
        Long namespaceId,
        String userId,
        String displayName,
        String email,
        NamespaceRole role,
        boolean teamAutoPublicationGranted,
        Instant createdAt,
        Instant updatedAt
) {
    public static MemberResponse from(NamespaceMember member) {
        return new MemberResponse(
                member.getId(),
                member.getNamespaceId(),
                member.getUserId(),
                null,
                null,
                member.getRole(),
                member.isTeamAutoPublicationGranted(),
                member.getCreatedAt(),
                member.getUpdatedAt()
        );
    }

    public static MemberResponse from(NamespaceMember member, UserAccount user) {
        return new MemberResponse(
                member.getId(),
                member.getNamespaceId(),
                member.getUserId(),
                user != null ? user.getDisplayName() : null,
                user != null ? user.getEmail() : null,
                member.getRole(),
                member.isTeamAutoPublicationGranted(),
                member.getCreatedAt(),
                member.getUpdatedAt()
        );
    }
}
