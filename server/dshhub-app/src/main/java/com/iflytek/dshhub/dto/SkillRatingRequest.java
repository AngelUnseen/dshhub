package com.iflytek.dshhub.dto;

import jakarta.validation.constraints.NotNull;

public record SkillRatingRequest(
        @NotNull(message = "{error.badRequest}")
        Short score
) {
}
