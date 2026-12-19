package com.scb.dshhub.task.plugin;

import java.lang.management.ManagementFactory;
import java.util.UUID;

/** Stable, unique worker identity used by scan and publication leases. */
final class PluginWorkerIdentity {

    private PluginWorkerIdentity() {
    }

    static String ownerId() {
        String runtime = ManagementFactory.getRuntimeMXBean().getName();
        String candidate = "plugin-worker:" + runtime + ":" + UUID.randomUUID();
        return candidate.length() <= 64 ? candidate : candidate.substring(0, 64);
    }
}
