package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelPermissionChecker;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class PluginLabelService {
    private final PluginLabelRepository labels;
    private final LabelDefinitionRepository definitions;

    public PluginLabelService(PluginLabelRepository labels, LabelDefinitionRepository definitions) {
        this.labels = labels;
        this.definitions = definitions;
    }

    public static boolean canManage(Plugin plugin, PluginVisibilityActor actor) {
        return actor != null && actor.id() != null && (actor.superAdmin()
                || actor.isAuthorOf(plugin) || actor.adminNamespaceIds().contains(plugin.getNamespaceId()));
    }

    /** The caller locks the plugin row to serialize edits and retries. */
    public boolean change(Plugin plugin, String slug, PluginVisibilityActor actor, boolean attach) {
        if (!canManage(plugin, actor)) {
            throw new DomainForbiddenException("error.forbidden");
        }
        LabelDefinition definition = definitions.findBySlug(slug).orElse(null);
        if (definition == null) {
            if (!attach) {
                return false;
            }
            throw new DomainNotFoundException("label.not_found", slug);
        }
        if (!LabelPermissionChecker.canManageLabelType(definition.getType(), actor.superAdmin())) {
            throw new DomainForbiddenException("error.forbidden");
        }
        boolean attached = labels.findByPluginId(plugin.getId()).stream()
                .anyMatch(link -> Objects.equals(link.getLabelId(), definition.getId()));
        if (attached == attach) {
            return false;
        }
        if (attach) {
            labels.save(new PluginLabel(plugin.getId(), definition.getId(), actor.id()));
        } else {
            labels.delete(plugin.getId(), definition.getId());
        }
        return true;
    }
}
