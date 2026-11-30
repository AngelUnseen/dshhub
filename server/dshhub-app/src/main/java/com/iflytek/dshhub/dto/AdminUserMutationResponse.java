package com.iflytek.dshhub.dto;

public record AdminUserMutationResponse(
        String userId,
        String role,
        String status
) {
}
