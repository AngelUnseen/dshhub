package com.scb.dshhub.domain.plugin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 唯一可见性判定入口的 S23/S24 回归保护（design §16，PRD §8.4）。
 * 六处调用方都必须消费同一份判定结果，不得各自拼条件。
 *
 * <p>调用方身份与技能侧 {@code SkillVisibilityCheckerTest} 同形：
 * {@code userId + namespaceId → role + platformRoles} 三个参数，不再构造调用方投影对象。
 */
class PluginVisibilityPolicyTest {

    private static final Long NAMESPACE_ID = 42L;
    private static final String AUTHOR = "author-1";

    @Test
    void s23Fixture_onlyPublicPluginInPublicSpaceIsIndexed() {
        VisibilityDecision publicInPublic = decision(PluginVisibility.PUBLIC, true);
        assertThat(publicInPublic.inIndex()).isTrue();
        assertThat(publicInPublic.canView()).isTrue();
        assertThat(publicInPublic.statusKey()).isEqualTo(PluginVisibilityI18nKeys.STATUS_PUBLISHED);
        assertThat(publicInPublic.noticeKey()).isNull();

        for (PluginVisibility visibility : PluginVisibility.values()) {
            for (boolean namespacePublic : new boolean[] {true, false}) {
                if (visibility == PluginVisibility.PUBLIC && namespacePublic) {
                    continue;
                }
                VisibilityDecision filtered = decision(visibility, namespacePublic);
                assertThat(filtered.inIndex())
                        .as("visibility=%s namespacePublic=%s must be filtered", visibility, namespacePublic)
                        .isFalse();
                assertThat(filtered.canView())
                        .as("anonymous caller must not see a restricted plugin")
                        .isFalse();
                // 过滤不是构建失败：被过滤时判定结果依然完整，不应抛错或中断索引构建。
                assertThat(filtered.statusKey()).isNotBlank();
                assertThat(filtered.noticeKey()).isNotBlank();
            }
        }
    }

    @Test
    void s23_nonPublicScopesNeverFailTheDecision() {
        for (PluginVisibility visibility : PluginVisibility.values()) {
            for (boolean namespacePublic : new boolean[] {true, false}) {
                assertThatCode(() -> decision(visibility, namespacePublic))
                        .as("visibility=%s namespacePublic=%s must not throw", visibility, namespacePublic)
                        .doesNotThrowAnyException();
            }
        }
    }

    @Test
    void s24CounterExample_namespaceOnlyInPublicSpaceStillShowsNamespaceOnly() {
        VisibilityDecision decision = decision(PluginVisibility.NAMESPACE_ONLY, true);

        assertThat(decision.statusKey()).isEqualTo(PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY);
        assertThat(decision.statusKey()).isNotEqualTo(PluginVisibilityI18nKeys.STATUS_PUBLISHED);
        assertThat(decision.noticeKey()).isEqualTo(PluginVisibilityI18nKeys.NOTICE_NAMESPACE_ONLY);
        assertThat(decision.inIndex()).isFalse();
    }

    @Test
    void fourStatusRowsMatchTheDecisionTable() {
        assertThat(decision(PluginVisibility.NAMESPACE_ONLY, true).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY);
        assertThat(decision(PluginVisibility.PRIVATE, true).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_PRIVATE);
        assertThat(decision(PluginVisibility.PRIVATE, false).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_PRIVATE);
        assertThat(decision(PluginVisibility.PUBLIC, false).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE);
        assertThat(decision(PluginVisibility.NAMESPACE_ONLY, false).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE);
    }

    @Test
    void restrictedPluginIsVisibleToAuthorMemberOrPlatformAdminOnly() {
        Plugin plugin = plugin(PluginVisibility.NAMESPACE_ONLY);
        PluginNamespaceContext namespace = namespace(true);

        assertThat(view(plugin, namespace, AUTHOR, Map.of(), Set.of())).isTrue();
        assertThat(view(plugin, namespace, "member", memberOf(NAMESPACE_ID), Set.of())).isTrue();
        assertThat(view(plugin, namespace, "admin", adminOf(NAMESPACE_ID), Set.of())).isTrue();
        assertThat(view(plugin, namespace, "platform", Map.of(), Set.of("SUPER_ADMIN"))).isTrue();
        assertThat(view(plugin, namespace, "outsider", Map.of(), Set.of())).isFalse();
    }

