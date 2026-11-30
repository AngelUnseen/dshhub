package com.iflytek.dshhub.observability.tracing;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Startup-time observability choices owned by DSHHub.
 */
@ConfigurationProperties(prefix = "dshhub.observability")
public class DSHHubObservabilityProperties {

    private TracingMode tracingMode = TracingMode.NONE;

    public TracingMode getTracingMode() {
        return tracingMode;
    }

    public void setTracingMode(TracingMode tracingMode) {
        this.tracingMode = tracingMode;
    }
}
