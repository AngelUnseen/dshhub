package com.iflytek.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

public record TransferOwnershipRequest(
        @NotBlank(message = "{validation.transferOwnership.newOwnerId.notBlank}")
        String newOwnerId
) {}
