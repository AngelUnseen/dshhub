package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.governance.UserNotification;
import java.sql.SQLException;
import java.sql.Timestamp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/** Spring Data repository extension for in-app writes that must share the caller's audit transaction. */
class UserNotificationJpaRepositoryImpl {
    private static final Logger log = LoggerFactory.getLogger(UserNotificationJpaRepositoryImpl.class);

    private final JdbcTemplate jdbc;

    UserNotificationJpaRepositoryImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean saveBestEffort(UserNotification notification) {
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            if (connection.getAutoCommit()) {
                throw new IllegalStateException("best-effort notification requires the active JDBC transaction");
            }
            // JpaTransactionManager binds its underlying JDBC connection to the DataSource.
            // Only this JDBC insert participates in the savepoint, so rollback never leaves
            // a managed JPA notification entity behind in the persistence context.
            var savepoint = connection.setSavepoint();
            try (var statement = connection.prepareStatement("""
                    INSERT INTO user_notification (
                        user_id, category, entity_type, entity_id, title, body_json, status, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, notification.getUserId());
                statement.setString(2, notification.getCategory());
                statement.setString(3, notification.getEntityType());
                statement.setLong(4, notification.getEntityId());
                statement.setString(5, notification.getTitle());
                statement.setString(6, notification.getBodyJson());
                statement.setString(7, notification.getStatus().name());
                statement.setTimestamp(8, Timestamp.from(notification.getCreatedAt()));
                statement.executeUpdate();
            } catch (SQLException failure) {
                connection.rollback(savepoint);
                connection.releaseSavepoint(savepoint);
                log.warn("Governance notification insert rolled back: category={}, entityId={}, sqlState={}",
                        notification.getCategory(), notification.getEntityId(), failure.getSQLState());
                return false;
            }
            connection.releaseSavepoint(savepoint);
            return true;
        }));
    }
}
