package com.scb.dshhub.domain.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class PluginPublicationTaskTest {
    private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");

    @Test
    void claimRetryAndCompletionKeepTheSameVersionTarget() {
        PluginPublicationTask task = new PluginPublicationTask(42L, NOW);
        task.claim("worker-a", NOW, Duration.ofMinutes(5));
        assertThat(task.getAttemptCount()).isEqualTo(1);
        assertThatThrownBy(() -> task.complete("worker-b", NOW))
                .isInstanceOf(DomainConflictException.class);
        task.retry("worker-a", NOW, NOW.plusSeconds(30), "PLUGIN_NPM_REGISTRY_UNREACHABLE");
        assertThat(task.getStatus()).isEqualTo("READY");
        assertThatThrownBy(() -> task.claim("worker-b", NOW, Duration.ofMinutes(5)))
                .isInstanceOf(DomainConflictException.class);
        task.claim("worker-b", NOW.plusSeconds(30), Duration.ofMinutes(5));
        task.complete("worker-b", NOW.plusSeconds(31));
        assertThat(task.getPluginVersionId()).isEqualTo(42L);
        assertThat(task.getStatus()).isEqualTo("DONE");
        assertThat(task.getLeaseOwner()).isNull();
    }

    @Test
    void expiredLeaseCanBeReclaimedAndOldWorkerCannotWriteResult() {
        PluginPublicationTask task = new PluginPublicationTask(42L, NOW);
        task.claim("worker-a", NOW, Duration.ofMinutes(5));
        task.claim("worker-b", NOW.plus(Duration.ofMinutes(5)), Duration.ofMinutes(5));
        assertThat(task.getAttemptCount()).isEqualTo(2);
        assertThatThrownBy(() -> task.fail("worker-a", NOW, "PLUGIN_NPM_REGISTRY_UNREACHABLE"))
                .isInstanceOf(DomainConflictException.class);
        task.fail("worker-b", NOW.plus(Duration.ofMinutes(5)).plusSeconds(1),
                "PLUGIN_NPM_REGISTRY_UNREACHABLE");
        assertThat(task.getStatus()).isEqualTo("FAILED");
        task.restart(NOW.plus(Duration.ofMinutes(6)));
        assertThat(task.getStatus()).isEqualTo("READY");
        assertThat(task.getAttemptCount()).isZero();
        assertThat(task.getLastErrorCode()).isNull();
    }
}
