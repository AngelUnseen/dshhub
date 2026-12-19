package com.scb.dshhub.repository;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.dto.AdminNamespaceListStatsResponse;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface AdminNamespaceQueryRepository {
    Page<Namespace> search(String keyword, NamespaceStatus status, NamespaceType type, Pageable pageable);

    AdminNamespaceListStatsResponse stats();

    Map<Long, Long> countMembersByNamespaceId(Iterable<Long> namespaceIds);

    Map<Long, Long> countSkillsByNamespaceId(Iterable<Long> namespaceIds);
}
