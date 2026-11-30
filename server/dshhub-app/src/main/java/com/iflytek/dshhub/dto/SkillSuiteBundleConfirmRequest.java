package com.iflytek.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

public record SkillSuiteBundleConfirmRequest(
        @NotBlank String warningDigest
) {
}
