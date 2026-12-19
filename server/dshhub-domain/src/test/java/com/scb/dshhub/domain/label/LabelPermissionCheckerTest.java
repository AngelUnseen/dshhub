package com.scb.dshhub.domain.label;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.suite.SkillSuite;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class LabelPermissionCheckerTest {

    private final LabelPermissionChecker checker = new LabelPermissionChecker(
            org.mockito.Mockito.mock(com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy.class),
            org.mockito.Mockito.mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class));
    private final SkillSuite suite = new SkillSuite(1L, "starter", "Starter", "author");

    @Test
    void suiteCreatorCanUseRecommendedLabelWhileStillNamespaceMember() {
        assertThat(checker.canManageSuiteLabel(
                suite, label(LabelType.RECOMMENDED), "author",
                Map.of(1L, NamespaceRole.MEMBER), Set.of())).isTrue();
    }

    @Test
    void unrelatedNamespaceMemberCannotManageSuiteLabels() {
        assertThat(checker.canManageSuiteLabel(
                suite, label(LabelType.RECOMMENDED), "other",
                Map.of(1L, NamespaceRole.MEMBER), Set.of())).isFalse();
    }

    @Test
    void namespaceAdminCanUseRecommendedButNotPrivilegedLabel() {
        assertThat(checker.canManageSuiteLabel(
                suite, label(LabelType.RECOMMENDED), "admin",
                Map.of(1L, NamespaceRole.ADMIN), Set.of())).isTrue();
        assertThat(checker.canManageSuiteLabel(
                suite, label(LabelType.PRIVILEGED), "admin",
                Map.of(1L, NamespaceRole.ADMIN), Set.of())).isFalse();
    }

    @Test
    void superAdminCanUsePrivilegedLabel() {
        assertThat(checker.canManageSuiteLabel(
                suite, label(LabelType.PRIVILEGED), "platform-admin",
                Map.of(), Set.of("SUPER_ADMIN"))).isTrue();
    }

    @Test
    void realMembershipPolicyRevokesRemovedOwnerButPreservesAdminAndRejoinedOwner() {
        var namespaces = org.mockito.Mockito.mock(com.scb.dshhub.domain.namespace.NamespaceRepository.class);
        var members = org.mockito.Mockito.mock(com.scb.dshhub.domain.namespace.NamespaceMemberRepository.class);
        var namespace = new com.scb.dshhub.domain.namespace.Namespace("team", "Team", "admin");
        org.mockito.Mockito.when(namespaces.findById(1L)).thenReturn(java.util.Optional.of(namespace));
        var policy = new com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy(namespaces, members);
        var realChecker = new LabelPermissionChecker(policy,
                org.mockito.Mockito.mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class));
        var skill = new com.scb.dshhub.domain.skill.Skill(1L, "demo", "author",
                com.scb.dshhub.domain.skill.SkillVisibility.PRIVATE);
        assertThat(realChecker.canManageSkillLabel(skill, label(LabelType.RECOMMENDED), "author", Map.of(), Set.of())).isFalse();
        assertThat(realChecker.canManageSkillLabel(skill, label(LabelType.RECOMMENDED), "admin", Map.of(1L, NamespaceRole.ADMIN), Set.of())).isTrue();
        assertThat(realChecker.canManageSkillLabel(skill, label(LabelType.PRIVILEGED), "author", Map.of(), Set.of("SUPER_ADMIN"))).isTrue();
        org.mockito.Mockito.when(members.findByNamespaceIdAndUserId(1L, "author"))
                .thenReturn(java.util.Optional.of(org.mockito.Mockito.mock(com.scb.dshhub.domain.namespace.NamespaceMember.class)));
        assertThat(realChecker.canManageSkillLabel(skill, label(LabelType.RECOMMENDED), "author", Map.of(1L, NamespaceRole.MEMBER), Set.of())).isTrue();
    }

    @Test
    void pluginLabelsFollowTheSameReadOnlyRuleAsSkills() {
        var namespaces = org.mockito.Mockito.mock(com.scb.dshhub.domain.namespace.NamespaceRepository.class);
        var members = org.mockito.Mockito.mock(com.scb.dshhub.domain.namespace.NamespaceMemberRepository.class);
        var pluginPolicy = new com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy(namespaces, members);
        var realChecker = new LabelPermissionChecker(
                org.mockito.Mockito.mock(com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy.class), pluginPolicy);
        var plugin = org.mockito.Mockito.mock(com.scb.dshhub.domain.plugin.Plugin.class);
        var namespace = org.mockito.Mockito.mock(com.scb.dshhub.domain.namespace.Namespace.class);
        org.mockito.Mockito.when(plugin.getOwnerId()).thenReturn("author");
        org.mockito.Mockito.when(plugin.getNamespaceId()).thenReturn(1L);
        org.mockito.Mockito.when(namespaces.findById(1L)).thenReturn(java.util.Optional.of(namespace));
        org.mockito.Mockito.when(namespace.getType()).thenReturn(com.scb.dshhub.domain.namespace.NamespaceType.TEAM);
        org.mockito.Mockito.when(members.findByNamespaceIdAndUserId(1L, "author"))
                .thenReturn(java.util.Optional.empty());

        // 被移出 TEAM 空间的作者：读路径扣掉管理权，写路径（标签）同样拒绝。
        assertThat(realChecker.canManagePluginLabel(
                plugin, label(LabelType.RECOMMENDED), "author", Map.of(), Set.of())).isFalse();

        org.mockito.Mockito.when(members.findByNamespaceIdAndUserId(1L, "author"))
                .thenReturn(java.util.Optional.of(org.mockito.Mockito.mock(
                        com.scb.dshhub.domain.namespace.NamespaceMember.class)));
        assertThat(realChecker.canManagePluginLabel(
                plugin, label(LabelType.RECOMMENDED), "author", Map.of(1L, NamespaceRole.MEMBER), Set.of())).isTrue();
    }

    private LabelDefinition label(LabelType type) {
        return new LabelDefinition("verified", type, true, 0, "creator");
    }
}
