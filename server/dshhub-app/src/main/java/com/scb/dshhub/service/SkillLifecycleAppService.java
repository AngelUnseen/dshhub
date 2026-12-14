package com.scb.dshhub.service;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.review.ReviewService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.service.SkillGovernanceService;
import com.scb.dshhub.domain.skill.service.SkillPublishService;
import com.scb.dshhub.domain.skill.service.SkillReviewSubmitService;
import com.scb.dshhub.domain.skill.service.SkillSlugResolutionService;
import com.scb.dshhub.dto.AdminSkillActionRequest;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.dto.SkillVersionRereleaseRequest;
import com.scb.dshhub.observability.RequestIdAccessor;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates skill lifecycle mutations so controllers only handle transport
 * concerns and envelope assembly.
 */
@Service
public class SkillLifecycleAppService {
    private final RbacService rbacService;

    private final NamespaceRepository namespaceRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SkillGovernanceService skillGovernanceService;
    private final ReviewService reviewService;
    private final SkillPublishService skillPublishService;
    private final SkillReviewSubmitService skillReviewSubmitService;
    private final AuditLogService auditLogService;
    private final SkillSlugResolutionService skillSlugResolutionService;
    private final RequestIdAccessor requestIdAccessor;

    public SkillLifecycleAppService(RbacService rbacService, NamespaceRepository namespaceRepository,
                                    SkillVersionRepository skillVersionRepository,
                                    SkillGovernanceService skillGovernanceService,
                                    ReviewService reviewService,
                                    SkillPublishService skillPublishService,
                                    SkillReviewSubmitService skillReviewSubmitService,
                                    AuditLogService auditLogService,
                                    SkillSlugResolutionService skillSlugResolutionService,
                                    RequestIdAccessor requestIdAccessor) {
        this.rbacService = rbacService;
        this.namespaceRepository = namespaceRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.skillGovernanceService = skillGovernanceService;
        this.reviewService = reviewService;
        this.skillPublishService = skillPublishService;
        this.skillReviewSubmitService = skillReviewSubmitService;
        this.auditLogService = auditLogService;
        this.skillSlugResolutionService = skillSlugResolutionService;
        this.requestIdAccessor = requestIdAccessor;
    }

    /**
     * 隐藏技能（平台治理）：按技能 ID 寻址，返回聚合本身、由控制器组装响应，
     * 与插件侧 {@code PluginLifecycleAppService.hidePlugin} 分工一致。
     */
    @Transactional
    public Skill hideSkill(Long skillId, String reason, String userId, AuditRequestContext auditContext) {
        return skillGovernanceService.hideSkill(skillId, userId,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current(), reason);
    }

    /**
     * 恢复隐藏的技能（平台治理）：只清隐藏标记，不迁移状态、不重算 latest 指针。
     */
    @Transactional
    public Skill unhideSkill(Long skillId, String userId, AuditRequestContext auditContext) {
        return skillGovernanceService.unhideSkill(skillId, userId,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current());
    }

    /**
     * 撤回技能版本（平台治理）：按版本 ID 寻址，domain 内用悲观锁串行化同一版本。
     */
    @Transactional
    public SkillVersion yankVersionById(Long versionId, String reason, String userId, AuditRequestContext auditContext) {
        return skillGovernanceService.yankVersion(versionId, userId,
                auditContext.clientIp(), auditContext.userAgent(), requestIdAccessor.current(), reason);
    }

