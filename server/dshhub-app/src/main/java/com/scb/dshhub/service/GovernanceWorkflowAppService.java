package com.scb.dshhub.service;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.skill.service.SkillDownloadService;
import com.scb.dshhub.dto.AdminSkillActionRequest;
import com.scb.dshhub.dto.NamespaceLifecycleRequest;
import com.scb.dshhub.dto.NamespaceResponse;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.PromotionResponseDto;
import com.scb.dshhub.dto.ReviewSkillDetailResponse;
import com.scb.dshhub.dto.ReviewProgressPageResponse;
import com.scb.dshhub.dto.ReviewTaskResponse;
import com.scb.dshhub.dto.ReviewPluginDetailResponse;
import com.scb.dshhub.dto.LifecycleMutationResponse;
import com.scb.dshhub.dto.SkillVersionRereleaseRequest;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Workflow-facing application facade for moderation and lifecycle actions.
 *
 * <p>This service provides one explicit application-layer owner for namespace
 * governance, skill lifecycle mutations, review workflow operations, and
 * promotion workflow operations while delegating the detailed behavior to the
 * existing app services.
 */
@Service
public class GovernanceWorkflowAppService {

    private final ReviewPortalAppService reviewPortalAppService;
    private final ReviewSkillDetailAppService reviewSkillDetailAppService;
    private final ReviewPluginDetailAppService reviewPluginDetailAppService;
    private final PromotionPortalAppService promotionPortalAppService;
    private final SkillLifecycleAppService skillLifecycleAppService;
    private final NamespacePortalCommandAppService namespacePortalCommandAppService;

    public GovernanceWorkflowAppService(ReviewPortalAppService reviewPortalAppService,
                                        ReviewSkillDetailAppService reviewSkillDetailAppService,
                                        ReviewPluginDetailAppService reviewPluginDetailAppService,
                                        PromotionPortalAppService promotionPortalAppService,
                                        SkillLifecycleAppService skillLifecycleAppService,
                                        NamespacePortalCommandAppService namespacePortalCommandAppService) {
        this.reviewPortalAppService = reviewPortalAppService;
        this.reviewSkillDetailAppService = reviewSkillDetailAppService;
        this.reviewPluginDetailAppService = reviewPluginDetailAppService;
        this.promotionPortalAppService = promotionPortalAppService;
        this.skillLifecycleAppService = skillLifecycleAppService;
        this.namespacePortalCommandAppService = namespacePortalCommandAppService;
    }

    public ReviewTaskResponse submitReview(Long skillVersionId,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           AuditRequestContext auditContext) {
        return reviewPortalAppService.submitReview(skillVersionId, userId, userNsRoles, auditContext);
    }

    public ReviewTaskResponse approveReview(Long reviewTaskId,
                                            String comment,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            AuditRequestContext auditContext) {
        return reviewPortalAppService.approveReview(reviewTaskId, comment, userId, userNsRoles, auditContext);
    }

    public ReviewTaskResponse rejectReview(Long reviewTaskId,
                                           String comment,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           AuditRequestContext auditContext) {
        return reviewPortalAppService.rejectReview(reviewTaskId, comment, userId, userNsRoles, auditContext);
    }

    public void withdrawReviewTask(Long reviewTaskId,
                                   String userId,
                                   Map<Long, NamespaceRole> userNsRoles,
                                   AuditRequestContext auditContext) {
        reviewPortalAppService.withdrawReview(reviewTaskId, userId, userNsRoles, auditContext);
    }

    public PageResponse<ReviewTaskResponse> listReviews(String status,
                                                        Long namespaceId,
                                                        int page,
                                                        int size,
                                                        String sortDirection,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviews(status, namespaceId, page, size, sortDirection, userId, userNsRoles);
    }

    public List<com.scb.dshhub.dto.ReviewScopeResponse> listReviewScopes(
            String userId, Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviewScopes(userId, userNsRoles);
    }

    public PageResponse<ReviewTaskResponse> listReviewQueue(String status, Long namespaceId,
            String query, String reviewKind, String scanVerdict, int page, int size,
            String sortDirection, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviewQueue(status, namespaceId, query, reviewKind,
                scanVerdict, page, size, sortDirection, userId, userNsRoles);
    }


    public PageResponse<ReviewTaskResponse> listPendingReviews(Long namespaceId,
                                                               int page,
                                                               int size,
                                                               String userId,
                                                               Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listPendingReviews(namespaceId, page, size, userId, userNsRoles);
    }

    public PageResponse<ReviewTaskResponse> listMyReviewSubmissions(int page, int size, String userId) {
        return reviewPortalAppService.listMySubmissions(page, size, userId);
    }

