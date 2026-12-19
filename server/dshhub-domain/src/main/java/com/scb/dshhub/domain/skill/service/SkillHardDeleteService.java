package com.scb.dshhub.domain.skill.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.report.SkillReportRepository;
import com.scb.dshhub.domain.review.PromotionRequestRepository;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillAvatarCandidate;
import com.scb.dshhub.domain.skill.SkillAvatarCandidateRepository;
import com.scb.dshhub.domain.skill.SkillFile;
import com.scb.dshhub.domain.skill.SkillFileRepository;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillTagRepository;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.skill.SkillVersionStatsRepository;
import com.scb.dshhub.domain.social.SkillRatingRepository;
import com.scb.dshhub.domain.social.SkillStarRepository;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Permanently deletes a skill and all of its persisted artifacts so the slug
 * may be uploaded again without residual conflicts.
 */
@Service
public class SkillHardDeleteService {

    private static final Logger log = LoggerFactory.getLogger(SkillHardDeleteService.class);

    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SkillFileRepository skillFileRepository;
    private final SkillTagRepository skillTagRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final PromotionRequestRepository promotionRequestRepository;
    private final SkillStarRepository skillStarRepository;
    private final SkillRatingRepository skillRatingRepository;
    private final SkillReportRepository skillReportRepository;
    private final SkillVersionStatsRepository skillVersionStatsRepository;
    private final SkillAvatarCandidateRepository avatarCandidates;
    private final ObjectStorageService objectStorageService;
    private final SkillStorageDeletionCompensationService compensationService;
    private final SecurityScanService securityScanService;
    private final AuditLogService auditLogService;

    public SkillHardDeleteService(SkillRepository skillRepository,
                                  SkillVersionRepository skillVersionRepository,
                                  SkillFileRepository skillFileRepository,
                                  SkillTagRepository skillTagRepository,
                                  ReviewTaskRepository reviewTaskRepository,
                                  PromotionRequestRepository promotionRequestRepository,
                                  SkillStarRepository skillStarRepository,
                                  SkillRatingRepository skillRatingRepository,
                                  SkillReportRepository skillReportRepository,
                                  SkillVersionStatsRepository skillVersionStatsRepository,
                                  SkillAvatarCandidateRepository avatarCandidates,
                                  ObjectStorageService objectStorageService,
                                  SkillStorageDeletionCompensationService compensationService,
                                  SecurityScanService securityScanService,
                                  AuditLogService auditLogService) {
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.skillFileRepository = skillFileRepository;
        this.skillTagRepository = skillTagRepository;
        this.reviewTaskRepository = reviewTaskRepository;
        this.promotionRequestRepository = promotionRequestRepository;
        this.skillStarRepository = skillStarRepository;
        this.skillRatingRepository = skillRatingRepository;
        this.skillReportRepository = skillReportRepository;
        this.skillVersionStatsRepository = skillVersionStatsRepository;
        this.avatarCandidates = avatarCandidates;
        this.objectStorageService = objectStorageService;
        this.compensationService = compensationService;
        this.securityScanService = securityScanService;
        this.auditLogService = auditLogService;
    }

    /**
     * 永久删除技能及其全部持久化制品。
     *
     * @param requestId 当前请求标识，落审计用；无请求上下文时传 {@code null}
     *                  （与 {@code SkillGovernanceService#hideSkill} 同口径）
     */
    @Transactional
    public void hardDeleteSkill(Skill skill, String namespaceSlug, String actorUserId,
                                String requestId, String clientIp, String userAgent) {
        if (skill.getSourceSkillId() != null
                || promotionRequestRepository.findActiveInitialBySourceSkillId(skill.getId()).isPresent()) {
            throw new DomainBadRequestException("promotion.revocation.required");
        }
        deleteSkill(skill, namespaceSlug, actorUserId, requestId, clientIp, userAgent, false);
    }

