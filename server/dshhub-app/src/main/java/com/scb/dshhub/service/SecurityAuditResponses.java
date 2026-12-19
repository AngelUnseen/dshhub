package com.scb.dshhub.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.security.SecurityAudit;
import com.scb.dshhub.domain.security.SecurityFinding;
import com.scb.dshhub.dto.SecurityAuditResponse;
import java.util.Collections;
import java.util.List;

/**
 * {@link SecurityAudit} → {@link SecurityAuditResponse} 的唯一映射。
 *
 * <p>技能与插件两条 HTTP 面必须给出同一份形状，否则前端要写两套渲染；把映射收到一处，
 * "新增一个审计字段"就只需要改这里。坏 JSON 只降级该字段，不让整页 500——这是审核人的证据面。
 */
public final class SecurityAuditResponses {

    private static final TypeReference<List<SecurityFinding>> FINDINGS = new TypeReference<>() {
    };

    private SecurityAuditResponses() {
    }

    public static SecurityAuditResponse of(SecurityAudit audit, ObjectMapper objectMapper) {
        return new SecurityAuditResponse(
                audit.getId(),
                audit.getScanId(),
                audit.getScannerType().getValue(),
                audit.getVerdict(),
                audit.getIsSafe(),
                audit.getMaxSeverity(),
                audit.getFindingsCount(),
                findings(audit.getFindings(), objectMapper),
                audit.getScanDurationSeconds(),
                audit.getFailureReason(),
                audit.getScannedAt(),
                audit.getCreatedAt());
    }

    public static List<SecurityAuditResponse> of(List<SecurityAudit> audits, ObjectMapper objectMapper) {
        return audits.stream().map(audit -> of(audit, objectMapper)).toList();
    }

    private static List<SecurityFinding> findings(String json, ObjectMapper objectMapper) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, FINDINGS);
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }
}