    @Transactional
    public LifecycleMutationResponse archiveSkill(String namespace,
                                                       String slug,
                                                       AdminSkillActionRequest request,
                                                       String userId,
                                                       Map<Long, NamespaceRole> userNamespaceRoles,
                                                       AuditRequestContext auditContext) {
        Skill skill = findSkill(namespace, slug, userId);
        Skill archived = skillGovernanceService.archiveSkill(
                skill.getId(),
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                request != null ? request.reason() : null,
                ownerPlatformRoles(skill, userId)
        );
        return new LifecycleMutationResponse(archived.getId(), null, "ARCHIVE", archived.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse unarchiveSkill(String namespace,
                                                         String slug,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNamespaceRoles,
                                                         AuditRequestContext auditContext) {
        Skill skill = findSkill(namespace, slug, userId);
        Skill restored = skillGovernanceService.unarchiveSkill(
                skill.getId(),
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                ownerPlatformRoles(skill, userId)
        );
        return new LifecycleMutationResponse(restored.getId(), null, "UNARCHIVE", restored.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse deleteVersion(String namespace,
                                                        String slug,
                                                        String version,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNamespaceRoles,
                                                        AuditRequestContext auditContext) {
        Skill skill = findSkill(namespace, slug, userId);
        SkillVersion skillVersion = findVersionForUpdate(skill.getId(), version);
        skillGovernanceService.deleteVersion(
                skill,
                skillVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                namespace,
                ownerPlatformRoles(skill, userId)
        );
        return new LifecycleMutationResponse(skill.getId(), skillVersion.getId(), "DELETE_VERSION", version);
    }

    @Transactional
    public LifecycleMutationResponse yankVersion(String namespace,
                                                      String slug,
                                                      String version,
                                                      AdminSkillActionRequest request,
                                                      String userId,
                                                      Map<Long, NamespaceRole> userNamespaceRoles,
                                                      AuditRequestContext auditContext) {
        Skill skill = findSkill(namespace, slug, userId);
        SkillVersion skillVersion = findVersionForUpdate(skill.getId(), version);
        SkillVersion yanked = skillGovernanceService.yankVersion(
                skill,
                skillVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                auditContext.clientIp(),
                auditContext.userAgent(),
                request != null ? request.reason() : null,
                ownerPlatformRoles(skill, userId)
        );
        return new LifecycleMutationResponse(skill.getId(), skillVersion.getId(), "YANK", yanked.getStatus().name());
    }

    @Transactional
    public LifecycleMutationResponse withdrawReview(String namespace,
                                                         String slug,
                                                         String version,
                                                         String userId,
                                                         AuditRequestContext auditContext) {
        Skill skill = findSkill(namespace, slug, userId);
        SkillVersion skillVersion = findVersion(skill.getId(), version);
        SkillVersion withdrawnVersion = reviewService.withdrawReview(skillVersion.getId(), userId, ownerPlatformRoles(skill, userId));
        auditLogService.record(
                userId,
                AuditAction.SKILL_REVIEW_WITHDRAW,
                "SKILL_VERSION",
                skillVersion.getId(),
                null,
                auditContext.clientIp(),
                auditContext.userAgent(),
                AuditDetail.of("version", version)
        );
        return new LifecycleMutationResponse(
                skill.getId(),
                skillVersion.getId(),
                "WITHDRAW_REVIEW",
                withdrawnVersion.getStatus().name()
        );
    }

    @Transactional
    public LifecycleMutationResponse rereleaseVersion(String namespace,
                                                           String slug,
                                                           String version,
                                                           SkillVersionRereleaseRequest request,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           AuditRequestContext auditContext,
                                                           Set<String> tokenCapabilities) {
        Skill skill = findSkill(namespace, slug, userId);
        SkillVersion skillVersion = findVersion(skill.getId(), version);
        String targetVersion = request.targetVersion().trim();
        SkillPublishService.PublishResult result = skillPublishService.rereleasePublishedVersion(
                skill.getId(),
                skillVersion.getVersion(),
                targetVersion,
                userId,
                normalizeRoles(userNamespaceRoles),
                request.confirmWarnings(),
                ownerPlatformRoles(skill, userId), tokenCapabilities
        );
        auditLogService.record(
                userId,
                AuditAction.RERELEASE_SKILL_VERSION,
                "SKILL_VERSION",
                skillVersion.getId(),
                null,
                auditContext.clientIp(),
                auditContext.userAgent(),
                AuditDetail.of("sourceVersion", version, "targetVersion", targetVersion)
        );
        return new LifecycleMutationResponse(
                result.skillId(),
                result.version().getId(),
                "RERELEASE_VERSION",
                result.version().getStatus().name()
        );
    }

    @Transactional
    public LifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String targetVisibility,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNamespaceRoles,
                                                           AuditRequestContext auditContext) {
        Skill skill = findSkill(namespace, slug, userId);
        SkillVersion skillVersion = findVersion(skill.getId(), version);
        skillReviewSubmitService.submitForReview(
                skill.getId(),
                skillVersion.getId(),
                com.scb.dshhub.domain.skill.SkillVisibility.valueOf(targetVisibility),
                userId,
                normalizeRoles(userNamespaceRoles),
                ownerPlatformRoles(skill, userId)
        );
        auditLogService.record(
                userId,
                AuditAction.SKILL_SUBMIT_REVIEW,
                "SKILL_VERSION",
                skillVersion.getId(),
                null,
                auditContext.clientIp(),
                auditContext.userAgent(),
                AuditDetail.of("version", version, "targetVisibility", targetVisibility)
        );
        return new LifecycleMutationResponse(
                skill.getId(),
                skillVersion.getId(),
                "SUBMIT_REVIEW",
                "PENDING_REVIEW"
        );
    }

    @Transactional
    public LifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                                          AuditRequestContext auditContext) {
        return confirmPublish(namespace, slug, version, userId, userNamespaceRoles, auditContext, null);
    }

    @Transactional
    public LifecycleMutationResponse confirmPublish(String namespace, String slug, String version,
                                                          String userId, Map<Long, NamespaceRole> userNamespaceRoles,
                                                          AuditRequestContext auditContext,
                                                          java.util.Set<String> tokenCapabilities) {
        Skill skill = findSkill(namespace, slug, userId);
        SkillVersion skillVersion = findVersion(skill.getId(), version);
        if (tokenCapabilities == null) {
            skillReviewSubmitService.confirmPublish(skill.getId(), skillVersion.getId(), userId,
                    normalizeRoles(userNamespaceRoles), ownerPlatformRoles(skill, userId));
        } else {
            skillReviewSubmitService.confirmPublish(skill.getId(), skillVersion.getId(), userId,
                    normalizeRoles(userNamespaceRoles), ownerPlatformRoles(skill, userId), tokenCapabilities);
        }
        auditLogService.record(
                userId,
                AuditAction.SKILL_CONFIRM_PUBLISH,
                "SKILL_VERSION",
                skillVersion.getId(),
                null,
                auditContext.clientIp(),
                auditContext.userAgent(),
                AuditDetail.of("version", version)
        );
        return new LifecycleMutationResponse(
                skill.getId(),
                skillVersion.getId(),
                "CONFIRM_PUBLISH",
                "PUBLISHED"
        );
    }

    private java.util.Set<String> ownerPlatformRoles(Skill skill, String userId) {
        // These legacy owner endpoints did not grant a new write path to non-owner platform admins.
        return skill.getOwnerId().equals(userId) ? rbacService.getUserRoleCodes(userId) : java.util.Set.of();
    }

    private Skill findSkill(String namespaceSlug, String skillSlug, String currentUserId) {
        String cleanNamespace = namespaceSlug.startsWith("@") ? namespaceSlug.substring(1) : namespaceSlug;
        Namespace namespace = namespaceRepository.findBySlug(cleanNamespace)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", cleanNamespace));
        return skillSlugResolutionService.resolve(
                namespace.getId(),
                skillSlug,
                currentUserId,
                SkillSlugResolutionService.Preference.CURRENT_USER
        );
    }

    private SkillVersion findVersion(Long skillId, String version) {
        return skillVersionRepository.findBySkillIdAndVersion(skillId, version)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.version.notFound", version));
    }

    private SkillVersion findVersionForUpdate(Long skillId, String version) {
        return skillVersionRepository.findBySkillIdForUpdate(skillId).stream()
                .filter(candidate -> candidate.getVersion().equals(version))
                .findFirst()
                .orElseThrow(() -> new DomainBadRequestException("error.skill.version.notFound", version));
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNamespaceRoles) {
        return userNamespaceRoles != null ? userNamespaceRoles : Map.of();
    }
}
