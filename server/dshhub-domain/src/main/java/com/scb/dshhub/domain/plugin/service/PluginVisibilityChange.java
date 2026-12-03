package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.util.List;
import java.util.Map;

public final class PluginVisibilityChange {
    private PluginVisibilityChange() {}

    public static boolean narrow(Plugin plugin, PluginVisibility requested, PluginVisibilityActor actor) {
        if (!PluginLabelService.canManage(plugin, actor)) {
            throw new PluginApiException("PLUGIN_AUTH_NO_PERMISSION", "plugin.error.noPermission");
        }
        PluginVisibility current = plugin.getVisibility();
        if (current == requested) {
            return false;
        }
        if (requested == PluginVisibility.PUBLIC || current == PluginVisibility.PRIVATE) {
            throw new PluginApiException("PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING",
                    "plugin.error.visibilityWidenPending", Map.of("current", current, "requested", requested,
                            "allowedDirections", List.of("PUBLIC->NAMESPACE_ONLY", "PUBLIC->PRIVATE", "NAMESPACE_ONLY->PRIVATE")));
        }
        plugin.setVisibility(requested);
        return true;
    }
}
