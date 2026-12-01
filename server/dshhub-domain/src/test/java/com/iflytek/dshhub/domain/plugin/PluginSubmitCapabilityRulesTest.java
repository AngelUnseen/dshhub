package com.iflytek.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.namespace.NamespaceType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T04 提交能力开关的判定矩阵。
 *
 * <p>覆盖 {@code {global on/off} × {PERSONAL, TEAM} × {team flag on/off} × {ACTIVE, FROZEN}} 全 16 格，
 * 且逐格断言 {@code available} 与 {@code reasonCode} 两个值——只断 {@code available} 会漏掉
 * "原因码错配"（例如全局关时团队空间必须报 {@code publishDisabled} 而不是 {@code reviewNotReady}）。
 */
class PluginSubmitCapabilityRulesTest {

    @Test
    @DisplayName("full matrix: global x kind x team flag x status")
    void fullMatrix() {
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE, true, true, true, null);
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE, true, false, true, null);
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.FROZEN, true, true, false,
                PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED);
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.FROZEN, true, false, false,
                PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED);

        assertRow(NamespaceType.TEAM, NamespaceStatus.ACTIVE, true, true, true, null);
        assertRow(NamespaceType.TEAM, NamespaceStatus.ACTIVE, true, false, false,
                PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY);
        assertRow(NamespaceType.TEAM, NamespaceStatus.FROZEN, true, true, false,
                PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED);
        assertRow(NamespaceType.TEAM, NamespaceStatus.FROZEN, true, false, false,
                PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY);

        // 全局关：无论个人/团队、开关、状态，一律 publishDisabled（运维止血优先于一切）。
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE, false, true, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE, false, false, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.FROZEN, false, true, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.GLOBAL, NamespaceStatus.FROZEN, false, false, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.TEAM, NamespaceStatus.ACTIVE, false, true, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.TEAM, NamespaceStatus.ACTIVE, false, false, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.TEAM, NamespaceStatus.FROZEN, false, true, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertRow(NamespaceType.TEAM, NamespaceStatus.FROZEN, false, false, false,
                PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
    }

    @Test
    @DisplayName("CATALOG namespace is not a team space: the team flag must not gate it")
    void catalogIsNotTeam() {
        assertRow(NamespaceType.CATALOG, NamespaceStatus.ACTIVE, true, false, true, null);
        assertThat(PluginSubmitCapabilityRules.kindOf(NamespaceType.CATALOG))
                .isEqualTo(PluginSubmitCapabilityRules.KIND_PERSONAL);
    }

    @Test
    @DisplayName("global off wins over the team flag: TEAM must report publishDisabled, not reviewNotReady")
    void globalOffOutranksTeamNotReady() {
        PluginSubmitCapabilityRules.Capability capability = PluginSubmitCapabilityRules.evaluate(
                NamespaceType.TEAM, NamespaceStatus.ACTIVE, false, false);
        assertThat(capability.available()).isFalse();
        assertThat(capability.reasonCode())
                .isEqualTo(PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED)
                .isNotEqualTo(PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY);
    }

    @Test
    @DisplayName("null status/type is fail-closed, never available")
    void nullsAreFailClosed() {
        assertThat(PluginSubmitCapabilityRules.evaluate(null, null, true, true).available()).isFalse();
        assertThat(PluginSubmitCapabilityRules.evaluate(NamespaceType.GLOBAL, null, true, true).available())
                .isFalse();
        assertThat(PluginSubmitCapabilityRules.evaluate(null, NamespaceStatus.ACTIVE, true, true).available())
                .isTrue();
        assertThat(PluginSubmitCapabilityRules.evaluate(NamespaceType.TEAM, NamespaceStatus.ACTIVE,
                true, false).available()).isFalse();
    }

    @Test
    @DisplayName("spaceLevelEnabled answers the namespace-only dimension (used by pluginSubmitEnabled)")
    void spaceLevelEnabledIgnoresTheGlobalSwitch() {
        assertThat(PluginSubmitCapabilityRules.spaceLevelEnabled(NamespaceType.GLOBAL,
                NamespaceStatus.ACTIVE, false)).isTrue();
        assertThat(PluginSubmitCapabilityRules.spaceLevelEnabled(NamespaceType.TEAM,
                NamespaceStatus.ACTIVE, false)).isFalse();
        assertThat(PluginSubmitCapabilityRules.spaceLevelEnabled(NamespaceType.TEAM,
                NamespaceStatus.ACTIVE, true)).isTrue();
        assertThat(PluginSubmitCapabilityRules.spaceLevelEnabled(NamespaceType.GLOBAL,
                NamespaceStatus.FROZEN, true)).isFalse();
        assertThat(PluginSubmitCapabilityRules.spaceLevelEnabled(NamespaceType.GLOBAL,
                NamespaceStatus.ARCHIVED, true)).isFalse();
    }

    @Test
    @DisplayName("a disabled capability must carry a reason and an enabled one must not")
    void capabilityInvariants() {
        assertThatThrownBy(() -> new PluginSubmitCapabilityRules.Capability(false, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PluginSubmitCapabilityRules.Capability(true, "publishDisabled"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(PluginSubmitCapabilityRules.Capability.allowed().reasonCode()).isNull();
        assertThat(PluginSubmitCapabilityRules.Capability.blocked("reviewNotReady").reasonCode())
                .isEqualTo("reviewNotReady");
    }

    private void assertRow(NamespaceType type,
                           NamespaceStatus status,
                           boolean globalPublishEnabled,
                           boolean teamSpaceSubmitEnabled,
                           boolean expectedAvailable,
                           String expectedReasonCode) {
        PluginSubmitCapabilityRules.Capability capability = PluginSubmitCapabilityRules.evaluate(
                type, status, globalPublishEnabled, teamSpaceSubmitEnabled);
        String label = "type=%s, status=%s, global=%s, teamFlag=%s"
                .formatted(type, status, globalPublishEnabled, teamSpaceSubmitEnabled);
        assertThat(capability.available()).as(label).isEqualTo(expectedAvailable);
        assertThat(capability.reasonCode()).as(label).isEqualTo(expectedReasonCode);
    }
}