    /** Deletes a revoked global derivative while retaining its promotion and revocation history. */
    @Transactional
    public void hardDeleteRevokedPromotionTarget(Skill skill, String namespaceSlug,
                                                 String actorUserId, String clientIp, String userAgent) {
        // 撤销审核链路只持有撤销申请的主键（也叫 requestId），为避免同名歧义此处不再透传请求标识；
        // 该路径的审计继续由 PromotionRevocationPortalAppService 记录。
        deleteSkill(skill, namespaceSlug, actorUserId, null, clientIp, userAgent, true);
    }

    private void deleteSkill(Skill skill, String namespaceSlug, String actorUserId, String requestId,
                             String clientIp, String userAgent, boolean preservePromotionHistory) {
        List<SkillVersion> versions = skillVersionRepository.findBySkillId(skill.getId());
        List<Long> versionIds = versions.stream().map(SkillVersion::getId).toList();

        List<String> storageKeys = new ArrayList<>();
        for (SkillVersion version : versions) {
            List<SkillFile> files = skillFileRepository.findByVersionId(version.getId());
            files.stream().map(SkillFile::getStorageKey)
                    .filter(key -> key != null && !key.isBlank())
                    .filter(key -> !skillFileRepository.existsByStorageKeyAndVersionIdNotIn(key, versionIds))
                    .forEach(storageKeys::add);
            storageKeys.add(buildBundleStorageKey(skill.getId(), version.getId()));
        }
        avatarCandidates.findBySkillIdOrderByCreatedAtDesc(skill.getId()).stream()
                .map(SkillAvatarCandidate::getObjectKey)
                .filter(key -> key != null && !key.isBlank())
                .forEach(storageKeys::add);
        deleteStorageAfterCommit(skill, namespaceSlug, storageKeys);

        skill.setLatestVersionId(null);
        skill.setUpdatedBy(actorUserId);
        skillRepository.save(skill);
        skillRepository.flush();

        // Also removes detached historical attempts whose replaced skill version no longer exists.
        reviewTaskRepository.deleteBySkillId(skill.getId());
        if (!preservePromotionHistory) {
            promotionRequestRepository.deleteBySourceSkillIdOrTargetSkillId(skill.getId(), skill.getId());
        }
        skillTagRepository.deleteBySkillId(skill.getId());
        skillStarRepository.deleteBySkillId(skill.getId());
        skillRatingRepository.deleteBySkillId(skill.getId());
        skillReportRepository.deleteBySkillId(skill.getId());
        skillVersionStatsRepository.deleteBySkillId(skill.getId());

        for (Long versionId : versionIds) {
            securityScanService.hardDeleteByVersionId(versionId);
            skillFileRepository.deleteByVersionId(versionId);
        }
        skillVersionRepository.deleteBySkillId(skill.getId());
        skillRepository.delete(skill);

        auditLogService.record(
                actorUserId,
                preservePromotionHistory ? AuditAction.REVOKE_SKILL_PROMOTION_TARGET : AuditAction.DELETE_SKILL_HARD,
                "SKILL",
                skill.getId(),
                requestId,
                clientIp,
                userAgent,
                toAuditPayload(skill)
        );
    }

    private void deleteStorageAfterCommit(Skill skill, String namespaceSlug, List<String> storageKeys) {
        if (storageKeys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteStorageWithCompensation(skill, namespaceSlug, storageKeys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteStorageWithCompensation(skill, namespaceSlug, storageKeys);
            }
        });
    }

    private void deleteStorageWithCompensation(Skill skill, String namespaceSlug, List<String> storageKeys) {
        try {
            objectStorageService.deleteObjects(storageKeys);
        } catch (RuntimeException ex) {
            compensationService.recordFailure(
                    skill.getId(),
                    namespaceSlug,
                    skill.getSlug(),
                    storageKeys,
                    ex.getMessage()
            );
            log.error("Failed to delete storage objects after hard delete commit [keys={}]", storageKeys, ex);
        }
    }

    private String buildBundleStorageKey(Long skillId, Long versionId) {
        return String.format("packages/%d/%d/bundle.zip", skillId, versionId);
    }

    private String toAuditPayload(Skill skill) {
        return AuditDetail.builder()
                .put("namespaceId", skill.getNamespaceId())
                .put("slug", skill.getSlug())
                .build();
    }
}
