package com.scb.dshhub.service.bundle;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillVisibility;
import com.scb.dshhub.domain.skill.SkillVisibilityChecker;
import com.scb.dshhub.domain.suite.SkillSuiteVersionRepository;
import com.scb.dshhub.domain.suite.bundle.SkillSuiteBundleExecutionOperation;
import com.scb.dshhub.domain.suite.bundle.SkillSuiteBundleExecutionOperationRepository;
import com.scb.dshhub.domain.suite.bundle.SkillSuiteBundleMemberResult;
import com.scb.dshhub.domain.suite.bundle.SkillSuiteBundleMemberResultRepository;
import com.scb.dshhub.domain.suite.bundle.SkillSuiteBundleOperationAuthorizationPolicy;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.dto.SkillSuiteBundleOperationDetailResponse;
import com.scb.dshhub.dto.SkillSuiteBundleOperationPageResponse;
import com.scb.dshhub.dto.SkillSuiteBundleOperationSummaryResponse;
import com.scb.dshhub.repository.SkillSuiteBundleOperationQueryRepository;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Reads one Bundle operation through an actor/governance authorization and redaction boundary. */
@Service
public class SkillSuiteBundleOperationQueryService {

    private final SkillSuiteBundleExecutionOperationRepository operationRepository;
    private final SkillSuiteBundleMemberResultRepository memberRepository;
    private final NamespaceRepository namespaceRepository;
    private final SkillRepository skillRepository;
    private final SkillSuiteVersionRepository suiteVersionRepository;
    private final SkillVisibilityChecker skillVisibilityChecker;
    private final SkillSuiteBundleOperationQueryRepository operationQueryRepository;
    private final MessageSource messageSource;

    public SkillSuiteBundleOperationQueryService(
            SkillSuiteBundleExecutionOperationRepository operationRepository,
            SkillSuiteBundleMemberResultRepository memberRepository,
            NamespaceRepository namespaceRepository,
            SkillRepository skillRepository,
            SkillSuiteVersionRepository suiteVersionRepository,
            SkillVisibilityChecker skillVisibilityChecker,
            SkillSuiteBundleOperationQueryRepository operationQueryRepository,
            MessageSource messageSource
    ) {
        this.operationRepository = operationRepository;
        this.memberRepository = memberRepository;
        this.namespaceRepository = namespaceRepository;
        this.skillRepository = skillRepository;
        this.suiteVersionRepository = suiteVersionRepository;
        this.skillVisibilityChecker = skillVisibilityChecker;
        this.operationQueryRepository = operationQueryRepository;
        this.messageSource = messageSource;
    }

    @Transactional(readOnly = true)
    public SkillSuiteBundleOperationDetailResponse get(
            String operationId,
            String actorId,
            Map<Long, NamespaceRole> namespaceRoles,
            Set<String> platformRoles
    ) {
        SkillSuiteBundleExecutionOperation operation = operationRepository.findById(operationId)
                .orElseThrow(this::notFound);
        if (!SkillSuiteBundleOperationAuthorizationPolicy.canAccess(
                operation, actorId, namespaceRoles, platformRoles)) {
            // Do not reveal whether an operation ID exists to an unrelated caller.
            throw notFound();
        }
        var persistedMembers = memberRepository.findByOperationIdOrderByPosition(operationId);
        List<Long> skillIds = persistedMembers.stream()
                        .map(member -> member.getSkillId())
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        Map<Long, Skill> skillsById = (skillIds.isEmpty() ? List.<Skill>of() : skillRepository.findByIdIn(skillIds))
                .stream()
                .collect(Collectors.toMap(Skill::getId, Function.identity()));
        List<String> namespaceSlugs = persistedMembers.stream()
                        .map(member -> member.getNamespaceSlug())
                        .distinct()
                        .toList();
        Map<String, Long> namespaceIdsBySlug = (namespaceSlugs.isEmpty()
                ? List.<com.scb.dshhub.domain.namespace.Namespace>of()
                : namespaceRepository.findBySlugIn(namespaceSlugs)).stream()
                .collect(Collectors.toMap(namespace -> namespace.getSlug(), namespace -> namespace.getId()));
        var members = persistedMembers.stream()
                .map(member -> canReadMember(
                        member.getSkillId() == null ? null : skillsById.get(member.getSkillId()),
                        namespaceIdsBySlug.get(member.getNamespaceSlug()), member.getRequestedVisibility(),
                        operation, actorId, namespaceRoles, platformRoles)
                        ? visibleMember(member)
                        : redactedMember(member))
                .toList();
        String namespaceSlug = namespaceRepository.findById(operation.getNamespaceId())
                .map(namespace -> namespace.getSlug())
                .orElseThrow(this::notFound);
        String baseVersion = operation.getBaseSuiteVersionId() == null
                ? null
                : suiteVersionRepository.findById(operation.getBaseSuiteVersionId())
                        .map(version -> version.getVersion())
                        .orElse(null);
        return new SkillSuiteBundleOperationDetailResponse(
                operation.getOperationId(), operation.getStatus(), operation.getMode(),
                "@" + namespaceSlug + "/" + operation.getTargetSuiteSlug(), operation.getNamespaceId(),
                operation.getTargetSuiteId(), operation.getTargetVersion(), baseVersion,
                operation.getFailureCode(), operation.getResultSuiteId(), operation.getResultSuiteVersionId(),
                operation.getCreatedAt(), operation.getUpdatedAt(), operation.getCompletedAt(), members);
    }

