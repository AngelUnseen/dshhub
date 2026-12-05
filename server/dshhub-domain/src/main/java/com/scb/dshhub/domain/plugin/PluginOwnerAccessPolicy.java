package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Prevents a former TEAM member from maintaining a plugin solely by owning it. */
@Component
public class PluginOwnerAccessPolicy {
    private final NamespaceRepository namespaces;
    private final NamespaceMemberRepository members;

    public PluginOwnerAccessPolicy(NamespaceRepository namespaces, NamespaceMemberRepository members) {
        this.namespaces = namespaces;
        this.members = members;
    }

    public void assertCanWrite(Plugin plugin, String actor, Set<String> platformRoles) {
        if (actor == null || !actor.equals(plugin.getOwnerId())
                || platformRoles != null && platformRoles.contains("SUPER_ADMIN")) {
            return;
        }
        var namespace = namespaces.findById(plugin.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.notFound", plugin.getNamespaceId()));
        if (namespace.getType() == NamespaceType.TEAM
                && members.findByNamespaceIdAndUserId(plugin.getNamespaceId(), actor).isEmpty()) {
            throw new DomainForbiddenException("error.plugin.owner.readOnly");
        }
    }
}
