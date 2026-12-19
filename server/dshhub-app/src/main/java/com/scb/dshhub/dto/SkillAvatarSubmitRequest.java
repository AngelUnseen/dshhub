package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;

public record SkillAvatarSubmitRequest(@NotBlank String uploadId) {}
