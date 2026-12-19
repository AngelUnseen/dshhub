package com.scb.dshhub.domain.skill;

import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Separates a current owner's read access from permission to maintain a TEAM skill. */
@Component
public class SkillOwnerAccessPolicy {
    private final NamespaceRepository namespaces;
    private final NamespaceMemberRepository members;

    public SkillOwnerAccessPolicy(NamespaceRepository namespaces, NamespaceMemberRepository members) {
        this.namespaces = namespaces;
        this.members = members;
    }

    public boolean isReadOnly(Skill skill, String actor, Set<String> platformRoles) {
        if (actor == null || !actor.equals(skill.getOwnerId())
                || platformRoles != null && platformRoles.contains("SUPER_ADMIN")) {
            return false;
        }
        var namespace = namespaces.findById(skill.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.id.notFound", skill.getNamespaceId()));
        return namespace.getType() == NamespaceType.TEAM
                && members.findByNamespaceIdAndUserId(skill.getNamespaceId(), actor).isEmpty();
    }

    public void assertCanWrite(Skill skill, String actor, Set<String> platformRoles) {
        if (isReadOnly(skill, actor, platformRoles)) {
            throw new DomainForbiddenException("error.skill.owner.readOnly");
        }
    }
}
