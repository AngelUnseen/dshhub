package com.scb.dshhub.domain.review;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMember;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillVisibility;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Single owner of the team-only automatic publication scope rules.
 *
 * <p>The permission covers only ordinary submissions that keep the subject team-only: the first
 * publication of a new subject directly as {@code NAMESPACE_ONLY}, or a new version of a subject
 * that is already {@code NAMESPACE_ONLY}. Any visibility change, including an upload whose target
 * differs from the current visibility, is out of scope. Specialized workflows never call this policy.
 *
 * <p>Skills and plugins share these rules; only the aggregations differ, so each subject type has
 * its own overload. Neither overload knows anything about scanning or review decisions.
 */
@Component
public class TeamAutoPublicationPolicy {

    private final NamespaceMemberRepository namespaceMemberRepository;

    public TeamAutoPublicationPolicy(NamespaceMemberRepository namespaceMemberRepository) {
        this.namespaceMemberRepository = namespaceMemberRepository;
    }

    /**
     * Returns the active grant identity to capture for an accepted ordinary submission.
     *
     * @param maySubmit whether the accepted request carried submit capability; the route policy
     *                  decides this before the domain is reached
     */
    public Optional<UUID> grantForSubmission(Namespace namespace,
                                             Skill skill,
                                             boolean newSkill,
                                             SkillVisibility targetVisibility,
                                             String submitterId,
                                             boolean maySubmit) {
        if (!maySubmit || targetVisibility != SkillVisibility.NAMESPACE_ONLY || !isActiveTeam(namespace)) {
            return Optional.empty();
        }
        if (!newSkill && skill.getVisibility() != SkillVisibility.NAMESPACE_ONLY) {
            return Optional.empty();
        }
        if (!submitterId.equals(skill.getOwnerId())) {
            return Optional.empty();
        }
        return activeGrant(namespace.getId(), submitterId);
    }

    /**
     * Plugin counterpart of the Skill overload: same capability, same scope, same owner rule.
     *
     * @param maySubmit whether the accepted request carried submit capability; the route policy
     *                  decides this before the domain is reached
     */
    public Optional<UUID> grantForSubmission(Namespace namespace,
                                             Plugin plugin,
                                             boolean newPlugin,
                                             PluginVisibility targetVisibility,
                                             String submitterId,
                                             boolean maySubmit) {
        if (!maySubmit || targetVisibility != PluginVisibility.NAMESPACE_ONLY || !isActiveTeam(namespace)) {
            return Optional.empty();
        }
        if (!newPlugin && plugin.getVisibility() != PluginVisibility.NAMESPACE_ONLY) {
            return Optional.empty();
        }
        if (!submitterId.equals(plugin.getOwnerId())) {
            return Optional.empty();
        }
        return activeGrant(namespace.getId(), submitterId);
    }

    /** Current grant identity of an ordinary member, or empty when the member is not eligible. */
    public Optional<UUID> activeGrant(Long namespaceId, String userId) {
        return namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .filter(member -> member.getRole() == NamespaceRole.MEMBER)
                .map(NamespaceMember::getTeamAutoPublicationGrantId);
    }

    public boolean isActiveTeam(Namespace namespace) {
        return namespace != null
                && namespace.getType() == NamespaceType.TEAM
                && namespace.getStatus() == NamespaceStatus.ACTIVE;
    }
}
