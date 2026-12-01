package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmitCapabilityRules;

import java.time.Instant;

/**
 * 空间对外视图。
 *
 * <p>{@code pluginSubmitEnabled} 是本变更（tasks.md T04）新增的<b>只读</b>字段：空间侧此刻是否开放
 * 插件提交（design §7.2 判定表）。个人空间取「状态是否 ACTIVE」，团队空间还要求
 * {@code DSHHUB_PLUGIN_TEAM_SPACE_SUBMIT_ENABLED=true}。判定只走
 * {@link PluginSubmitCapabilityRules#spaceLevelEnabled}，不允许在这里另写一份规则。
 */
public record NamespaceResponse(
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
        boolean pluginSubmitEnabled
) {

    /**
     * 兼容重载：调用方拿不到团队开关时按「团队空间未开放」判定（fail-closed）。
     *
     * <p>既有调用点应改为 {@link #from(Namespace, boolean)} 并显式传值；本重载只为
     * 不破坏第三方调用签名而保留，绝不把团队开关默认成 {@code true}。
     */
    public static NamespaceResponse from(Namespace namespace) {
        return from(namespace, false);
    }

    /**
     * @param teamSpaceSubmitEnabled 团队空间提交开关的当前值；个人空间不受它影响
     */
    public static NamespaceResponse from(Namespace namespace, boolean teamSpaceSubmitEnabled) {
        return new NamespaceResponse(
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
                PluginSubmitCapabilityRules.spaceLevelEnabled(namespace.getType(), namespace.getStatus(),
                        teamSpaceSubmitEnabled)
        );
    }
}
