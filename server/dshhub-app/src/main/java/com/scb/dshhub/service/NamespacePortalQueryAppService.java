package com.scb.dshhub.service;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceAccessPolicy;
import com.scb.dshhub.domain.namespace.NamespaceMember;
import com.scb.dshhub.domain.namespace.NamespaceMemberService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceService;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.dto.MemberResponse;
import com.scb.dshhub.dto.MyNamespaceResponse;
import com.scb.dshhub.dto.NamespaceResponse;
import com.scb.dshhub.dto.PageResponse;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Query-facing namespace application service that keeps controller methods
 * thin while preserving current response contracts.
 */
@Service
public class NamespacePortalQueryAppService {

    private final NamespaceRepository namespaceRepository;
    private final NamespaceService namespaceService;
    private final NamespaceMemberService namespaceMemberService;
    private final NamespaceAccessPolicy namespaceAccessPolicy;
    private final UserAccountRepository userAccountRepository;
    private final PluginSubmitCapabilityConfig pluginSubmitCapabilityConfig;

    public NamespacePortalQueryAppService(NamespaceRepository namespaceRepository,
                                          NamespaceService namespaceService,
                                          NamespaceMemberService namespaceMemberService,
                                          NamespaceAccessPolicy namespaceAccessPolicy,
                                          UserAccountRepository userAccountRepository,
                                          PluginSubmitCapabilityConfig pluginSubmitCapabilityConfig) {
        this.namespaceRepository = namespaceRepository;
        this.namespaceService = namespaceService;
        this.namespaceMemberService = namespaceMemberService;
        this.namespaceAccessPolicy = namespaceAccessPolicy;
        this.userAccountRepository = userAccountRepository;
        this.pluginSubmitCapabilityConfig = pluginSubmitCapabilityConfig;
    }

    @Transactional(readOnly = true)
    public PageResponse<NamespaceResponse> listNamespaces(Pageable pageable,
                                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                                          Set<String> platformRoles) {
        if (isSuperAdmin(platformRoles)) {
            return PageResponse.from(namespaceRepository.findByStatus(NamespaceStatus.ACTIVE, pageable)
                    .map(namespace -> NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace))));
        }

        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (namespaceRoles.isEmpty()) {
            Page<NamespaceResponse> empty = new PageImpl<>(
                    List.of(),
                    PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()),
                    0
            );
            return PageResponse.from(empty);
        }

        List<Namespace> scopedNamespaces = namespaceRepository.findByIdIn(namespaceRoles.keySet().stream().toList()).stream()
                .filter(namespace -> namespace.getStatus() == NamespaceStatus.ACTIVE)
                .sorted(Comparator.comparing(Namespace::getSlug))
                .toList();
        int fromIndex = Math.min((int) pageable.getOffset(), scopedNamespaces.size());
        int toIndex = Math.min(fromIndex + pageable.getPageSize(), scopedNamespaces.size());
        Page<NamespaceResponse> page = new PageImpl<>(
                scopedNamespaces.subList(fromIndex, toIndex).stream()
                        .map(namespace -> NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace)))
                        .toList(),
                pageable,
                scopedNamespaces.size()
        );
        return PageResponse.from(page);
    }

    @Transactional(readOnly = true)
    public List<MyNamespaceResponse> listMyNamespaces(Map<Long, NamespaceRole> userNamespaceRoles,
                                                      Set<String> platformRoles) {
        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (namespaceRoles.isEmpty()) {
            return List.of();
        }

        return namespaceRepository.findByIdIn(namespaceRoles.keySet().stream().toList()).stream()
                .sorted(Comparator.comparing(Namespace::getSlug))
                .map(namespace -> toMyNamespaceResponse(namespace, namespaceRoles.get(namespace.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<MyNamespaceResponse> listMyNamespacesPage(Pageable pageable,
                                                                  Map<Long, NamespaceRole> userNamespaceRoles,
                                                                  Set<String> platformRoles) {
        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (namespaceRoles.isEmpty()) {
            Page<MyNamespaceResponse> empty = new PageImpl<>(List.of(), pageable, 0);
            return PageResponse.from(empty);
        }

        Pageable sortedPageable = pageable.isPaged()
                ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                        org.springframework.data.domain.Sort.by("slug").ascending())
                : PageRequest.of(0, 10, org.springframework.data.domain.Sort.by("slug").ascending());
        Page<MyNamespaceResponse> page = namespaceRepository
                .findByIdIn(namespaceRoles.keySet().stream().toList(), sortedPageable)
                .map(namespace -> toMyNamespaceResponse(namespace, namespaceRoles.get(namespace.getId())));
        return PageResponse.from(page);
    }

    @Transactional(readOnly = true)
    public NamespaceResponse getNamespace(String slug,
                                          String userId,
                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                          Set<String> platformRoles) {
        if (isSuperAdmin(platformRoles)) {
            Namespace namespace = namespaceService.getNamespaceBySlug(slug);
            return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
        }

        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        Namespace namespace = namespaceService.getNamespaceBySlugForRead(
                slug,
                userId,
                namespaceRoles);
        if (!namespaceRoles.containsKey(namespace.getId())) {
            throw new DomainForbiddenException("error.namespace.membership.required");
        }
        return NamespaceResponse.from(namespace, teamSpaceSubmitEnabled(namespace));
    }

    @Transactional(readOnly = true)
    public PageResponse<MemberResponse> listMembers(String slug, Pageable pageable, String userId, Set<String> platformRoles) {
        Namespace namespace = namespaceService.getNamespaceBySlug(slug);
        if (namespace.getType() != NamespaceType.TEAM) {
            Set<String> roles = platformRoles != null ? platformRoles : Set.of();
            if (!roles.contains("SUPER_ADMIN") && !roles.contains("USER_ADMIN")) {
                throw new DomainForbiddenException("error.namespace.global.members.platformAdmin.required");
            }
        } else {
            namespaceService.assertMember(namespace.getId(), userId);
        }
        Page<NamespaceMember> members = namespaceMemberService.listMembers(namespace.getId(), pageable);

        List<String> memberUserIds = members.getContent().stream()
                .map(NamespaceMember::getUserId)
                .toList();

        Map<String, UserAccount> userMap = memberUserIds.isEmpty()
                ? Map.of()
                : userAccountRepository.findByIdIn(memberUserIds).stream()
                        .collect(Collectors.toMap(UserAccount::getId, Function.identity()));

        return PageResponse.from(members.map(member ->
                MemberResponse.from(member, userMap.get(member.getUserId()))
        ));
    }

    private MyNamespaceResponse toMyNamespaceResponse(Namespace namespace, NamespaceRole role) {
        return MyNamespaceResponse.from(
                namespace,
                role,
                namespaceAccessPolicy,
                role != null && namespaceService.canDelete(namespace, role),
                teamSpaceSubmitEnabled(namespace));
    }

    private boolean teamSpaceSubmitEnabled(Namespace namespace) {
        return pluginSubmitCapabilityConfig.teamSpaceSubmitEnabled()
                || namespaceMemberService.isSingleMemberTeam(namespace);
    }

    private boolean isSuperAdmin(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }
}
