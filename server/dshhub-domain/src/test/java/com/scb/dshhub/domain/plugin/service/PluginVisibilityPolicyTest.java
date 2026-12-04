package com.scb.dshhub.domain.plugin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 唯一可见性判定入口的 S23/S24 回归保护（design §16，PRD §8.4）。
 * 六处调用方都必须消费同一份判定结果，不得各自拼条件。
 */
class PluginVisibilityPolicyTest {

    private static final Long NAMESPACE_ID = 42L;
    private static final String AUTHOR = "author-1";

    @Test
    void s23Fixture_onlyPublicPluginInPublicSpaceIsIndexed() {
        VisibilityDecision publicInPublic = decision(PluginVisibility.PUBLIC, true, PluginVisibilityActor.anonymous());
        assertThat(publicInPublic.inIndex()).isTrue();
        assertThat(publicInPublic.canView()).isTrue();
        assertThat(publicInPublic.statusKey()).isEqualTo(PluginVisibilityI18nKeys.STATUS_PUBLISHED);
        assertThat(publicInPublic.noticeKey()).isNull();

        for (PluginVisibility visibility : PluginVisibility.values()) {
            for (boolean namespacePublic : new boolean[] {true, false}) {
                if (visibility == PluginVisibility.PUBLIC && namespacePublic) {
                    continue;
                }
                VisibilityDecision filtered = decision(visibility, namespacePublic, PluginVisibilityActor.anonymous());
                assertThat(filtered.inIndex())
                        .as("visibility=%s namespacePublic=%s must be filtered", visibility, namespacePublic)
                        .isFalse();
                assertThat(filtered.canView())
                        .as("anonymous actor must not see a restricted plugin")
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
                assertThatCode(() -> decision(visibility, namespacePublic, PluginVisibilityActor.anonymous()))
                        .as("visibility=%s namespacePublic=%s must not throw", visibility, namespacePublic)
                        .doesNotThrowAnyException();
            }
        }
    }

    @Test
    void s24CounterExample_namespaceOnlyInPublicSpaceStillShowsNamespaceOnly() {
        VisibilityDecision decision = decision(PluginVisibility.NAMESPACE_ONLY, true,
                PluginVisibilityActor.anonymous());

        assertThat(decision.statusKey()).isEqualTo(PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY);
        assertThat(decision.statusKey()).isNotEqualTo(PluginVisibilityI18nKeys.STATUS_PUBLISHED);
        assertThat(decision.noticeKey()).isEqualTo(PluginVisibilityI18nKeys.NOTICE_NAMESPACE_ONLY);
        assertThat(decision.inIndex()).isFalse();
    }

    @Test
    void fourStatusRowsMatchTheDecisionTable() {
        assertThat(decision(PluginVisibility.NAMESPACE_ONLY, true, PluginVisibilityActor.anonymous()).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY);
        assertThat(decision(PluginVisibility.PRIVATE, true, PluginVisibilityActor.anonymous()).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_PRIVATE);
        assertThat(decision(PluginVisibility.PRIVATE, false, PluginVisibilityActor.anonymous()).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_PRIVATE);
        assertThat(decision(PluginVisibility.PUBLIC, false, PluginVisibilityActor.anonymous()).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE);
        assertThat(decision(PluginVisibility.NAMESPACE_ONLY, false, PluginVisibilityActor.anonymous()).statusKey())
                .isEqualTo(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE);
    }

    @Test
    void restrictedPluginIsVisibleToAuthorMemberOrPlatformAdminOnly() {
        Plugin plugin = plugin(PluginVisibility.NAMESPACE_ONLY);
        PluginNamespaceContext namespace = namespace(true);

        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of(AUTHOR, Set.of(), false)).canView()).isTrue();
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("member", Set.of(NAMESPACE_ID), false)).canView()).isTrue();
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("admin", Set.of(), true)).canView()).isTrue();
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("outsider", Set.of(), false)).canView()).isFalse();
    }

    @Test
    void privateRowIsVisibleToAuthorNamespaceAdminOrSuperAdmin() {
        Plugin plugin = plugin(PluginVisibility.PRIVATE);
        PluginNamespaceContext namespace = namespace(true);

        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.anonymous()).canView()).isFalse();
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("outsider", Set.of(), Set.of(), false)).canView()).isFalse();
        // 普通空间成员看 PRIVATE 必须 false（这是上一版漏判的根因）
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("member", Set.of(NAMESPACE_ID), Set.of(), false)).canView()).isFalse();
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of(AUTHOR, Set.of(), Set.of(), false)).canView()).isTrue();
        // 空间 OWNER / ADMIN 可见（技能侧 isAdminOrAbove 同口径）
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("space-admin", Set.of(NAMESPACE_ID), Set.of(NAMESPACE_ID), false)).canView())
                .isTrue();
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("super-admin", Set.of(), Set.of(), true)).canView()).isTrue();

        // 无论谁可见，PRIVATE 都不进索引。
        assertThat(PluginVisibilityPolicy.evaluate(plugin, namespace,
                PluginVisibilityActor.of("space-admin", Set.of(NAMESPACE_ID), Set.of(NAMESPACE_ID), false)).inIndex())
                .isFalse();
    }

    @Test
    void namespaceAdminOfAnotherNamespaceCannotSeePrivatePlugin() {
        // 治理身份绑定在具体空间上：别的空间的 OWNER / ADMIN 不获得本空间的可见权。
        assertThat(PluginVisibilityPolicy.evaluate(plugin(PluginVisibility.PRIVATE), namespace(true),
                PluginVisibilityActor.of("other-admin", Set.of(), Set.of(999L), false)).canView()).isFalse();
    }

    @Test
    void memberSeesNamespaceOnlyButNotPrivate() {
        PluginNamespaceContext namespace = namespace(true);
        PluginVisibilityActor member = PluginVisibilityActor.of("member", Set.of(NAMESPACE_ID), Set.of(), false);

        // 两档语义不能共用一条规则：同一成员在 NAMESPACE_ONLY 可见、在 PRIVATE 不可见。
        assertThat(PluginVisibilityPolicy.evaluate(plugin(PluginVisibility.NAMESPACE_ONLY), namespace, member).canView())
                .isTrue();
        assertThat(PluginVisibilityPolicy.evaluate(plugin(PluginVisibility.PRIVATE), namespace, member).canView())
                .isFalse();
    }

    @Test
    void publicScopeInPrivateSpaceRemainsFilteredForMembers() {
        VisibilityDecision memberDecision = decision(PluginVisibility.PUBLIC, false,
                PluginVisibilityActor.of("member", Set.of(NAMESPACE_ID), false));

        assertThat(memberDecision.inIndex()).isFalse();
        assertThat(memberDecision.canView()).isTrue();
        assertThat(memberDecision.statusKey()).isEqualTo(PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE);
        assertThat(memberDecision.noticeKey()).isEqualTo(PluginVisibilityI18nKeys.NOTICE_SPACE_PRIVATE);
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

    private static VisibilityDecision decision(PluginVisibility visibility,
                                               boolean namespacePublic,
                                               PluginVisibilityActor actor) {
        return PluginVisibilityPolicy.evaluate(plugin(visibility), namespace(namespacePublic), actor);
    }

    private static Plugin plugin(PluginVisibility visibility) {
        return new Plugin(NAMESPACE_ID, "demo", "my-plugin", AUTHOR, visibility);
    }

    private static PluginNamespaceContext namespace(boolean isPublic) {
        return new PluginNamespaceContext(NAMESPACE_ID, "team-a", isPublic);
    }
}
