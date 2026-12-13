package com.scb.dshhub.domain.clientdownload;

import java.util.List;
import java.util.Optional;

public interface ClientPlatformRepository {

    List<ClientPlatform> findAllByOrderBySortOrderAscIdAsc();

    Optional<ClientPlatform> findById(String id);

    boolean existsById(String id);

    long count();

    ClientPlatform save(ClientPlatform platform);

    void delete(ClientPlatform platform);

    /** Makes a pending delete visible to the next read, so renumbering sees the real list. */
    void flush();
}
