package com.scb.dshhub.domain.plugin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelType;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;


class PluginLabelServiceTest {

    @ParameterizedTest(name = "{0} {2} attach={3} allowed={4}")
    @MethodSource("permissions")
    void checksPermissionBeforeChangingLabels(String role, PluginVisibilityActor actor, LabelType type,
                                             boolean attach, boolean allowed) {
        var links = mock(PluginLabelRepository.class);
        var definitions = mock(LabelDefinitionRepository.class);
        var definition = mock(LabelDefinition.class);
        when(definition.getId()).thenReturn(8L);
        when(definition.getType()).thenReturn(type);
        var plugin = mock(Plugin.class);
        when(plugin.getId()).thenReturn(9L);
        when(plugin.getNamespaceId()).thenReturn(7L);
        when(plugin.getCreatedBy()).thenReturn("author");
        when(definitions.findBySlug("editor-pick")).thenReturn(Optional.of(definition));
        when(links.findByPluginId(9L)).thenReturn(attach ? List.of() : List.of(new PluginLabel(9L, 8L, "author")));
        var service = new PluginLabelService(links, definitions);

        if (!allowed) {
            assertThatThrownBy(() -> service.change(plugin, "editor-pick", actor, attach))
                    .isInstanceOf(DomainForbiddenException.class);
            verify(links, never()).save(any());
            verify(links, never()).delete(9L, 8L);
            return;
        }

        assertThat(service.change(plugin, "editor-pick", actor, attach)).isTrue();
        if (attach) {
            verify(links).save(any(PluginLabel.class));
        } else {
            verify(links).delete(9L, 8L);
        }
    }

    static Stream<Arguments> permissions() {
        return Stream.of(
                        new Role("author", PluginVisibilityActor.of("author", Set.of(), false), true),
                        new Role("namespace admin", PluginVisibilityActor.of("admin", Set.of(7L), Set.of(7L), false), true),
                        new Role("super admin", PluginVisibilityActor.of("super", Set.of(), true), true),
                        new Role("other member", PluginVisibilityActor.of("member", Set.of(7L), false), false),
                        new Role("non-member", PluginVisibilityActor.of("outsider", Set.of(), false), false))
                .flatMap(role -> Stream.of(LabelType.RECOMMENDED, LabelType.PRIVILEGED)
                        .flatMap(type -> Stream.of(true, false).map(attach -> Arguments.of(
                                role.name(), role.actor(), type, attach,
                                role.canManage() && (type == LabelType.RECOMMENDED || role.actor().superAdmin())))));
    }

    private record Role(String name, PluginVisibilityActor actor, boolean canManage) {}
}
