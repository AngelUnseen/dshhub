package com.iflytek.dshhub.domain.plugin;

import java.util.Optional;

/** 按指纹键控的红线放行持久化契约。 */
public interface PluginScanWaiverRepository {

    Optional<PluginScanWaiver> findByFingerprint(String packageName, String version, String fingerprint);

    int lockCoordinate(String packageName, String version);

    PluginScanWaiver save(PluginScanWaiver waiver);
}
