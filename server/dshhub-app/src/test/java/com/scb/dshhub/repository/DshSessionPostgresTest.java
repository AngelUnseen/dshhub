package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.infra.jpa.DshSessionJpaRepository;
import com.scb.dshhub.support.PostgresTestImage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 在真实 PostgreSQL 上验证 V10008 迁移、实体映射、行锁与约束。 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DshSessionPostgresTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private DshSessionJpaRepository sessions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private String userId;
    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        userId = "u-" + UUID.randomUUID().toString().substring(0, 12);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES (?, ?)", userId, "Audit User");
        tx = new TransactionTemplate(transactionManager);
    }

    @Test
    void migrationShouldCreateExpectedColumnsConstraintsAndIndexes() {
        List<String> columns = jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'dsh_session'", String.class);
        assertThat(columns).hasSize(14).contains(
                "id", "user_id", "session_id", "title", "dsh_application_version",
                "first_turn_start_at", "last_turn_end_at", "total_tokens", "session_object_key",
                "session_received_at", "parse_status", "parse_error", "created_at", "updated_at");

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM pg_constraint WHERE conname = 'uk_dsh_session_user_session'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM pg_constraint WHERE conname = 'chk_dsh_session_parse_status'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM pg_constraint WHERE conname = 'chk_dsh_session_object_pair'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM pg_indexes WHERE tablename = 'dsh_session' AND indexname IN "
                        + "('idx_dsh_session_first_turn', 'idx_dsh_session_user_first_turn', 'idx_dsh_session_not_parsed')",
                Integer.class)).isEqualTo(3);
    }

    @Test
    void shouldUpsertByUserAndSessionWithRowLock() {
        String sessionId = "sess-lock";
        String key1 = "dsh-audit/" + userId + "/" + sessionId + "/" + "a".repeat(64) + ".zip";
        String key2 = "dsh-audit/" + userId + "/" + sessionId + "/" + "b".repeat(64) + ".zip";
        Instant received = Instant.parse("2026-12-28T10:00:00Z");

        tx.executeWithoutResult(status -> {
            var existing = sessions.findForUpdate(userId, sessionId);
            assertThat(existing).isEmpty();
            DshSession row = new DshSession(userId, sessionId);
            row.applyArchive("0.2.2-rc.5", "标题一", received.minusSeconds(60), received.minusSeconds(30),
                    100, key1, received, DshSession.STATUS_PARSED, null);
            sessions.saveAndFlush(row);
        });

        tx.executeWithoutResult(status -> {
            DshSession locked = sessions.findForUpdate(userId, sessionId).orElseThrow();
            assertThat(locked.getSessionObjectKey()).isEqualTo(key1);
            locked.applyArchive("0.2.2-rc.6", "标题二", received.minusSeconds(60), received,
                    200, key2, received.plusSeconds(10), DshSession.STATUS_PARSED, null);
            sessions.saveAndFlush(locked);
        });

        DshSession reloaded = sessions.findByUserIdAndSessionId(userId, sessionId).orElseThrow();
        assertThat(reloaded.getTitle()).isEqualTo("标题二");
        assertThat(reloaded.getTotalTokens()).isEqualTo(200);
        assertThat(reloaded.getSessionObjectKey()).isEqualTo(key2);
        assertThat(reloaded.getParseStatus()).isEqualTo(DshSession.STATUS_PARSED);
    }

    @Test
    void shouldEnforceStatusTokenAndObjectPairConstraints() {
        String sessionId = "sess-constraints";
        String key = "dsh-audit/" + userId + "/" + sessionId + "/" + "c".repeat(64) + ".zip";
        Instant received = Instant.parse("2026-12-28T10:00:00Z");

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            DshSession row = new DshSession(userId, sessionId);
            row.applyArchive(null, null, null, null, -1, key, received, DshSession.STATUS_PARSED, null);
            sessions.saveAndFlush(row);
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            DshSession row = new DshSession(userId, sessionId);
            row.applyArchive(null, null, null, null, 0, key, received, "UNKNOWN", null);
            sessions.saveAndFlush(row);
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            DshSession row = new DshSession(userId, sessionId);
            row.applyArchive(null, null, null, null, 0, key, null, DshSession.STATUS_PARSED, null);
            sessions.saveAndFlush(row);
        })).isInstanceOf(DataIntegrityViolationException.class);
    }
}
