package com.scb.dshhub.domain.plugin.submit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.validation.PluginSlugRules;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 退避、载荷键与分流规则的纯函数断言（design §5.3 / §4.2）。 */
class PluginSubmitRulesTest {

    @Test
    void backoffDoublesAndCapsAtFiveMinutes() {
        PluginSubmitRetryPolicy policy = PluginSubmitRetryPolicy.defaults();

        assertThat(policy.backoff(1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.backoff(2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.backoff(3)).isEqualTo(Duration.ofSeconds(8));
        assertThat(policy.backoff(8)).isEqualTo(Duration.ofSeconds(256));
        assertThat(policy.backoff(9)).isEqualTo(PluginSubmitRetryPolicy.MAX_BACKOFF);
        assertThat(policy.backoff(30)).isEqualTo(Duration.ofMinutes(5));
        assertThat(policy.backoff(0)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.maxAttempts()).isEqualTo(5);
    }

    @Test
    void maxAttemptsIsExhaustedAtTheBoundary() {
        PluginSubmitRetryPolicy policy = new PluginSubmitRetryPolicy(3);

        assertThat(policy.exhausted(2)).isFalse();
        assertThat(policy.exhausted(3)).isTrue();
        assertThat(policy.exhausted(4)).isTrue();
        assertThatThrownBy(() -> new PluginSubmitRetryPolicy(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void npmPayloadFreezesResolvedVersionAndTimestamp() {
        Instant frozenAt = Instant.parse("2026-11-30T09:00:00Z");

        Map<String, Object> payload = PluginSubmitPayload.npm(
                "@team/bar", "1.0.0", frozenAt, PluginVisibility.NAMESPACE_ONLY);

        assertThat(payload).containsEntry("packageName", "@team/bar")
                .containsEntry("resolvedVersion", "1.0.0")
                .containsEntry("resolvedAt", "2026-11-30T09:00:00Z")
                .containsEntry("visibility", "NAMESPACE_ONLY");
        assertThat(PluginSubmitPayload.resolvedVersion(payload)).contains("1.0.0");
        assertThat(PluginSubmitPayload.resolvedAt(payload)).contains(frozenAt);
        assertThat(PluginSubmitPayload.resolvedVersion(Map.of())).isEmpty();
        assertThat(PluginSubmitPayload.visibility(payload)).contains(PluginVisibility.NAMESPACE_ONLY);
        assertThat(PluginSubmitPayload.visibility(Map.of())).isEmpty();
    }

    @Test
    void archiveAndGitPayloadsCarryNoCredentials() {
        assertThat(PluginSubmitPayload.archive("bar.zip", PluginVisibility.PUBLIC))
                .containsOnlyKeys("fileName", "visibility")
                .containsEntry("fileName", "bar.zip");
        assertThat(PluginSubmitPayload.git("git@git.internal:group/bar.git", PluginVisibility.PRIVATE))
                .containsOnlyKeys("url", "visibility");
        assertThat(PluginSubmitPayload.repositoryUrl(
                PluginSubmitPayload.git("git@git.internal:group/bar.git", PluginVisibility.PRIVATE)))
                .contains("git@git.internal:group/bar.git");
    }

    @Test
    void slugDerivationKeepsScopedBaseName() {
        assertThat(PluginSlugRules.fromPackageName("@team/bar")).isEqualTo("bar");
        assertThat(PluginSlugRules.fromPackageName("My_Plugin.Name")).isEqualTo("my-plugin-name");
        assertThat(PluginSlugRules.fromPackageName("bar")).isEqualTo("bar");
        assertThat(PluginSlugRules.fromPackageName("a".repeat(80)))
                .hasSize(PluginSlugRules.MAX_SLUG_LENGTH);
        assertThatThrownBy(() -> PluginSlugRules.fromPackageName("///"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void personalSpaceSkipsReviewWhileMultiMemberTeamSpaceRequiresIt() {
        assertThat(PluginSubmitRouting.requiresReview(NamespaceType.TEAM, 1L)).isFalse();
        assertThat(PluginSubmitRouting.requiresReview(NamespaceType.TEAM, 3L)).isTrue();
        assertThat(PluginSubmitRouting.requiresReview(NamespaceType.GLOBAL, 9L)).isFalse();

        assertThat(PluginSubmitRouting.nextStatusAfterScanPassed(
                PluginSubmitSource.NPM, false)).isEqualTo(PluginVersionStatus.PUBLISHED);
        assertThat(PluginSubmitRouting.nextStatusAfterScanPassed(
                PluginSubmitSource.ZIP, false)).isEqualTo(PluginVersionStatus.PUBLISHING);
        assertThat(PluginSubmitRouting.nextStatusAfterScanPassed(
                PluginSubmitSource.ZIP, true)).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
        assertThat(PluginSubmitRouting.nextStatusAfterScanPassed(
                PluginSubmitSource.GIT, true)).isEqualTo(PluginVersionStatus.PENDING_REVIEW);
    }
}
