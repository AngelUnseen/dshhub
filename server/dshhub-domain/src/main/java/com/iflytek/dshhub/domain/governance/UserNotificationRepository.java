package com.iflytek.dshhub.domain.governance;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * Domain repository contract for user-facing governance notifications.
 */
public interface UserNotificationRepository {
    UserNotification save(UserNotification notification);

    /** Writes under a savepoint in the caller's transaction, isolating delivery errors. */
    boolean saveBestEffort(UserNotification notification);
    Optional<UserNotification> findById(Long id);
    List<UserNotification> findByUserIdOrderByCreatedAtDesc(String userId);
    Page<UserNotification> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);
    long countByUserIdAndStatus(String userId, UserNotificationStatus status);
}
