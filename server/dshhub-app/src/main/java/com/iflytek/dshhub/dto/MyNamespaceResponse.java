package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceAccessPolicy;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmitCapabilityRules;

import java.time.Instant;

/**
 * 「我的空间」视图（{@code GET /me/namespaces}、{@code GET /me/namespaces/page}）。
 *
 * <p>{@code pluginSubmitEnabled} 与 {@link NamespaceResponse} <b>同源同义</b>（同一
 * {@link PluginSubmitCapabilityRules#spaceLevelEnabled} 判定）：提交页的空间选择器读这两处中的任意一处，
 * 结果必须一致。旧签名保留（fail-closed 按团队开关关闭处理），新调用点必须显式传值。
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
        boolean canDelete,
        boolean pluginSubmitEnabled
) {
    public static MyNamespaceResponse from(Namespace namespace,
                                           NamespaceRole currentUserRole,
                                           NamespaceAccessPolicy accessPolicy,
                                           boolean canDelete) {
        return from(namespace, currentUserRole, accessPolicy, canDelete, false);
    }

    public static MyNamespaceResponse from(Namespace namespace,
                                           NamespaceRole currentUserRole,
                                           NamespaceAccessPolicy accessPolicy,
                                           boolean canDelete,
                                           boolean teamSpaceSubmitEnabled) {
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
                canDelete,
                PluginSubmitCapabilityRules.spaceLevelEnabled(namespace.getType(), namespace.getStatus(),
                        teamSpaceSubmitEnabled)
        );
    }
}
