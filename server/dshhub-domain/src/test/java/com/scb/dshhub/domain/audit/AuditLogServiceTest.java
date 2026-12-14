package com.scb.dshhub.domain.audit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditLogServiceTest {

    @Mock
    private AuditLogRepository auditLogRepository;

    private AuditLogService auditLogService;
    private Clock clock;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(Instant.parse("2026-03-18T02:03:04Z"), ZoneOffset.UTC);
        auditLogService = new AuditLogService(auditLogRepository, clock);
    }

    @Test
    void record_usesInjectedClockForCreatedAt() {
        when(auditLogRepository.save(any(AuditLog.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AuditLog result = auditLogService.record(
                "user-1",
                AuditAction.SKILL_SUBMIT_REVIEW,
                "SKILL",
                7L,
                "req-1",
                "127.0.0.1",
                "JUnit",
                "{\"version\":\"1.0.0\"}"
        );

        assertThat(result.getCreatedAt()).isEqualTo(Instant.now(clock));
        // 落库值取枚举常量名，读侧（含历史行）仍按字符串码匹配。
        assertThat(result.getAction()).isEqualTo("SKILL_SUBMIT_REVIEW");
        assertThat(result.getTargetId()).isEqualTo(7L);
    }
}
