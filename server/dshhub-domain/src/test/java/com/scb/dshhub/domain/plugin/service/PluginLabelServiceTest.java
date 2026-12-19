package com.scb.dshhub.domain.plugin.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelPermissionChecker;
import com.scb.dshhub.domain.label.LabelType;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.PluginLabelRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 与 {@code SkillLabelServiceTest} 逐条对应：同一个权限矩阵、同一套幂等 / 缺失分支。
 *
 * <p>权限判定用真实 {@link LabelPermissionChecker}（只把技能专属的
 * {@link SkillOwnerAccessPolicy} 换成 mock，插件路径不会用到它）。
 */
class PluginLabelServiceTest {

    private static final Long PLUGIN_ID = 10L;
    private static final Long LABEL_ID = 20L;
    private static final String LABEL_SLUG = "editor-pick";

    private final PluginRepository pluginRepository = mock(PluginRepository.class);
    private final LabelDefinitionRepository labelDefinitionRepository = mock(LabelDefinitionRepository.class);
    private final PluginLabelRepository pluginLabelRepository = mock(PluginLabelRepository.class);
    private final LabelPermissionChecker labelPermissionChecker = mock(LabelPermissionChecker.class);

    @Test
    void constructorShouldRejectNonPositivePerPluginLimit() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> new PluginLabelService(
                pluginRepository,
                labelDefinitionRepository,
                pluginLabelRepository,
                labelPermissionChecker,
                0
        ));

        assertEquals("dshhub.label.max-per-plugin must be greater than 0", ex.getMessage());
    }

    @ParameterizedTest(name = "{0} attach {4}: allowed={5}")
    @MethodSource("pluginLabelPermissions")
    void attachUsesActualPermissionChecker(String role, String userId,
                                           Map<Long, NamespaceRole> namespaceRoles,
                                           Set<String> platformRoles, LabelType type,
                                           boolean allowed) throws Exception {
        PluginLabelService service = serviceWithRealChecker(type);
        if (!allowed) {
            assertThrows(DomainForbiddenException.class, () -> service.attachLabel(
                    PLUGIN_ID, LABEL_SLUG, userId, namespaceRoles, platformRoles));
            verifyNoInteractions(pluginLabelRepository);
            return;
        }
        when(pluginLabelRepository.findByPluginId(PLUGIN_ID)).thenReturn(List.of());
        when(pluginLabelRepository.findByPluginIdAndLabelId(PLUGIN_ID, LABEL_ID)).thenReturn(Optional.empty());
        when(pluginLabelRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        PluginLabel attached = service.attachLabel(PLUGIN_ID, LABEL_SLUG, userId, namespaceRoles, platformRoles);

        assertEquals(PLUGIN_ID, attached.getPluginId());
        assertEquals(LABEL_ID, attached.getLabelId());
        assertEquals(userId, attached.getCreatedBy());
        verify(pluginLabelRepository).save(attached);
    }

    @ParameterizedTest(name = "{0} detach {4}: allowed={5}")
    @MethodSource("pluginLabelPermissions")
    void detachUsesActualPermissionChecker(String role, String userId,
                                           Map<Long, NamespaceRole> namespaceRoles,
                                           Set<String> platformRoles, LabelType type,
                                           boolean allowed) throws Exception {
        PluginLabelService service = serviceWithRealChecker(type);
        if (!allowed) {
            assertThrows(DomainForbiddenException.class, () -> service.detachLabel(
                    PLUGIN_ID, LABEL_SLUG, userId, namespaceRoles, platformRoles));
            verifyNoInteractions(pluginLabelRepository);
            return;
        }
        PluginLabel attached = new PluginLabel(PLUGIN_ID, LABEL_ID, "original-author");
        when(pluginLabelRepository.findByPluginIdAndLabelId(PLUGIN_ID, LABEL_ID)).thenReturn(Optional.of(attached));

        service.detachLabel(PLUGIN_ID, LABEL_SLUG, userId, namespaceRoles, platformRoles);

        verify(pluginLabelRepository).delete(attached);
    }

    @Test
    void attachRejectsTheEleventhLabel() throws Exception {
        PluginLabelService service = serviceWithRealChecker(LabelType.RECOMMENDED);
        when(pluginLabelRepository.findByPluginId(PLUGIN_ID)).thenReturn(fullLabelSet());

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () -> service.attachLabel(
                PLUGIN_ID, LABEL_SLUG, "author", Map.of(), Set.of()));

        assertEquals("label.plugin.too_many", ex.messageCode());
        verify(pluginLabelRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void attachIsIdempotentForAnAlreadyAttachedLabel() throws Exception {
        PluginLabelService service = serviceWithRealChecker(LabelType.RECOMMENDED);
        PluginLabel existing = new PluginLabel(PLUGIN_ID, LABEL_ID, "original-author");
        when(pluginLabelRepository.findByPluginId(PLUGIN_ID)).thenReturn(List.of(existing));
        when(pluginLabelRepository.findByPluginIdAndLabelId(PLUGIN_ID, LABEL_ID)).thenReturn(Optional.of(existing));

        PluginLabel attached = service.attachLabel(PLUGIN_ID, LABEL_SLUG, "author", Map.of(), Set.of());

        assertEquals(existing, attached);
        verify(pluginLabelRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void detachRejectsLabelsThatAreNotAttached() throws Exception {
        PluginLabelService service = serviceWithRealChecker(LabelType.RECOMMENDED);
        when(pluginLabelRepository.findByPluginIdAndLabelId(PLUGIN_ID, LABEL_ID)).thenReturn(Optional.empty());

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () -> service.detachLabel(
                PLUGIN_ID, LABEL_SLUG, "author", Map.of(), Set.of()));

        assertEquals("label.plugin.not_found", ex.messageCode());
        verify(pluginLabelRepository, org.mockito.Mockito.never()).delete(any());
    }

    @Test
    void missingPluginAndUnknownLabelAreBadRequests() {
        PluginLabelService service = new PluginLabelService(pluginRepository, labelDefinitionRepository,
                pluginLabelRepository, labelPermissionChecker, 10);
        when(pluginRepository.findById(PLUGIN_ID)).thenReturn(Optional.empty());

        DomainBadRequestException missingPlugin = assertThrows(DomainBadRequestException.class,
                () -> service.attachLabel(PLUGIN_ID, LABEL_SLUG, "author", Map.of(), Set.of()));
        assertEquals("error.plugin.notFound", missingPlugin.messageCode());

        when(pluginRepository.findById(PLUGIN_ID)).thenReturn(Optional.of(new Plugin(1L, "demo", "dsh-demo",
                "author", PluginVisibility.PUBLIC)));
        when(labelDefinitionRepository.findBySlugIgnoreCase(LABEL_SLUG)).thenReturn(Optional.empty());

        DomainBadRequestException unknownLabel = assertThrows(DomainBadRequestException.class,
                () -> service.attachLabel(PLUGIN_ID, LABEL_SLUG, "author", Map.of(), Set.of()));
        assertEquals("label.not_found", unknownLabel.messageCode());
    }

    private PluginLabelService serviceWithRealChecker(LabelType type) throws Exception {
        Plugin plugin = new Plugin(1L, "demo", "dsh-demo", "author", PluginVisibility.PUBLIC);
        LabelDefinition label = new LabelDefinition(LABEL_SLUG, type, true, 0, "creator");
        setId(plugin, PLUGIN_ID);
        setId(label, LABEL_ID);
        when(pluginRepository.findById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(labelDefinitionRepository.findBySlugIgnoreCase(LABEL_SLUG)).thenReturn(Optional.of(label));
        return new PluginLabelService(pluginRepository, labelDefinitionRepository, pluginLabelRepository,
                new LabelPermissionChecker(mock(SkillOwnerAccessPolicy.class), mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class)), 10);
    }

    private List<PluginLabel> fullLabelSet() {
        return IntStream.rangeClosed(1, 10)
                .mapToObj(index -> new PluginLabel(PLUGIN_ID, (long) index, "author"))
                .toList();
    }

    private static Stream<Arguments> pluginLabelPermissions() {
        return Stream.of(LabelType.RECOMMENDED, LabelType.PRIVILEGED).flatMap(type -> Stream.of(
                Arguments.of("plugin owner", "author", Map.of(1L, NamespaceRole.MEMBER), Set.of(), type,
                        type == LabelType.RECOMMENDED),
                Arguments.of("namespace admin", "admin", Map.of(1L, NamespaceRole.ADMIN), Set.of(), type,
                        type == LabelType.RECOMMENDED),
                Arguments.of("namespace owner", "ns-owner", Map.of(1L, NamespaceRole.OWNER), Set.of(), type,
                        type == LabelType.RECOMMENDED),
                Arguments.of("other namespace admin", "other-admin", Map.of(2L, NamespaceRole.ADMIN), Set.of(), type, false),
                Arguments.of("ordinary member", "member", Map.of(1L, NamespaceRole.MEMBER), Set.of(), type, false),
                Arguments.of("platform skill admin", "skill-admin", Map.of(), Set.of("SKILL_ADMIN"), type, false),
                Arguments.of("super admin", "super-admin", Map.of(), Set.of("SUPER_ADMIN"), type, true)));
    }

    private void setId(Object entity, Long id) throws Exception {
        var field = entity.getClass().getDeclaredField("id");
        field.setAccessible(true);
        field.set(entity, id);
    }
}
