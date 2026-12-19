package com.scb.dshhub.domain.clientdownload;

import java.util.List;
import java.util.Optional;

public interface ClientDownloadRepository {

    Optional<ClientDownload> findById(Long id);

    Optional<ClientDownload> findByPlatformIdAndVersion(String platformId, String version);

    Optional<ClientDownload> findByPlatformIdAndPublishedTrue(String platformId);

    /**
     * Same lookup as {@link #findByPlatformIdAndPublishedTrue} but takes a row lock, so two
     * concurrent publishes on one platform serialise instead of racing the partial unique index.
     */
    Optional<ClientDownload> findLiveForUpdate(String platformId);

    List<ClientDownload> findByPlatformIdOrderByReleasedAtDescIdDesc(String platformId);

    List<ClientDownload> findAllByOrderByReleasedAtDescIdDesc();

    /** Every live row, one per platform at most; the catalogue groups them by platform. */
    List<ClientDownload> findAllByPublishedTrue();

    boolean existsByPlatformId(String platformId);

    ClientDownload save(ClientDownload release);

    void delete(ClientDownload release);

    /** Atomic counter bump: two visitors downloading at once must both be counted. */
    void incrementDownloadCount(Long id);

    /**
     * Forces pending writes out. Publishing flushes the retirement first: the partial unique index
     * is immediate, so the old row must stop being live before the new row claims the slot.
     */
    void flush();
}
