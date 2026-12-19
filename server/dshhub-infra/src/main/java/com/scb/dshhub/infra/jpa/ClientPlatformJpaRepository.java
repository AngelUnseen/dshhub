package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.clientdownload.ClientPlatform;
import com.scb.dshhub.domain.clientdownload.ClientPlatformRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ClientPlatformJpaRepository
        extends JpaRepository<ClientPlatform, String>, ClientPlatformRepository {

    List<ClientPlatform> findAllByOrderBySortOrderAscIdAsc();

    Optional<ClientPlatform> findById(String id);

    boolean existsById(String id);
}
