package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Prevents a former TEAM member from maintaining a plugin solely by owning it.
 *
 * <p>与技能侧 {@code SkillOwnerAccessPolicy} 逐条同形：{@link #isReadOnly} 是读路径的查询口径
 * （详情页下发 {@code ownerReadOnly}、并据此扣掉 {@code canManageLifecycle}），
 * {@link #assertCanWrite} 是写路径的硬闸。三条同时成立才算只读：作者本人、非超管、
 * 空间是 {@code TEAM} 且已不在成员表——{@code GLOBAL} 空间永不只读。
 */
@Component
public class PluginOwnerAccessPolicy {
    private final NamespaceRepository namespaces;
    private final NamespaceMemberRepository members;

    public PluginOwnerAccessPolicy(NamespaceRepository namespaces, NamespaceMemberRepository members) {
        this.namespaces = namespaces;
        this.members = members;
    }

    public boolean isReadOnly(Plugin plugin, String actor, Set<String> platformRoles) {
        if (actor == null || !actor.equals(plugin.getOwnerId())
                || platformRoles != null && platformRoles.contains("SUPER_ADMIN")) {
            return false;
        }
        var namespace = namespaces.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.id.notFound", plugin.getNamespaceId()));
        return namespace.getType() == NamespaceType.TEAM
                && members.findByNamespaceIdAndUserId(plugin.getNamespaceId(), actor).isEmpty();
    }

    public void assertCanWrite(Plugin plugin, String actor, Set<String> platformRoles) {
        if (isReadOnly(plugin, actor, platformRoles)) {
            throw new DomainForbiddenException("error.plugin.owner.readOnly");
        }
    }
}
