package com.scb.dshhub.dto;

public record AdminUserMutationResponse(
        String userId,
        String role,
        String status
) {
}
