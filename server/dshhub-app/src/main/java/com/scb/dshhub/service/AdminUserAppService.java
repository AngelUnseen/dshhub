package com.scb.dshhub.service;

import com.scb.dshhub.dto.UserOptionsResponse;
import com.scb.dshhub.auth.entity.Role;
import com.scb.dshhub.auth.entity.UserRoleBinding;
import com.scb.dshhub.auth.local.LocalAuthService;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.auth.repository.RoleRepository;
import com.scb.dshhub.auth.repository.UserRoleBindingRepository;
import com.scb.dshhub.domain.event.UserActivatedEvent;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.domain.user.UserStatus;
import com.scb.dshhub.dto.AdminUserMutationResponse;
import com.scb.dshhub.dto.AdminUserSummaryResponse;
import com.scb.dshhub.dto.PageResponse;
import com.scb.dshhub.notification.email.NotificationEmailPolicyProvider;
import com.scb.dshhub.notification.email.delivery.NotificationEmailCancellation;
import com.scb.dshhub.notification.domain.NotificationCategory;
import com.scb.dshhub.repository.AdminUserSearchRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Administrative user-management application service built around the main
 * search and mutation use cases exposed by the admin API.
 */
@Service
public class AdminUserAppService {

    private static final Set<UserStatus> MANAGEABLE_STATUSES = Set.of(UserStatus.ACTIVE, UserStatus.DISABLED);
    private static final String SUPER_ADMIN_ROLE = "SUPER_ADMIN";
    private static final String USER_ROLE = "USER";

    private final AdminUserSearchRepository adminUserSearchRepository;
    private final UserAccountRepository userAccountRepository;
    private final UserRoleBindingRepository userRoleBindingRepository;
    private final RoleRepository roleRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final NotificationEmailPolicyProvider emailPolicy;
    private final NotificationEmailCancellation emailCancellation;
    private final com.scb.dshhub.notification.email.NotificationEmailAccountLifecycle emailLifecycle;
    private final LocalAuthService localAuthService;

    public AdminUserAppService(
            AdminUserSearchRepository adminUserSearchRepository,
            UserAccountRepository userAccountRepository,
            UserRoleBindingRepository userRoleBindingRepository,
            RoleRepository roleRepository,
            ApplicationEventPublisher eventPublisher,
            NotificationEmailPolicyProvider emailPolicy,
            NotificationEmailCancellation emailCancellation,
            com.scb.dshhub.notification.email.NotificationEmailAccountLifecycle emailLifecycle,
            LocalAuthService localAuthService) {
        this.adminUserSearchRepository = adminUserSearchRepository;
        this.userAccountRepository = userAccountRepository;
        this.userRoleBindingRepository = userRoleBindingRepository;
        this.roleRepository = roleRepository;
        this.eventPublisher = eventPublisher;
        this.emailPolicy = emailPolicy;
        this.emailCancellation = emailCancellation;
        this.emailLifecycle = emailLifecycle;
        this.localAuthService = localAuthService;
    }