    public ReviewProgressPageResponse listMyReviewProgress(
            String subjectType,
            String status,
            String query,
            int page,
            int size,
            String userId) {
        return reviewPortalAppService.listMyProgress(subjectType, status, query, page, size, userId);
    }

    public List<ReviewTaskResponse> listMyReviewAttempts(Long reviewTaskId, String userId) {
        return reviewPortalAppService.listMyAttempts(reviewTaskId, userId);
    }

    public List<ReviewTaskResponse> listReviewAttempts(
            Long reviewTaskId,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviewAttempts(reviewTaskId, userId, userNsRoles);
    }

    public ReviewTaskResponse getReviewDetail(Long reviewTaskId,
                                              String userId,
                                              Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.getReviewDetail(reviewTaskId, userId, userNsRoles);
    }

    public ReviewPluginDetailResponse getReviewPluginDetail(Long reviewTaskId, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return reviewPluginDetailAppService.getReviewPluginDetail(reviewTaskId, userId, userNsRoles);
    }

    public ReviewSkillDetailResponse getReviewSkillDetail(Long reviewTaskId,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles) {
        return reviewSkillDetailAppService.getReviewSkillDetail(
                reviewTaskId,
                userId,
                userNsRoles != null ? userNsRoles : Map.of()
        );
    }

    public ReviewSkillDetailResponse getReviewSkillDetail(Long reviewTaskId,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          boolean includeDocumentation) {
        if (includeDocumentation) {
            return getReviewSkillDetail(reviewTaskId, userId, userNsRoles);
        }
        return reviewSkillDetailAppService.getReviewSkillDetail(
                reviewTaskId,
                userId,
                userNsRoles != null ? userNsRoles : Map.of(),
                includeDocumentation
        );
    }

    public SkillDownloadService.DownloadResult downloadReviewPackage(Long reviewTaskId,
                                                                     String userId,
                                                                     Map<Long, NamespaceRole> userNsRoles) {
        Map<Long, NamespaceRole> roles = userNsRoles != null ? userNsRoles : Map.of();
        // 技能与插件共用同一个下载出口：主体不同，字节来源不同（技能包 / 插件暂存 tarball）。
        return reviewPluginDetailAppService.isPluginVersionReview(reviewTaskId)
                ? reviewPluginDetailAppService.downloadReviewPackage(reviewTaskId, userId, roles)
                : reviewSkillDetailAppService.downloadReviewPackage(reviewTaskId, userId, roles);
    }

    public boolean isPluginVersionReview(Long reviewTaskId) {
        return reviewPluginDetailAppService.isPluginVersionReview(reviewTaskId);
    }

    /**
     * 审核页单文件读取（插件）：与技能侧共用 {@code GET /reviews/{id}/file} 出口。
     */
    public ReviewPluginDetailAppService.StagedFilePayload getReviewPluginFile(Long reviewTaskId,
                                                                              String filePath,
                                                                              String userId,
                                                                              Map<Long, NamespaceRole> userNsRoles,
                                                                              boolean preview) {
        return reviewPluginDetailAppService.readReviewFile(
                reviewTaskId, filePath, userId,
                userNsRoles != null ? userNsRoles : Map.of(), preview);
    }

    /**
     * Reads a single file from the review-bound skill version.
     * Delegates to ReviewSkillDetailAppService for authorization and file access.
     */
    public InputStream getReviewFileContent(Long reviewTaskId,
                                            String filePath,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles) {
        return getReviewFileContent(reviewTaskId, filePath, userId, userNsRoles, false);
    }

    public InputStream getReviewFileContent(Long reviewTaskId,
                                            String filePath,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            boolean preview) {
        return reviewSkillDetailAppService.getReviewFileContent(
                reviewTaskId,
                filePath,
                userId,
                userNsRoles != null ? userNsRoles : Map.of(),
                preview
        );
    }

    public PromotionResponseDto submitPromotion(Long sourceSkillId,
                                                Long sourceVersionId,
                                                Long targetNamespaceId,
                                                String userId,
                                                Map<Long, NamespaceRole> userNsRoles,
                                                AuditRequestContext auditContext) {
        return promotionPortalAppService.submitPromotion(
                sourceSkillId,
                sourceVersionId,
                targetNamespaceId,
                userId,
                userNsRoles,
                auditContext
        );
    }

    public PromotionResponseDto approvePromotion(Long promotionId,
                                                 String comment,
                                                 String userId,
                                                 AuditRequestContext auditContext) {
        return promotionPortalAppService.approvePromotion(promotionId, comment, userId, auditContext);
    }

    public PromotionResponseDto rejectPromotion(Long promotionId,
                                                String comment,
                                                String userId,
                                                AuditRequestContext auditContext) {
        return promotionPortalAppService.rejectPromotion(promotionId, comment, userId, auditContext);
    }

