package com.scb.dshhub.dto;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import jakarta.validation.constraints.NotNull;

public record UpdateMemberRoleRequest(
        @NotNull(message = "{validation.member.role.notNull}")
        NamespaceRole role
) {}
