package com.scb.dshhub.service;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.label.SkillLabel;
import com.scb.dshhub.domain.label.SkillLabelService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.VisibilityChecker;
import com.scb.dshhub.domain.skill.service.SkillSlugResolutionService;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.dto.LabelDto;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class SkillLabelAppService {

    private final NamespaceRepository namespaceRepository;
    private final SkillRepository skillRepository;
    private final VisibilityChecker visibilityChecker;
    private final SkillLabelService skillLabelService;
    private final LabelDtoProjector labelDtoProjector;
    private final RbacService rbacService;
    private final AuditLogService auditLogService;
    private final LabelSearchSyncService labelSearchSyncService;
    private final SkillSlugResolutionService skillSlugResolutionService;
    private final RequestIdAccessor requestIdAccessor;

    public SkillLabelAppService(NamespaceRepository namespaceRepository,
                                SkillRepository skillRepository,
                                VisibilityChecker visibilityChecker,
                                SkillLabelService skillLabelService,
                                LabelDtoProjector labelDtoProjector,
                                RbacService rbacService,
                                AuditLogService auditLogService,
                                LabelSearchSyncService labelSearchSyncService,
                                SkillSlugResolutionService skillSlugResolutionService,
                                RequestIdAccessor requestIdAccessor) {
        this.namespaceRepository = namespaceRepository;
        this.skillRepository = skillRepository;
        this.visibilityChecker = visibilityChecker;
        this.skillLabelService = skillLabelService;
        this.labelDtoProjector = labelDtoProjector;
        this.rbacService = rbacService;
        this.auditLogService = auditLogService;
        this.labelSearchSyncService = labelSearchSyncService;
        this.skillSlugResolutionService = skillSlugResolutionService;
        this.requestIdAccessor = requestIdAccessor;
    }

    @Transactional(readOnly = true)
    public List<LabelDto> listSkillLabels(String namespaceSlug,
                                          String skillSlug,
                                          String userId,
                                          Map<Long, NamespaceRole> userNsRoles) {
        Skill skill = resolveSkillForRead(namespaceSlug, skillSlug, userId, userNsRoles, platformRoles(userId));
        return toDtos(skillLabelService.listSkillLabels(skill.getId()));
    }

    public List<LabelDto> listSkillLabelsBySkillId(Long skillId) {
        return toDtos(skillLabelService.listSkillLabels(skillId));
    }

    @Transactional
    public LabelDto attachLabel(String namespaceSlug,
                                String skillSlug,
                                String labelSlug,
                                String userId,
                                Map<Long, NamespaceRole> userNsRoles,
                                AuditRequestContext auditContext) {
        Skill skill = resolveSkill(namespaceSlug, skillSlug, userId);
        SkillLabel attached = skillLabelService.attachLabel(
                skill.getId(),
                labelSlug,
                userId,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        afterCommit(() -> labelSearchSyncService.rebuildSkill(skill.getId()));
        recordAudit("SKILL_LABEL_ATTACH", userId, skill.getId(), auditContext, AuditDetail.of("labelSlug", labelSlug));
        return toDtos(List.of(attached)).getFirst();
    }

    @Transactional
    public MessageResponse detachLabel(String namespaceSlug,
                                       String skillSlug,
                                       String labelSlug,
                                       String userId,
                                       Map<Long, NamespaceRole> userNsRoles,
                                       AuditRequestContext auditContext) {
        Skill skill = resolveSkill(namespaceSlug, skillSlug, userId);
        skillLabelService.detachLabel(
                skill.getId(),
                labelSlug,
                userId,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        afterCommit(() -> labelSearchSyncService.rebuildSkill(skill.getId()));
        recordAudit("SKILL_LABEL_DETACH", userId, skill.getId(), auditContext, AuditDetail.of("labelSlug", labelSlug));
        return new MessageResponse("Label detached");
    }

    private List<LabelDto> toDtos(List<SkillLabel> skillLabels) {
        return labelDtoProjector.project(skillLabels, SkillLabel::getLabelId,
                LabelDtoProjector.TYPE_SLUG_ORDER);
    }

    private Skill resolveSkill(String namespaceSlug, String skillSlug, String userId) {
        Namespace namespace = namespaceRepository.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", namespaceSlug));
        return skillSlugResolutionService.resolve(
                namespace.getId(),
                skillSlug,
                userId,
                SkillSlugResolutionService.Preference.CURRENT_USER
        );
    }

    private Skill resolveSkillForRead(String namespaceSlug,
                                      String skillSlug,
                                      String userId,
                                      Map<Long, NamespaceRole> userNsRoles,
                                      Set<String> platformRoles) {
        Skill skill = resolveSkill(namespaceSlug, skillSlug, userId);
        if (platformRoles.contains("SUPER_ADMIN")) {
            return skill;
        }
        if (!visibilityChecker.canAccess(skill, userId, normalizeRoles(userNsRoles))) {
            throw new DomainForbiddenException("error.skill.access.denied", skillSlug);
        }
        return skill;
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNsRoles) {
        return userNsRoles != null ? userNsRoles : Map.of();
    }

    private Set<String> platformRoles(String userId) {
        return userId == null ? Set.of() : rbacService.getUserRoleCodes(userId);
    }

    private void recordAudit(String action,
                             String userId,
                             Long targetId,
                             AuditRequestContext auditContext,
                             String detailJson) {
        auditLogService.record(
                userId,
                action,
                "SKILL",
                targetId,
                requestIdAccessor.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null,
                detailJson
        );
    }

    private void afterCommit(Runnable runnable) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            runnable.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                runnable.run();
            }
        });
    }
}
