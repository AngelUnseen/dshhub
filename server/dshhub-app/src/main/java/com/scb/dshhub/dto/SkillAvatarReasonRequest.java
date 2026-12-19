package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

public record SkillAvatarReasonRequest(@NotBlank String reason) {}