    /** Returns one bounded page of the caller's active operations without exposing member metadata. */
    @Transactional(readOnly = true)
    public PageResponse<SkillSuiteBundleOperationSummaryResponse> listActive(
            String actorId,
            int page,
            int size
    ) {
        return operationQueryRepository.findActive(
                actorId, Math.max(0, page), Math.min(Math.max(1, size), 50));
    }

    /** Returns one bounded page of the caller's operations, including terminal history. */
    @Transactional(readOnly = true)
    public SkillSuiteBundleOperationPageResponse listMine(
            String actorId,
            int page,
            int size
    ) {
        return operationQueryRepository.findMine(
                actorId, Math.max(0, page), Math.min(Math.max(1, size), 50));
    }

    private boolean canReadMember(
            Skill skill,
            Long namespaceId,
            SkillVisibility visibility,
            SkillSuiteBundleExecutionOperation operation,
            String actorId,
            Map<Long, NamespaceRole> namespaceRoles,
            Set<String> platformRoles
    ) {
        if (skill != null) {
            return skillVisibilityChecker.canAccess(skill, actorId, namespaceRoles, platformRoles);
        }
        if (platformRoles.contains("SUPER_ADMIN") || visibility == SkillVisibility.PUBLIC) {
            return true;
        }
        NamespaceRole role = namespaceId == null ? null : namespaceRoles.get(namespaceId);
        if (visibility == SkillVisibility.NAMESPACE_ONLY) {
            return role != null;
        }
        return operation.getActorId().equals(actorId)
                || role == NamespaceRole.OWNER
                || role == NamespaceRole.ADMIN;
    }

    private SkillSuiteBundleOperationDetailResponse.OperationMember visibleMember(
            SkillSuiteBundleMemberResult member
    ) {
        return new SkillSuiteBundleOperationDetailResponse.OperationMember(
                member.getPosition(), false, "@" + member.getNamespaceSlug() + "/" + member.getSkillSlug(),
                member.getSourceType(), member.getPackagePath(), member.getRelationshipChange(), member.getPublishAction(),
                member.getStatus(), member.getRequestedVisibility(), member.getRequestedVersion(),
                member.getSkillId(), member.getSkillVersionId(),
                member.getErrors().stream().map(this::localizeMemberError).toList(), member.getWarnings());
    }

    private String localizeMemberError(String error) {
        String[] parts = error.split(": ", 2);
        String key = switch (parts[0]) {
            case "AUTHORIZATION_PROVENANCE_UNKNOWN" -> "error.suite.bundle.authorization.provenanceUnknown";
            case "TOKEN_CAPABILITY_MISSING" -> "error.suite.bundle.authorization.capabilityMissing";
            default -> parts[0];
        };
        if (!key.equals("error.suite.bundle.authorization.provenanceUnknown")
                && !key.equals("error.suite.bundle.authorization.capabilityMissing")) {
            return error;
        }
        Object[] args = key.endsWith("capabilityMissing") && parts.length == 2
                ? new Object[]{parts[1]} : new Object[0];
        return messageSource.getMessage(key, args, key, LocaleContextHolder.getLocale());
    }

    private SkillSuiteBundleOperationDetailResponse.OperationMember redactedMember(
            SkillSuiteBundleMemberResult member
    ) {
        return new SkillSuiteBundleOperationDetailResponse.OperationMember(
                member.getPosition(), true, null, null, null, null, null, member.getStatus(),
                null, null, null, null, List.of(), List.of());
    }

    private DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.suite.bundle.operation.notFound");
    }
}
