package com.scb.dshhub.service;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceGovernanceService;
import com.scb.dshhub.domain.namespace.NamespaceMember;
import com.scb.dshhub.domain.namespace.NamespaceMemberService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.dto.BatchMemberRequest;
import com.scb.dshhub.dto.BatchMemberResponse;
import com.scb.dshhub.dto.BatchMemberResult;
import com.scb.dshhub.dto.MemberResponse;
import com.scb.dshhub.dto.MessageResponse;
import com.scb.dshhub.dto.NamespaceLifecycleRequest;
import com.scb.dshhub.dto.NamespaceRequest;
import com.scb.dshhub.dto.NamespaceResponse;
import com.scb.dshhub.dto.MemberRequest;
import com.scb.dshhub.dto.UpdateMemberRoleRequest;
import com.scb.dshhub.exception.ForbiddenException;
import com.scb.dshhub.exception.UnauthorizedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * Command-facing namespace application service for portal endpoints.
 */
@Service
public class NamespacePortalCommandAppService {

    private final NamespaceService namespaceService;
    private final NamespaceRepository namespaceRepository;
    private final NamespaceGovernanceService namespaceGovernanceService;
    private final NamespaceMemberService namespaceMemberService;
    private final UserAccountRepository userAccountRepository;
    private final PluginSubmitCapabilityConfig pluginSubmitCapabilityConfig;

    public NamespacePortalCommandAppService(NamespaceService namespaceService,
                                            NamespaceRepository namespaceRepository,
                                            NamespaceGovernanceService namespaceGovernanceService,
                                            NamespaceMemberService namespaceMemberService,
                                            UserAccountRepository userAccountRepository,
                                            PluginSubmitCapabilityConfig pluginSubmitCapabilityConfig) {
        this.namespaceService = namespaceService;
        this.namespaceRepository = namespaceRepository;
        this.namespaceGovernanceService = namespaceGovernanceService;
        this.namespaceMemberService = namespaceMemberService;
        this.userAccountRepository = userAccountRepository;
        this.pluginSubmitCapabilityConfig = pluginSubmitCapabilityConfig;
    }

    @Transactional
    public NamespaceResponse createNamespace(NamespaceRequest request, PlatformPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("error.auth.required");
        }
        if (!canCreateNamespace(principal)) {
            throw new ForbiddenException("error.namespace.create.platformAdminRequired");
        }

