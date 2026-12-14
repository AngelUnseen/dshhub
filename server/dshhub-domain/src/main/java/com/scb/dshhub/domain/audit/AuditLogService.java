package com.scb.dshhub.domain.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * Records audit log entries for administrative and security-relevant actions.
 */
@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final Clock clock;

    public AuditLogService(AuditLogRepository auditLogRepository, Clock clock) {
        this.auditLogRepository = auditLogRepository;
        this.clock = clock;
    }

    /**
     * 写入一条审计记录。
     *
     * <p>动作只接受 {@link AuditAction}：调用方不再持有动作码字面量，新增动作必须先进入枚举。
     * 落库值取 {@link AuditAction#code()}，与历史行的字符串码保持同一列语义。
     */
    @Transactional
    public AuditLog record(String actorUserId,
                           AuditAction action,
                           String targetType,
                           Long targetId,
                           String requestId,
                           String clientIp,
                           String userAgent,
                           String detailJson) {
        Instant createdAt = Instant.now(clock);
        return auditLogRepository.save(new AuditLog(
            actorUserId,
            action.code(),
            targetType,
            targetId,
            requestId,
            clientIp,
            userAgent,
            detailJson,
            createdAt
        ));
    }

    @Transactional
    public AuditLog recordOrganizationCreated(String actorUserId,
                                              String organizationId,
                                              String requestId) {
        return auditLogRepository.save(AuditLog.organizationSuccess(
                actorUserId,
                AuditAction.ORGANIZATION_CREATED.code(),
                organizationId,
                requestId,
                Instant.now(clock)));
    }
}
