package com.scb.dshhub.domain.plugin;

import com.scb.dshhub.domain.namespace.NamespaceRole;

import java.util.Map;
import java.util.Set;

/**
 * Evaluates whether a caller may read a plugin based on publication state, visibility, ownership,
 * and namespace roles. Mirrors the skill-side checker so both label endpoints use the same rule shape.
 */
public class PluginVisibilityChecker {

    public boolean canAccess(Plugin plugin, String currentUserId, Map<Long, NamespaceRole> userNamespaceRoles) {
        return canAccess(plugin, currentUserId, userNamespaceRoles, Set.of());
    }

    public boolean canAccess(Plugin plugin, String currentUserId, Map<Long, NamespaceRole> userNamespaceRoles,
                             Set<String> platformRoles) {
        Map<Long, NamespaceRole> roles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (isSuperAdmin(platformRoles)) {
            return true;
        }
        if (plugin.isHidden()) {
            return isOwner(plugin, currentUserId) || isAdminOrAbove(roles.get(plugin.getNamespaceId()));
        }
        if (plugin.getLatestVersionId() == null) {
            return isOwner(plugin, currentUserId);
        }
        return switch (plugin.getVisibility()) {
            case PUBLIC -> true;
            case NAMESPACE_ONLY -> isOwner(plugin, currentUserId) || roles.containsKey(plugin.getNamespaceId());
            case PRIVATE -> isOwner(plugin, currentUserId) || isAdminOrAbove(roles.get(plugin.getNamespaceId()));
        };
    }

    private boolean isOwner(Plugin plugin, String currentUserId) {
        return currentUserId != null && currentUserId.equals(plugin.getOwnerId());
    }

    private boolean isAdminOrAbove(NamespaceRole role) {
        return role == NamespaceRole.ADMIN || role == NamespaceRole.OWNER;
    }

    private boolean isSuperAdmin(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }
}
