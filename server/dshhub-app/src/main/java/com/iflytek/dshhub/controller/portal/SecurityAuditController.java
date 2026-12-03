package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.security.ScannerType;
import com.iflytek.dshhub.domain.security.SecurityAudit;
import com.iflytek.dshhub.domain.security.SecurityAuditRepository;
import com.iflytek.dshhub.domain.security.SecurityFinding;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.skill.Skill;
import com.iflytek.dshhub.domain.skill.SkillRepository;
import com.iflytek.dshhub.domain.skill.SkillVersion;
import com.iflytek.dshhub.domain.skill.SkillVersionRepository;
import com.iflytek.dshhub.domain.skill.VisibilityChecker;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SecurityAuditResponse;
import com.iflytek.dshhub.dto.SkillLifecycleMutationResponse;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SecurityScanRetryAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 技能安全扫描与审计控制器。
 */
@RestController
@RequestMapping("/api/v1/skills/{skillId}/versions/{versionId}/security-audit")
public class SecurityAuditController extends BaseApiController {

    private final SecurityAuditRepository securityAuditRepository;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final VisibilityChecker visibilityChecker;
    private final ObjectMapper objectMapper;
    private final SecurityScanRetryAppService securityScanRetryAppService;

    /**
     * 创建技能安全扫描与审计控制器。
     */
    public SecurityAuditController(SecurityAuditRepository securityAuditRepository,
                                   SkillRepository skillRepository,
                                   SkillVersionRepository skillVersionRepository,
                                   VisibilityChecker visibilityChecker,
                                   ApiResponseFactory responseFactory,
                                   ObjectMapper objectMapper,
                                   SecurityScanRetryAppService securityScanRetryAppService) {
        super(responseFactory);
        this.securityAuditRepository = securityAuditRepository;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.visibilityChecker = visibilityChecker;
        this.objectMapper = objectMapper;
        this.securityScanRetryAppService = securityScanRetryAppService;
    }

    /**
     * 重试技能安全扫描。
     */
    @PostMapping("/retry")
    public ApiResponse<SkillLifecycleMutationResponse> retrySecurityScan(
            @PathVariable Long skillId,
            @PathVariable Long versionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            HttpServletRequest request) {
        SkillLifecycleMutationResponse result = securityScanRetryAppService.retry(
                skillId,
                versionId,
                principal.userId(),
                principal.platformRoles(),
                userNsRoles,
                AuditRequestContext.from(request)
        );
        return ok("security_audit.retry.started", result);
    }

    /**
     * 查询技能安全审计记录。
     */
    @GetMapping
    public ApiResponse<List<SecurityAuditResponse>> getSecurityAudits(
            @PathVariable Long skillId,
            @PathVariable Long versionId,
            @RequestParam(required = false) String scannerType,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles) {

        SkillVersion version = skillVersionRepository.findById(versionId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.version.notFound", versionId));
        if (!version.getSkillId().equals(skillId)) {
            throw new DomainBadRequestException("error.skill.version.notFound", versionId);
        }
        Skill skill = skillRepository.findById(skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillId));
        if (!canViewAudit(skill, principal, userNsRoles)) {
            throw new DomainForbiddenException("error.forbidden");
        }

        List<SecurityAudit> audits;
        if (scannerType != null && !scannerType.isBlank()) {
            ScannerType type = ScannerType.fromValue(scannerType);
            audits = securityAuditRepository
                    .findLatestActiveByVersionIdAndScannerType(versionId, type)
                    .map(List::of)
                    .orElse(List.of());
        } else {
            audits = securityAuditRepository.findLatestActiveByVersionId(versionId);
        }

        List<SecurityAuditResponse> responses = audits.stream()
                .map(this::toResponse)
                .toList();
        return ok("security_audit.found", responses);
    }

    /**
     * 判断是否可查看审计记录。
     */
    private boolean canViewAudit(Skill skill,
                                 PlatformPrincipal principal,
                                 Map<Long, NamespaceRole> userNsRoles) {
        if (principal == null) {
            return false;
        }
        Set<String> platformRoles = principal.platformRoles() != null ? principal.platformRoles() : Set.of();
        if (platformRoles.contains("SUPER_ADMIN") || platformRoles.contains("SKILL_ADMIN")) {
            return true;
        }
        Map<Long, NamespaceRole> namespaceRoles = userNsRoles != null ? userNsRoles : Map.of();
        NamespaceRole namespaceRole = namespaceRoles.get(skill.getNamespaceId());
        if (namespaceRole == NamespaceRole.ADMIN || namespaceRole == NamespaceRole.OWNER) {
            return true;
        }
        return visibilityChecker.canAccess(skill, principal.userId(), namespaceRoles);
    }

    /**
     * 转换安全审计响应。
     */
    private SecurityAuditResponse toResponse(SecurityAudit audit) {
        return new SecurityAuditResponse(
                audit.getId(),
                audit.getScanId(),
                audit.getScannerType().getValue(),
                audit.getVerdict(),
                audit.getIsSafe(),
                audit.getMaxSeverity(),
                audit.getFindingsCount(),
                deserializeFindings(audit.getFindings()),
                audit.getScanDurationSeconds(),
                audit.getFailureReason(),
                audit.getScannedAt(),
                audit.getCreatedAt()
        );
    }

    /**
     * 解析安全扫描发现。
     */
    private List<SecurityFinding> deserializeFindings(String findingsJson) {
        if (findingsJson == null || findingsJson.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(findingsJson, new TypeReference<List<SecurityFinding>>() {
            });
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }
}
