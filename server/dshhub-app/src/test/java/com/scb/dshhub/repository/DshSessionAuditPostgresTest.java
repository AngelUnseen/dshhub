package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.dto.dshaudit.DshSessionListStatsResponse;
import com.scb.dshhub.infra.jpa.DshSessionJpaRepository;
import com.scb.dshhub.support.PostgresTestImage;
import java.time.Instant;
import java.util.List;
import com.scb.dshhub.dto.UserOption;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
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

/** 在真实 PostgreSQL 上验证会话审计列表筛选、用户多值与 stats 聚合口径。 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaDshSessionQueryRepository.class, AdminUserSearchRepository.class})
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DshSessionAuditPostgresTest {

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
    @Autowired private JpaDshSessionQueryRepository query;
    @Autowired private AdminUserSearchRepository accounts;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private String userA;
    private String userB;
    private List<String> users;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 10);
        userA = "audit-a-" + suffix;
        userB = "audit-b-" + suffix;
        users = List.of(userA, userB);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES (?, ?)", userA, "Auditor A");
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES (?, ?)", userB, "Auditor B");
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            save(userA, "sess-a1", "Alpha 会话", "PARSED", 100,
                    Instant.parse("2026-12-20T10:00:00Z"), Instant.parse("2026-12-28T10:00:00Z"));
            save(userA, "sess-a2", "Beta 会话", "FAILED", 0,
                    Instant.parse("2026-12-27T10:00:00Z"), Instant.parse("2026-12-28T11:00:00Z"));
            save(userB, "sess-b1", "Alpha 其他用户", "PARSED", 250,
                    Instant.parse("2026-12-28T09:00:00Z"), Instant.parse("2026-12-28T12:00:00Z"));
        });
    }

    @Test
    void statsAggregateOverAllMatchingRows() {
        assertThat(query.stats(null, users, null, null, null))
                .isEqualTo(new DshSessionListStatsResponse(3, 2, 350));
        assertThat(query.count(null, users, null, null, null)).isEqualTo(3);
        List<DshSession> rows = query.search(null, users, null, null, null, 0, 20);
        assertThat(rows).extracting(DshSession::getSessionId)
                .containsExactly("sess-b1", "sess-a2", "sess-a1");
    }

    @Test
    void filtersByKeywordStatusUserAndSessionStartRange() {
        assertThat(query.count("Alpha", users, null, null, null)).isEqualTo(2);
        assertThat(query.count(null, users, "FAILED", null, null)).isEqualTo(1);
        assertThat(query.count(null, List.of(userA), null, null, null)).isEqualTo(2);
        assertThat(query.count(null, users, null,
                Instant.parse("2026-12-26T00:00:00Z"), Instant.parse("2026-12-28T23:59:59Z"))).isEqualTo(2);
        List<DshSession> rows = query.search("sess-a", users, null, null, null, 0, 20);
        assertThat(rows).extracting(DshSession::getSessionId).containsExactly("sess-a2", "sess-a1");
    }

    @Test
    void searchesAccountsWithoutSessionsAndExcludesSuperAdminsBeforePaging() {
        String id = "no-session-" + userA;
        String nickname = "Test%" + userA;
        jdbc.update("INSERT INTO user_account (id, display_name, avatar_url) VALUES (?, ?, ?)",
                id, nickname, "/a.png");
        jdbc.update("UPDATE user_account SET display_name = ? WHERE id IN (?, ?)", nickname, userA, userB);
        jdbc.update("INSERT INTO user_role_binding (user_id, role_id) SELECT ?, id FROM role WHERE code='SUPER_ADMIN'", userA);
        assertThat(accounts.searchUsers(nickname.toUpperCase(java.util.Locale.ROOT), 0, 1))
                .extracting(UserOption::userId).containsExactly(userB);
        assertThat(accounts.searchUsers(nickname, 1, 10)).containsExactly(new UserOption(id, nickname, "/a.png"));
        assertThat(accounts.searchUsers("", 0, 100)).extracting(UserOption::userId).contains(id).doesNotContain(userA);
    }

    @Test
    void resolvesUserDisplayNames() {
        Map<String, String> names = query.userDisplayNames(users);
        assertThat(names).containsEntry(userA, "Auditor A").containsEntry(userB, "Auditor B");
    }

    private void save(String userId, String sessionId, String title, String status, long tokens,
                      Instant firstTurnStartAt, Instant receivedAt) {
        DshSession session = new DshSession(userId, sessionId);
        session.applyArchive("0.2.2-rc.5", title, firstTurnStartAt, firstTurnStartAt.plusSeconds(60), tokens,
                "dsh-audit/" + userId + "/" + sessionId + "/" + sessionId + ".zip",
                receivedAt, status, status.equals("FAILED") ? "parse error" : null);
        sessions.saveAndFlush(session);
    }
}