    @Test
    void privateRowIsVisibleToAuthorNamespaceAdminOrSuperAdmin() {
        Plugin plugin = plugin(PluginVisibility.PRIVATE);
        PluginNamespaceContext namespace = namespace(true);

        assertThat(view(plugin, namespace, null, Map.of(), Set.of())).isFalse();
        assertThat(view(plugin, namespace, "outsider", Map.of(), Set.of())).isFalse();
        // 普通空间成员看 PRIVATE 必须 false（这是上一版漏判的根因）
        assertThat(view(plugin, namespace, "member", memberOf(NAMESPACE_ID), Set.of())).isFalse();
        assertThat(view(plugin, namespace, AUTHOR, Map.of(), Set.of())).isTrue();
        // 空间 OWNER / ADMIN 可见（技能侧 isAdminOrAbove 同口径）
        assertThat(view(plugin, namespace, "space-admin", adminOf(NAMESPACE_ID), Set.of())).isTrue();
        assertThat(view(plugin, namespace, "super-admin", Map.of(), Set.of("SUPER_ADMIN"))).isTrue();

        // 无论谁可见，PRIVATE 都不进索引。
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace, "space-admin",
                adminOf(NAMESPACE_ID), Set.of()).inIndex()).isFalse();
    }

    @Test
    void namespaceAdminOfAnotherNamespaceCannotSeePrivatePlugin() {
        // 治理身份绑定在具体空间上：别的空间的 OWNER / ADMIN 不获得本空间的可见权。
        assertThat(view(plugin(PluginVisibility.PRIVATE), namespace(true), "other-admin",
                adminOf(999L), Set.of())).isFalse();
    }

    @Test
    void memberSeesNamespaceOnlyButNotPrivate() {
        PluginNamespaceContext namespace = namespace(true);

        // 两档语义不能共用一条规则：同一成员在 NAMESPACE_ONLY 可见、在 PRIVATE 不可见。
        assertThat(view(plugin(PluginVisibility.NAMESPACE_ONLY), namespace, "member",
                memberOf(NAMESPACE_ID), Set.of())).isTrue();
        assertThat(view(plugin(PluginVisibility.PRIVATE), namespace, "member",
                memberOf(NAMESPACE_ID), Set.of())).isFalse();
    }

    @Test
    void publicScopeInPrivateSpaceRemainsFilteredForMembers() {
        VisibilityDecision memberDecision = PluginVisibilityPolicy.evaluate(
                plugin(PluginVisibility.PUBLIC), namespace(false), "member", memberOf(NAMESPACE_ID), Set.of());

        assertThat(memberDecision.inIndex()).isFalse();
        assertThat(memberDecision.canView()).isTrue();
        assertThat(memberDecision.statusKey()).isEqualTo(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE);
        assertThat(memberDecision.noticeKey()).isEqualTo(PluginVisibilityI18nKeys.NOTICE_SPACE_PRIVATE);
    }

    @Test
    void nullRolesAndPlatformRolesAreTreatedAsAnonymous() {
        // 控制器在匿名分支可能拿到 null：不能抛 NPE，也不能因此放行。
        VisibilityDecision decision = PluginVisibilityPolicy.evaluate(
                plugin(PluginVisibility.PRIVATE), namespace(true), null, null, null);

        assertThat(decision.canView()).isFalse();
        assertThat(decision.inIndex()).isFalse();
    }

    @Test
    void rolesOfRestoresAdminAndMemberFromIdSets() {
        // 搜索侧只有 id 集合：还原成角色表后，治理身份不能被降级成普通成员。
        Map<Long, NamespaceRole> roles = PluginVisibilityPolicy.rolesOf(Set.of(1L, 2L), Set.of(2L));

        assertThat(roles).containsEntry(1L, NamespaceRole.MEMBER)
                .containsEntry(2L, NamespaceRole.ADMIN)
                .hasSize(2);
        assertThat(PluginVisibilityPolicy.rolesOf(Set.of(), Set.of())).isEmpty();
        assertThat(PluginVisibilityPolicy.rolesOf(null, null)).isEmpty();
    }

    @Test
    void i18nKeysAreTheFrozenOnesFromDesignSection10_5() {
        assertThat(PluginVisibilityI18nKeys.STATUS_PUBLISHED).isEqualTo("plugin.visibility.status.published");
        assertThat(PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY)
                .isEqualTo("plugin.visibility.status.namespaceOnly");
        assertThat(PluginVisibilityI18nKeys.STATUS_PRIVATE).isEqualTo("plugin.visibility.status.private");
        assertThat(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE)
                .isEqualTo("plugin.visibility.status.spacePrivate");
        assertThat(PluginVisibilityI18nKeys.NOTICE_NAMESPACE_ONLY)
                .isEqualTo("plugin.visibility.notice.namespaceOnly");
        assertThat(PluginVisibilityI18nKeys.NOTICE_PRIVATE).isEqualTo("plugin.visibility.notice.private");
        assertThat(PluginVisibilityI18nKeys.NOTICE_SPACE_PRIVATE)
                .isEqualTo("plugin.visibility.notice.spacePrivate");
    }

    /** 匿名调用方（{@code userId = null} + 空角色表）。 */
    private static VisibilityDecision decision(PluginVisibility visibility, boolean namespacePublic) {
        return PluginVisibilityPolicy.evaluate(plugin(visibility), namespace(namespacePublic), null,
                Map.of(), Set.of());
    }

    private static boolean view(Plugin plugin, PluginNamespaceContext namespace, String userId,
                                Map<Long, NamespaceRole> roles, Set<String> platformRoles) {
        return PluginVisibilityPolicy.evaluate(plugin, namespace, userId, roles, platformRoles).canView();
    }

    private static Map<Long, NamespaceRole> memberOf(Long namespaceId) {
        return Map.of(namespaceId, NamespaceRole.MEMBER);
    }

    private static Map<Long, NamespaceRole> adminOf(Long namespaceId) {
        return Map.of(namespaceId, NamespaceRole.ADMIN);
    }

    private static Plugin plugin(PluginVisibility visibility) {
        return new Plugin(NAMESPACE_ID, "demo", "my-plugin", AUTHOR, visibility);
    }

    private static PluginNamespaceContext namespace(boolean isPublic) {
        return new PluginNamespaceContext(NAMESPACE_ID, "team-a", isPublic);
    }
}