    @Transactional(readOnly = true)
    public UserOptionsResponse userOptions(String q, int page, int size) {
        if (page > Integer.MAX_VALUE / size) {
            return new UserOptionsResponse(List.of(), false);
        }
        var users = adminUserSearchRepository.searchUsers(q.strip(), page * size, size + 1);
        return new UserOptionsResponse(users.subList(0, Math.min(size, users.size())), users.size() > size);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminUserSummaryResponse> listUsers(String search, String status, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<UserAccount> result = adminUserSearchRepository.search(
                search,
                StringUtils.hasText(status) ? parseStatus(status) : null,
                pageable
        );
        Map<String, List<String>> rolesByUserId = loadRolesByUserId(
                result.getContent().stream().map(UserAccount::getId).toList());

        List<AdminUserSummaryResponse> items = result.getContent().stream()
                .map(user -> new AdminUserSummaryResponse(
                        user.getId(),
                        user.getDisplayName(),
                        user.getEmail(),
                        user.getStatus().name(),
                        rolesByUserId.getOrDefault(user.getId(), List.of()),
                        user.getCreatedAt()))
                .toList();

        return new PageResponse<>(items, result.getTotalElements(), result.getNumber(), result.getSize());
    }

    @Transactional
    public AdminUserMutationResponse createUser(String username, String password, String email) {
        PlatformPrincipal principal = localAuthService.createLocalAccount(username, password, email);
        return new AdminUserMutationResponse(principal.userId(), USER_ROLE, UserStatus.ACTIVE.name());
    }

    @Transactional
    public AdminUserMutationResponse updateUserRole(String userId, String roleCode, Set<String> actorPlatformRoles) {
        UserAccount user = loadUser(userId);
        rejectSystemAccountMutation(user);
        String normalizedRoleCode = normalizeRoleCode(roleCode);
        boolean targetHasSuperAdminRole = userRoleBindingRepository.findByUserId(user.getId()).stream()
                .anyMatch(binding -> SUPER_ADMIN_ROLE.equals(binding.getRole().getCode()));

        if ((SUPER_ADMIN_ROLE.equals(normalizedRoleCode) || targetHasSuperAdminRole)
                && (actorPlatformRoles == null || !actorPlatformRoles.contains(SUPER_ADMIN_ROLE))) {
            throw new DomainForbiddenException("error.admin.user.role.superAdmin.assignDenied");
        }

        userRoleBindingRepository.deleteByUserId(user.getId());

        if (!USER_ROLE.equals(normalizedRoleCode)) {
            Role role = roleRepository.findByCode(normalizedRoleCode)
                    .orElseThrow(() -> new DomainBadRequestException("error.admin.user.role.invalid", roleCode));
            userRoleBindingRepository.save(new UserRoleBinding(user.getId(), role));
        }

        return new AdminUserMutationResponse(user.getId(), normalizedRoleCode, user.getStatus().name());
    }

    @Transactional
    public AdminUserMutationResponse updateUserStatus(String userId, String status) {
        // Same lock order as email sending authorization, so disabling wins before authorization or follows it.
        emailPolicy.lockCurrent();
        UserAccount user = userAccountRepository.findLockedFreshById(userId)
                .orElseThrow(() -> new DomainNotFoundException("error.admin.user.notFound", userId));
        rejectSystemAccountMutation(user);
        UserStatus nextStatus = parseManageableStatus(status);
        UserStatus previousStatus = user.getStatus();
        user.setStatus(nextStatus);
        userAccountRepository.save(user);
        if (nextStatus != UserStatus.ACTIVE) {
            emailCancellation.cancelCategories(userId, Set.of(NotificationCategory.values()));
        }
        if (nextStatus == UserStatus.ACTIVE && previousStatus != UserStatus.ACTIVE) {
            emailLifecycle.markActive(userId);
            eventPublisher.publishEvent(
                    new UserActivatedEvent(user.getId(), user.getDisplayName(), user.getEmail()));
        }
        return new AdminUserMutationResponse(user.getId(), null, nextStatus.name());
    }

    private UserStatus parseManageableStatus(String status) {
        UserStatus parsedStatus = parseStatus(status);
        if (!MANAGEABLE_STATUSES.contains(parsedStatus)) {
            throw new DomainBadRequestException("error.admin.user.status.unsupported");
        }
        return parsedStatus;
    }

    private UserStatus parseStatus(String status) {
        try {
            return UserStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new DomainBadRequestException("error.admin.user.status.invalid", status);
        }
    }

    private String normalizeRoleCode(String roleCode) {
        if (!StringUtils.hasText(roleCode)) {
            throw new DomainBadRequestException("error.admin.user.role.invalid", roleCode);
        }
        return roleCode.trim().toUpperCase(Locale.ROOT);
    }

    private Map<String, List<String>> loadRolesByUserId(List<String> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> explicitRolesByUserId = userRoleBindingRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.groupingBy(
                        UserRoleBinding::getUserId,
                        Collectors.mapping(binding -> binding.getRole().getCode(),
                                Collectors.collectingAndThen(Collectors.toList(),
                                        roles -> roles.stream().sorted().toList()))));
        return userIds.stream().collect(Collectors.toMap(
                userId -> userId,
                userId -> withDefaultUserRole(explicitRolesByUserId.getOrDefault(userId, List.of())).stream()
                        .sorted()
                        .toList()
        ));
    }

    private Set<String> withDefaultUserRole(List<String> roles) {
        Set<String> resolvedRoles = new TreeSet<>();
        if (roles != null) {
            resolvedRoles.addAll(roles);
        }
        if (resolvedRoles.isEmpty()) {
            resolvedRoles.add("USER");
        }
        return Set.copyOf(resolvedRoles);
    }

    private UserAccount loadUser(String userId) {
        return userAccountRepository.findById(userId)
                .orElseThrow(() -> new DomainNotFoundException("error.admin.user.notFound", userId));
    }

    private void rejectSystemAccountMutation(UserAccount user) {
        if (user.isSystemAccount()) {
            throw new DomainForbiddenException("error.admin.user.systemAccount.immutable");
        }
    }
}
