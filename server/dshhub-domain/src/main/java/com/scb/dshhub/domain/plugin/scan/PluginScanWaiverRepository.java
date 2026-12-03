package com.scb.dshhub.domain.plugin.scan;

import java.util.Optional;

/** 按指纹键控的红线放行持久化契约。 */
public interface PluginScanWaiverRepository {

    Optional<PluginScanWaiver> findByFingerprint(String packageName, String version, String fingerprint);

    PluginScanWaiver save(PluginScanWaiver waiver);
}
