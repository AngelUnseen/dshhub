package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.clientdownload.ClientDownload;
import com.scb.dshhub.domain.clientdownload.ClientDownloadRepository;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ClientDownloadJpaRepository
        extends JpaRepository<ClientDownload, Long>, ClientDownloadRepository {

    Optional<ClientDownload> findByPlatformIdAndVersion(String platformId, String version);

    Optional<ClientDownload> findByPlatformIdAndPublishedTrue(String platformId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from ClientDownload d where d.platformId = :platformId and d.published = true")
    Optional<ClientDownload> findLiveForUpdate(@Param("platformId") String platformId);

    List<ClientDownload> findByPlatformIdOrderByReleasedAtDescIdDesc(String platformId);

    List<ClientDownload> findAllByOrderByReleasedAtDescIdDesc();

    List<ClientDownload> findAllByPublishedTrue();

    boolean existsByPlatformId(String platformId);

    @Modifying
    @Query("update ClientDownload d set d.downloadCount = d.downloadCount + 1 where d.id = :id")
    void incrementDownloadCount(@Param("id") Long id);
}
