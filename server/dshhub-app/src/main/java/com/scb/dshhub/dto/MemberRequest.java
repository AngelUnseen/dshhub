package com.scb.dshhub.dto;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import jakarta.validation.constraints.NotNull;

public record MemberRequest(
        @NotNull(message = "{validation.member.userId.notNull}")
        String userId,

        @NotNull(message = "{validation.member.role.notNull}")
        NamespaceRole role
) {}
