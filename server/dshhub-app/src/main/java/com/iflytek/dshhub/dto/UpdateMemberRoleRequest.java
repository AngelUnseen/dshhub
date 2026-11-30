package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import jakarta.validation.constraints.NotNull;

public record UpdateMemberRoleRequest(
        @NotNull(message = "{validation.member.role.notNull}")
        NamespaceRole role
) {}