        Namespace namespace = namespaceService.createNamespace(
                request.slug(),
                request.displayName(),
                request.description(),
                principal.userId()
        );
        return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
    }

    @Transactional
    public NamespaceResponse updateNamespace(String slug, NamespaceRequest request, String userId) {
        Namespace namespace = namespaceService.getNamespaceBySlug(slug);
        Namespace updated = namespaceService.updateNamespace(
                namespace.getId(),
                request.displayName(),
                request.description(),
                null,
                userId
        );
        return NamespaceResponse.from(updated, teamSpaceSubmitEnabled(updated));
    }

    @Transactional
    public MessageResponse deleteNamespace(String slug, String userId) {
        namespaceService.deleteNamespace(namespaceId(slug), userId);
        return new MessageResponse("Namespace deleted successfully");
    }

    @Transactional
    public NamespaceResponse freezeNamespace(String slug,
                                             NamespaceLifecycleRequest request,
                                             String userId,
                                             AuditRequestContext auditContext) {
        Namespace namespace = namespaceGovernanceService.freezeNamespace(
                slug,
                userId,
                request != null ? request.reason() : null,
                null,
                auditContext.clientIp(),
                auditContext.userAgent()
        );
        return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
    }

    @Transactional
    public NamespaceResponse unfreezeNamespace(String slug, String userId, AuditRequestContext auditContext) {
        Namespace namespace = namespaceGovernanceService.unfreezeNamespace(
                slug,
                userId,
                null,
                auditContext.clientIp(),
                auditContext.userAgent()
        );
        return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
    }

    @Transactional
    public NamespaceResponse archiveNamespace(String slug,
                                              NamespaceLifecycleRequest request,
                                              String userId,
                                              AuditRequestContext auditContext) {
        Namespace namespace = namespaceGovernanceService.archiveNamespace(
                slug,
                userId,
                request != null ? request.reason() : null,
                null,
                auditContext.clientIp(),
                auditContext.userAgent()
        );
        return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
    }

    @Transactional
    public NamespaceResponse restoreNamespace(String slug, String userId, AuditRequestContext auditContext) {
        Namespace namespace = namespaceGovernanceService.restoreNamespace(
                slug,
                userId,
                null,
                auditContext.clientIp(),
                auditContext.userAgent()
        );
        return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
    }

    @Transactional
    public MemberResponse addMember(String slug, String memberUserId, com.scb.dshhub.domain.namespace.NamespaceRole role, String operatorUserId) {
        NamespaceMember member = namespaceMemberService.addMember(
                namespaceId(slug),
                memberUserId,
                role,
                operatorUserId
        );
        UserAccount user = userAccountRepository.findById(memberUserId).orElse(null);
        return MemberResponse.from(member, user);
    }

    @Transactional
    public MemberResponse setTeamAutoPublication(String slug,
                                                 String memberUserId,
                                                 boolean granted,
                                                 String operatorUserId) {
        NamespaceMember member = namespaceMemberService.setTeamAutoPublication(
                namespaceId(slug),
                memberUserId,
                granted,
                operatorUserId
        );
        return MemberResponse.from(member, userAccountRepository.findById(memberUserId).orElse(null));
    }

    // Intentionally not @Transactional: each addMember runs in its own transaction
    // so partial success is possible (some members added even if others fail).
    public BatchMemberResponse batchAddMembers(String slug, List<MemberRequest> members, String operatorUserId) {
        Long namespaceId = namespaceId(slug);

        List<BatchMemberResult> results = new ArrayList<>();
        int successCount = 0;
        int failureCount = 0;

        for (MemberRequest req : members) {
            try {
                namespaceMemberService.addMember(namespaceId, req.userId(), req.role(), operatorUserId);
                results.add(BatchMemberResult.success(req.userId(), req.role().name()));
                successCount++;
            } catch (Exception e) {
                String errorCode = mapBatchError(e);
                results.add(BatchMemberResult.failure(req.userId(), req.role().name(), errorCode));
                failureCount++;
            }
        }

        return new BatchMemberResponse(members.size(), successCount, failureCount, results);
    }

    private String mapBatchError(Exception e) {
        String msg = e.getMessage();
        if (msg == null) return "UNKNOWN_ERROR";
        if (msg.contains("alreadyExists")) return "ALREADY_MEMBER";
        if (msg.contains("owner.assignDirect")) return "INVALID_ROLE";
        if (msg.contains("notFound") || msg.contains("not found")) return "USER_NOT_FOUND";
        if (msg.contains("immutable") || msg.contains("readonly")) return "NAMESPACE_READONLY";
        return "UNKNOWN_ERROR";
    }

    @Transactional
    public MessageResponse removeMember(String slug, String memberUserId, String operatorUserId) {
        namespaceMemberService.removeMember(namespaceId(slug), memberUserId, operatorUserId);
        return new MessageResponse("Member removed successfully");
    }

    @Transactional
    public MemberResponse updateMemberRole(String slug,
                                           String userId,
                                           UpdateMemberRoleRequest request,
                                           String operatorUserId) {
        NamespaceMember member = namespaceMemberService.updateMemberRole(
                namespaceId(slug),
                userId,
                request.role(),
                operatorUserId
        );
        return MemberResponse.from(member, userAccountRepository.findById(userId).orElse(null));
    }

    @Transactional
    public MessageResponse transferOwnership(String slug, String newOwnerId, String currentOwnerId) {
        namespaceMemberService.transferOwnership(namespaceId(slug), currentOwnerId, newOwnerId);
        return new MessageResponse("Ownership transferred successfully");
    }

    private boolean canCreateNamespace(PlatformPrincipal principal) {
        return principal.platformRoles().contains("SKILL_ADMIN")
                || principal.platformRoles().contains("SUPER_ADMIN");
    }

    private boolean teamSpaceSubmitEnabled(Namespace namespace) {
        return pluginSubmitCapabilityConfig.teamSpaceSubmitEnabled()
                || namespaceMemberService.isSingleMemberTeam(namespace);
    }

    private Long namespaceId(String slug) {
        return namespaceRepository.findIdBySlug(slug)
                .orElseThrow(() -> new com.scb.dshhub.domain.shared.exception.DomainBadRequestException(
                        "error.namespace.slug.notFound", slug));
    }
}
