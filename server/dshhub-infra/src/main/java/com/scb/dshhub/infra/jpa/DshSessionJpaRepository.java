package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.domain.dshaudit.DshSessionRepository;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface DshSessionJpaRepository
        extends JpaRepository<DshSession, Long>, DshSessionRepository {

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from DshSession s where s.userId = :userId and s.sessionId = :sessionId")
    Optional<DshSession> findForUpdate(@Param("userId") String userId,
                                       @Param("sessionId") String sessionId);
}
