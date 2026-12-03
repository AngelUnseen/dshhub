package com.scb.dshhub.dto;

public record SkillSuiteBundleOperationResponse(
        String operationId,
        String status,
        boolean replayed
) {
}
