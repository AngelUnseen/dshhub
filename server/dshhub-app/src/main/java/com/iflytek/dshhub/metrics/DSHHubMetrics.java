package com.iflytek.dshhub.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Small facade over Micrometer that centralizes metric names and tags used by backend flows.
 */
@Component
public class DSHHubMetrics {

    private final MeterRegistry meterRegistry;

    public DSHHubMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void incrementUserRegister() {
        meterRegistry.counter("dshhub.user.register").increment();
    }

    public void recordLocalLogin(boolean success) {
        meterRegistry.counter(
            "dshhub.auth.login",
            "method", "local",
            "result", success ? "success" : "failure"
        ).increment();
    }

    public void incrementSkillPublish(String namespace, String status) {
        meterRegistry.counter(
            "dshhub.skill.publish",
            "namespace", namespace,
            "status", status
        ).increment();
    }

    public void recordDownloadDelivery(String mode, boolean fallbackBundle) {
        meterRegistry.counter(
            "dshhub.skill.download.delivery",
            "mode", mode,
            "fallback_bundle", Boolean.toString(fallbackBundle)
        ).increment();
    }

    public void incrementBundleMissingFallback() {
        meterRegistry.counter("dshhub.skill.download.bundle_missing_fallback").increment();
    }

    public void incrementRateLimitExceeded(String category) {
        meterRegistry.counter(
            "dshhub.ratelimit.exceeded",
            "category", category
        ).increment();
    }

    public void incrementStorageAccessFailure(String operation) {
        meterRegistry.counter(
            "dshhub.storage.failure",
            "operation", operation
        ).increment();
    }

    public void incrementSearchRebuildFailure(String trigger) {
        meterRegistry.counter(
            "dshhub.search.rebuild.failure",
            "trigger", trigger
        ).increment();
    }
}
