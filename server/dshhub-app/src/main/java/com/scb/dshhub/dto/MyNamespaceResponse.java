package com.scb.dshhub.dto;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceAccessPolicy;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;

import java.time.Instant;

/**
 * 「我的空间」视图（{@code GET /me/namespaces}、{@code GET /me/namespaces/page}）。
 */
public record MyNamespaceResponse(
        Long id,
        String slug,
        String displayName,
        NamespaceStatus status,
        String description,
        NamespaceType type,
        String avatarUrl,
        String createdBy,
        Instant createdAt,
        Instant updatedAt,
        NamespaceRole currentUserRole,
        boolean immutable,
        boolean canFreeze,
        boolean canUnfreeze,
        boolean canArchive,
        boolean canRestore,
        boolean canDelete
) {
    public static MyNamespaceResponse from(Namespace namespace,
                                           NamespaceRole currentUserRole,
                                           NamespaceAccessPolicy accessPolicy,
                                           boolean canDelete) {
        return new MyNamespaceResponse(
                namespace.getId(),
                namespace.getSlug(),
                namespace.getDisplayName(),
                namespace.getStatus(),
                namespace.getDescription(),
                namespace.getType(),
                namespace.getAvatarUrl(),
                namespace.getCreatedBy(),
                namespace.getCreatedAt(),
                namespace.getUpdatedAt(),
                currentUserRole,
                accessPolicy.isImmutable(namespace),
                accessPolicy.canFreeze(namespace, currentUserRole),
                accessPolicy.canUnfreeze(namespace, currentUserRole),
                accessPolicy.canArchive(namespace, currentUserRole),
                accessPolicy.canRestore(namespace, currentUserRole),
                canDelete
        );
    }
}