    public PageResponse<PromotionResponseDto> listPromotions(String status,
                                                             int page,
                                                             int size,
                                                             String sortBy,
                                                             String sortDirection,
                                                             String userId) {
        return promotionPortalAppService.listPromotions(status, page, size, sortBy, sortDirection, userId);
    }

    public PageResponse<PromotionResponseDto> listPendingPromotions(int page, int size, String userId) {
        return promotionPortalAppService.listPendingPromotions(page, size, userId);
    }

    public PromotionResponseDto getPromotionDetail(Long promotionId, String userId) {
        return promotionPortalAppService.getPromotionDetail(promotionId, userId);
    }

    public com.scb.dshhub.domain.review.PromotionState getPromotionSourceState(
            Long sourceSkillId, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return promotionPortalAppService.getSourceState(sourceSkillId, userId, userNsRoles);
    }

    public LifecycleMutationResponse archiveSkill(String namespace,
                                                       String slug,
                                                       AdminSkillActionRequest request,
                                                       String userId,
                                                       Map<Long, NamespaceRole> userNsRoles,
                                                       AuditRequestContext auditContext) {
        return skillLifecycleAppService.archiveSkill(namespace, slug, request, userId, userNsRoles, auditContext);
    }

    public LifecycleMutationResponse unarchiveSkill(String namespace,
                                                         String slug,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNsRoles,
                                                         AuditRequestContext auditContext) {
        return skillLifecycleAppService.unarchiveSkill(namespace, slug, userId, userNsRoles, auditContext);
    }

    public LifecycleMutationResponse deleteVersion(String namespace,
                                                        String slug,
                                                        String version,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNsRoles,
                                                        AuditRequestContext auditContext) {
        return skillLifecycleAppService.deleteVersion(namespace, slug, version, userId, userNsRoles, auditContext);
    }

    public LifecycleMutationResponse yankVersion(String namespace,
                                                      String slug,
                                                      String version,
                                                      AdminSkillActionRequest request,
                                                      String userId,
                                                      Map<Long, NamespaceRole> userNsRoles,
                                                      AuditRequestContext auditContext) {
        return skillLifecycleAppService.yankVersion(
                namespace,
                slug,
                version,
                request,
                userId,
                userNsRoles,
                auditContext
        );
    }

    public LifecycleMutationResponse withdrawReviewVersion(String namespace,
                                                                String slug,
                                                                String version,
                                                                String userId,
                                                                AuditRequestContext auditContext) {
        return skillLifecycleAppService.withdrawReview(namespace, slug, version, userId, auditContext);
    }

    public LifecycleMutationResponse rereleaseVersion(String namespace,
                                                           String slug,
                                                           String version,
                                                           SkillVersionRereleaseRequest request,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNsRoles,
                                                           AuditRequestContext auditContext,
                                                           Set<String> tokenCapabilities) {
        return skillLifecycleAppService.rereleaseVersion(namespace, slug, version, request,
                userId, userNsRoles, auditContext, tokenCapabilities);
    }

    public NamespaceResponse freezeNamespace(String slug,
                                             NamespaceLifecycleRequest request,
                                             String userId,
                                             AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.freezeNamespace(slug, request, userId, auditContext);
    }

    public NamespaceResponse unfreezeNamespace(String slug,
                                               String userId,
                                               AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.unfreezeNamespace(slug, userId, auditContext);
    }

    public NamespaceResponse archiveNamespace(String slug,
                                              NamespaceLifecycleRequest request,
                                              String userId,
                                              AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.archiveNamespace(slug, request, userId, auditContext);
    }

    public NamespaceResponse restoreNamespace(String slug,
                                              String userId,
                                              AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.restoreNamespace(slug, userId, auditContext);
    }

    public LifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String targetVisibility,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNsRoles,
                                                           AuditRequestContext auditContext) {
        return skillLifecycleAppService.submitForReview(
                namespace,
                slug,
                version,
                targetVisibility,
                userId,
                userNsRoles,
                auditContext);
    }

    public LifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          AuditRequestContext auditContext) {
        return confirmPublish(namespace, slug, version, userId, userNsRoles, auditContext, null);
    }

    public LifecycleMutationResponse confirmPublish(String namespace, String slug, String version,
                                                         String userId, Map<Long, NamespaceRole> userNsRoles,
                                                         AuditRequestContext auditContext,
                                                         java.util.Set<String> tokenCapabilities) {
        if (tokenCapabilities != null) {
            return skillLifecycleAppService.confirmPublish(
                    namespace, slug, version, userId, userNsRoles, auditContext, tokenCapabilities);
        }
        return skillLifecycleAppService.confirmPublish(
                namespace,
                slug,
                version,
                userId,
                userNsRoles,
                auditContext);
    }
}
