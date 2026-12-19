package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;

import java.util.Set;

/**
 * Capability ceilings for cross-entry-point plugin state transitions; null denotes a session.
 *
 * <p>与技能侧 {@code SkillTokenCapabilityPolicy} 同构：常量值只把 {@code skill:} 前缀换成
 * {@code plugin:}，{@code null} 表示浏览器会话（无 token 上限），非 null 时逐项校验。
 */
public final class PluginTokenCapabilityPolicy {

    public static final String SUBMIT = "plugin:submit";
    public static final String MANAGE = "plugin:manage";
    public static final String PUBLISH_PRIVATE = "plugin:publish-private";

    private PluginTokenCapabilityPolicy() {
    }

    public static void require(Set<String> capabilities, String capability) {
        if (capabilities != null && !capabilities.contains(capability)) {
            throw new DomainForbiddenException("error.apiToken.scope.missing", capability);
        }
    }
}
