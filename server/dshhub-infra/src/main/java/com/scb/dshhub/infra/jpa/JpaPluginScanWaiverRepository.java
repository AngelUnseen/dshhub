package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.plugin.scan.PluginScanWaiver;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * {@code plugin_scan_waiver} 的 JPA 适配器：放行键是
 * {@code package_name + version + fingerprint}，内容一变指纹即变、放行自动失效。
 */
@Repository
public interface JpaPluginScanWaiverRepository
        extends JpaRepository<PluginScanWaiver, Long>, PluginScanWaiverRepository {

    @Override
    @Query("select w from PluginScanWaiver w where w.packageName = :packageName "
            + "and w.version = :version and w.fingerprint = :fingerprint "
            + "and w.revokedBy is null and w.revokedAt is null")
    Optional<PluginScanWaiver> findByFingerprint(@Param("packageName") String packageName,
                                                 @Param("version") String version,
                                                 @Param("fingerprint") String fingerprint);
}
