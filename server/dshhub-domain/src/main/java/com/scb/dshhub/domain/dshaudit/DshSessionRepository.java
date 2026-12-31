package com.scb.dshhub.domain.dshaudit;

import java.util.Optional;

public interface DshSessionRepository {

    Optional<DshSession> findByUserIdAndSessionId(String userId, String sessionId);

    /** 行锁读取，用于同 (user_id, session_id) 的归档 upsert 串行化。 */
    Optional<DshSession> findForUpdate(String userId, String sessionId);

    DshSession save(DshSession session);

    void flush();
}
